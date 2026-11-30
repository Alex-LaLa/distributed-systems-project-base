# Proyecto: UniEventos — Cupos limitados y reservaciones concurrentes (Escenario 08)

## Problema que resolveré
**UniEventos** organiza eventos académicos con aforo fijo y reducido. Durante la apertura de registros, múltiples usuarios consultan disponibilidad e intentan reservar lugares simultáneamente. En un entorno con múltiples instancias de atención (*workers* HTTP detrás de un balanceador), una lectura previa de disponibilidad puede quedar obsoleta milisegundos después (*condición TOCTOU*), provocando **sobreventa (*overselling*)** si no existe coordinación atómica o **doble reserva** cuando un cliente reintenta una petición tras perder la respuesta por un *timeout* de red.

Este prototipo en **Java 21** resuelve el problema garantizando:
1. **Invariante estricto de aforo:** El total de reservas confirmadas jamás supera el cupo declarado, incluso bajo ráfagas concurrentes superiores al aforo.
2. **Idempotencia ante fallos de red:** Un reintento con el mismo `Idempotency-Key` (`request_id`) tras una pérdida de respuesta devuelve la confirmación original sin volver a descontar cupo.
3. **Observabilidad:** Cada respuesta expone qué nodo procesó originalmente la reserva (`nodo_procesador`) y qué nodo atendió la consulta o reintento (`nodo_respuesta`).

## Por qué distribuir
- **Alternativa centralizada razonable:** Un único proceso Java con exclusión mutua en memoria local (`synchronized` / `AtomicInteger`). Aunque evita latencia de red interna, introduce un **punto único de fallo (SPOF)**: si el proceso cae o se reinicia, todo el servicio queda indisponible y se pierde el estado en memoria.
- **Solución distribuida implementada:** Se despliegan **3 nodos Java 21 independientes (*stateless*)** detrás de un balanceador **Nginx**, coordinados mediante **Redis** con scripts **Lua atómicos** y persistencia AOF (`--appendonly yes`).
  - **Qué gana:** Alta disponibilidad parcial ante caída de nodos de aplicación (si cae 1 nodo, los otros 2 continúan operando sin sobreventa) y escalabilidad horizontal de la capa HTTP.
  - **Qué pierde:** Agrega latencia de red por salto (`Gateway -> Nodo Java -> Redis`) y convierte a Redis en el punto de serialización atómica para las escrituras de cupo.

## Cómo ejecutar

### Requisitos
- Docker Engine / Docker Desktop con Docker Compose v2
- Dev Container `java` (OpenJDK 21 + Maven 3.10.2) o JDK 21 local

### 1. Levantar la arquitectura distribuida (5 contenedores)
```bash
docker compose up -d --build
```
Esto inicia `unieventos-gateway` (Nginx en puerto `8080`), 3 réplicas de la API (`unieventos-node-1`, `unieventos-node-2`, `unieventos-node-3`) y `unieventos-redis`.

### 2. Operaciones manuales de prueba (`curl`)
```bash
# Consultar disponibilidad actual
curl -s http://localhost:8080/api/v1/disponibilidad | jq

# Reiniciar evento con aforo de 10 lugares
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

### 3. Ejecutar experimentos reproducibles (concurrencia, timeout, fallo y comparación sin coordinación)
```bash
./scripts/run-experiments.sh
```
*(Nota: Si ejecutas el cliente desde fuera del Dev Container, usa `TARGET_URL=http://localhost:8080`).*

### 4. Limpiar entorno
```bash
docker compose down -v
```

## Evidencia
Los resultados completos se registran en [`experiments/experiment-log.csv`](experiments/experiment-log.csv):

| Experimento | Configuración | Solicitudes (Aforo=15) | Confirmadas (`201`) | Rechazadas (`409`) | Errores | Latencia Prom. | Throughput | Conclusión |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
| **1. Normal distribuido** | 3 nodos Java + Redis Lua | 60 | **15** | 45 | 0 | 57.4 ms | 689.7 req/s | Cumple invariante (`15 == 15`); reparto exacto (20 req/nodo). |
| **2. Pérdida de respuesta** | Timeout 800ms + reintento | 1 (x2 intentos) | **1** (`RES-0001`) | 0 | 1 timeout | — | — | Procesada en `node-2`, reintentada en `node-3` (`idempotencia_replay: true`); aforo bajó de 5 a 4 una sola vez. |
| **3. Fallo controlado** | `node-1` detenido en caliente | 60 | **15** | 25 | 20 | 1701.1 ms | 11.9 req/s | Degradación de latencia por *timeouts* hacia el nodo caído, pero **0 sobreventa** y continuidad vía `node-2` y `node-3`. |
| **4. Sin coordinación** | 3 nodos con RAM local aislada | 60 | **45** | 15 | 0 | 178.5 ms | 229.9 req/s | **Falla de consistencia:** cada nodo confirmó 15 lugares (sobreventa del 300%). |

## Límites y tradeoffs
- **Punto único de estado:** Aunque la capa de aplicación es redundante (3 nodos), Redis actúa como instancia única de coordinación; en producción requeriría Redis Sentinel o Redis Cluster para tolerancia a fallos en almacenamiento.
- **Descubrimiento estático en Nginx:** Al detener abruptamente `unieventos-node-1` sin desregistrarlo previamente, Nginx experimenta una penalización temporal de *timeout* en las peticiones enrutadas a ese contenedor antes de marcarlo como inactivo (`fail_timeout`).
- **Alcance acotado:** Conforme a las restricciones del escenario, no se incluyen pasarelas de pago, selección de asientos numerados, autenticación de usuarios ni datos personales reales.

## Documentación del proyecto
- [Arquitectura y recorrido de operación remota](architecture.md)
- [Registro de decisión técnica (ADR-001)](decisions/001-coordinacion-atomica-redis.md)
- [Plan de pruebas y reproducibilidad](tests/test-plan.md)
- [Bitácora de experimentos (CSV)](experiments/experiment-log.csv)
- [Declaración de uso de IA](AI_USAGE.md)