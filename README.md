# Proyecto: UniEventos — Cupos limitados y reservaciones concurrentes (Escenario 08)

## Problema que resolveré
**UniEventos** organiza eventos académicos con aforo fijo y reducido. Durante la apertura de registros, múltiples usuarios consultan disponibilidad e intentan reservar lugares simultáneamente. En un entorno con múltiples instancias de atención (*workers* HTTP detrás de un balanceador), una lectura previa de disponibilidad puede quedar obsoleta milisegundos después (*condición TOCTOU*), provocando **sobreventa (*overselling*)** si no existe coordinación atómica o **doble reserva** cuando un cliente reintenta una petición tras perder la respuesta por un *timeout* de red.

Este prototipo en **Java 21** resuelve el problema garantizando:
1. **Invariante estricto de aforo:** El total de reservas confirmadas jamás supera el cupo declarado, incluso bajo ráfagas concurrentes superiores al aforo.
2. **Idempotencia ante fallos de red:** Un reintento con el mismo `Idempotency-Key` (`request_id`) tras una pérdida de respuesta devuelve la confirmación original sin volver a descontar cupo.
3. **Conservación de estado ante reinicios:** Los nodos de aplicación son *stateless* e inicializan el evento de forma condicional (`initSiNoExiste` vía script Lua), por lo que reiniciar un contenedor no borra reservas previas.
4. **Observabilidad:** Cada respuesta expone qué nodo procesó originalmente la reserva (`nodo_procesador`) y qué nodo atendió la consulta o reintento (`nodo_respuesta`).

## Por qué distribuir
- **Alternativa centralizada razonable:** Un único proceso Java con exclusión mutua en memoria local (`synchronized` / `AtomicInteger`). Aunque evita latencia de red interna, introduce un **punto único de fallo (SPOF)**: si el proceso cae o se reinicia, todo el servicio queda indisponible y se pierde el estado en memoria.
- **Solución distribuida implementada:** Se despliegan **3 nodos Java 21 independientes (*stateless*)** detrás de un balanceador **Nginx**, coordinados mediante **Redis** con scripts **Lua atómicos**, persistencia AOF (`--appendonly yes`) y volumen Docker (`redis-data:/data`).
  - **Qué gana:** Alta disponibilidad parcial ante caída o reinicio de nodos de aplicación (si cae o se reinicia 1 nodo, los demás continúan operando sin sobreventa ni pérdida de reservas) y escalabilidad horizontal de la capa HTTP.
  - **Qué pierde:** Agrega latencia de red por salto (`Gateway -> Nodo Java -> Redis`) y convierte a Redis en el punto de serialización atómica para las escrituras de cupo.

## Cómo ejecutar

### 1. Levantar la arquitectura distribuida (5 contenedores + volumen persistente)
```bash
docker compose up -d --build
```
Inicia `unieventos-gateway` (Nginx en puerto `8080`), 3 réplicas de la API (`unieventos-node-1`, `unieventos-node-2`, `unieventos-node-3`) y `unieventos-redis` respaldado por el volumen `redis-data`.

### 2. Operaciones manuales de prueba (`curl`)
```bash
# Consultar disponibilidad actual
curl -s http://localhost:8080/api/v1/disponibilidad | jq

# Reiniciar evento explícitamente con aforo de 10 lugares
curl -s -X POST "http://localhost:8080/api/v1/admin/reset?aforo=10" | jq

# Crear una reserva con llave de idempotencia
curl -s -X POST http://localhost:8080/api/v1/reservas \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: req-demo-001" \
  -d '{"participante_id":"usr-101"}' | jq

# Repetir la misma solicitud (devuelve HTTP 200 con idempotencia_replay=true sin descontar cupo)
curl -s -X POST http://localhost:8080/api/v1/reservas \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: req-demo-001" \
  -d '{"participante_id":"usr-101"}' | jq
```

### 3. Ejecutar suite automatizada con verificaciones de invariantes
```bash
./scripts/run-experiments.sh
```
`LoadTester` ejecuta aserciones automáticas en cada escenario y falla con `AssertionError` (`exit code != 0`) si se viola el aforo o la idempotencia.

### 4. Limpiar entorno (conservando o borrando volumen de datos)
```bash
# Detener contenedores conservando volumen redis-data
docker compose down

# Detener contenedores y eliminar volumen persistente
docker compose down -v
```

## Evidencia
Los resultados completos con separación de códigos HTTP (`confirmadas_201`, `replays_200`, `rechazadas_409`) y `errores_transporte` se registran en [`experiments/experiment-log.csv`](experiments/experiment-log.csv):

| Experimento | Configuración | Solicitudes | Confirmadas (`201`) | Replays (`200`) | Rechazadas (`409`) | Errores transp. | Latencia Prom. | Conclusión verificada |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
| **1. Normal distribuido** (`run-5572`) | 3 nodos Java + Redis Lua (`aforo=15`) | 60 | **15** | 0 | 45 | 0 | 88.7 ms | Cumple invariante (`15 == 15`); reparto exacto (20 req/nodo). |
| **2. Pérdida de respuesta** (`run-859`) | Timeout 800ms + reintento (`aforo=5`) | 2 | **0** *(1 comprometida)* | **1** | 0 | 1 | 8.0 ms *(replay)* | Procesada en `node-1` (`RES-0001`), reintentada en `node-2`; cupo pasó de 5 a 4 una sola vez. |
| **3. Reinicio de nodo** (`run-6435`) | `docker restart unieventos-node-1` (`aforo=10`) | 4 | **3** | **1** | 0 | 0 | 136.0 ms | Tras reiniciar `node-1`, `cupo_disponible=7`, `confirmadas=3` y replay idempotente intactos. |
| **4. Fallo controlado** (`run-4484`) | `node-1` detenido (`aforo=15`) | 60 | **15** | 0 | 45 | 0 | 54.7 ms | Continuidad total vía `node-2` (30) y `node-3` (30) con **0 sobreventa**. |
| **5. Sin coordinación** (`run-1114`) | 3 nodos con RAM local aislada (`aforo=15`) | 60 | **45** | 0 | 15 | 0 | 161.9 ms | **Falla de consistencia:** cada nodo confirmó 15 lugares (sobreventa del 300%). |

## Límites y alcance de la persistencia
- **Nivel 1 — Reinicio o caída de nodos Java:** Totalmente tolerado. Los nodos usan `initSiNoExiste` al arrancar y delegan todo el estado a Redis; reiniciar un contenedor no altera las reservas ni las llaves de idempotencia.
- **Nivel 2 — Reinicio o reemplazo del contenedor Redis:** Redis opera con `--appendonly yes` montado sobre el volumen nombrado `redis-data:/data` en `docker-compose.yml`, por lo que los datos sobreviven a `docker restart unieventos-redis` o `docker compose up -d --force-recreate redis`. Solo se eliminan mediante `POST /api/v1/admin/reset` o `docker compose down -v`.
- **Nivel 3 — Instancia única de almacenamiento:** En este prototipo se despliega una sola instancia de Redis; en producción requeriría Redis Sentinel o Redis Cluster para tolerancia a fallos de nodo de datos sin ventana de indisponibilidad.

## Documentación del proyecto
- [Arquitectura, evolución del contrato y flujo de reservación](architecture.md)
- [Registro de decisión técnica (ADR-001)](decisions/001-coordinacion-atomica-redis.md)
- [Plan de pruebas y reproducibilidad](tests/test-plan.md)
- [Bitácora de experimentos (CSV)](experiments/experiment-log.csv)
- [Declaración de uso de IA](AI_USAGE.md)