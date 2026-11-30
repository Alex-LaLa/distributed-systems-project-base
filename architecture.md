# Arquitectura

```mermaid
flowchart LR
    client[Cliente / LoadTester] -->|HTTP :8080| gateway[Nginx Gateway]
    gateway -->|HTTP Round-Robin| node1[Java API node-1]
    gateway -->|HTTP Round-Robin| node2[Java API node-2]
    gateway -->|HTTP Round-Robin| node3[Java API node-3]
    node1 -->|TCP :6379 / Script Lua| redis[(Redis Estado Atomico)]
    node2 -->|TCP :6379 / Script Lua| redis
    node3 -->|TCP :6379 / Script Lua| redis
```

## Recorrido de la operación remota
1. **Solicitud:** El cliente envía `POST /api/v1/reservas` con encabezado `Idempotency-Key: <uuid>` y cuerpo JSON `{"participante_id": "usr-001"}` hacia el puerto `8080` del balanceador Nginx (`unieventos-gateway`), que enruta la petición mediante *Round-Robin* hacia una de las instancias activas (`api-node-1`, `api-node-2` o `api-node-3`).
2. **Validación y procesamiento:** El nodo Java invoca mediante `Jedis.eval()` un script **Lua atómico** en Redis. En una única operación indivisible (ejecutada en un solo hilo sin interrupciones entre comandos), Redis:
   - Verifica si existe `unieventos:req:<request_id>` y retorna `DUPLICADA` con la respuesta original si es un reintento.
   - Comprueba si `unieventos:cupo_disponible > 0`; si está agotado, persiste y retorna `RECHAZADA` (`AFORO_AGOTADO`) con TTL de 3600 segundos.
   - Si hay cupo, decrementa `unieventos:cupo_disponible` (`DECR`), incrementa el folio `unieventos:total_confirmados` (`INCR`), guarda la confirmación en `unieventos:req:<request_id>` y retorna `NUEVA`.
3. **Respuesta o error observable:**
   - `201 Created`: Nueva reserva confirmada (`status: "CONFIRMADA"`, `reserva_id`, `cupo_restante`).
   - `200 OK`: Reintento idempotente de una solicitud ya procesada (`idempotencia_replay: true`, `nodo_procesador`, `nodo_respuesta`).
   - `409 Conflict`: Cupo agotado (`status: "RECHAZADA"`, `motivo: "AFORO_AGOTADO"`).
   - `504 Gateway Timeout` / `HttpTimeoutException`: Pérdida de respuesta simulada (`X-Simulate-Response-Loss: true`) o indisponibilidad temporal de un nodo.

## Descubrimiento y direccionamiento
- Todos los contenedores comparten la red bridge privada creada por Docker Compose (`distributed-systems-project-base_default`).
- El servidor DNS interno de Docker resuelve automáticamente los nombres de servicio (`redis`, `api-node-1`, `api-node-2`, `api-node-3`, `gateway`) hacia sus direcciones IP internas dinámicas, evitando dependencias de direcciones IP estáticas en el código fuente.
- Nginx expone únicamente el puerto `8080` hacia el exterior, actuando como punto único de entrada y manteniendo aislados los puertos internos de los nodos Java y de Redis (`6379`).

## Análisis de propiedades distribuidas del escenario
- **Garantía de confirmación:** Linealizabilidad sobre el contador de cupo mediante ejecución atómica en Redis. Toda confirmación `201 Created` corresponde biunívocamente a un decremento exitoso del aforo.
- **Significado de `GET /api/v1/disponibilidad`:** Lectura puntual (*point-in-time snapshot*) sin bloqueo (*best-effort*). Observar lugares disponibles no garantiza que una solicitud `POST` posterior tenga éxito, ya que otros clientes concurrentes pueden agotar el cupo en el intervalo entre ambas peticiones (*condición TOCTOU*).
- **Comportamiento tras *timeout*:** Al recibir un *timeout*, el cliente desconoce si su petición falló antes de llegar a Redis o si se confirmó y se perdió la respuesta. Al reintentar con el mismo `Idempotency-Key`, cualquier nodo Java recupera la respuesta exacta comprometida en Redis sin duplicar la reserva.
- **Diferencia frente a un servidor único:** En un servidor único basta exclusión mutua en memoria RAM (`synchronized` / `AtomicInteger`). Al escalar a múltiples procesos independientes, la memoria deja de ser compartida y se requiere externalizar la coordinación atómica hacia un servicio accesible por red.