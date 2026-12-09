# Arquitectura

```mermaid
flowchart LR
    client[Cliente / LoadTester] -->|HTTP :8080 /api/v1| gateway[Nginx Gateway]
    gateway -->|HTTP Round-Robin| node1[Java API node-1]
    gateway -->|HTTP Round-Robin| node2[Java API node-2]
    gateway -->|HTTP Round-Robin| node3[Java API node-3]
    node1 -->|TCP :6379 / Script Lua| redis[(Redis Estado Atomico)]
    node2 -->|TCP :6379 / Script Lua| redis
    node3 -->|TCP :6379 / Script Lua| redis
    redis --- disk[(Volumen redis-data / AOF)]
```

## Recorrido de la operación remota
1. **Solicitud:** El cliente envía `POST /api/v1/reservas` con encabezado `Idempotency-Key: <uuid>` y cuerpo JSON `{"participante_id": "usr-001"}` hacia el puerto `8080` del balanceador Nginx (`unieventos-gateway`), que enruta la petición mediante *Round-Robin* hacia una de las instancias activas (`api-node-1`, `api-node-2` o `api-node-3`).
2. **Validación y procesamiento:** El nodo Java invoca mediante `Jedis.eval()` un script **Lua atómico** en Redis. En una única operación indivisible:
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
- El servidor DNS interno de Docker resuelve automáticamente los nombres de servicio (`redis`, `api-node-1`, `api-node-2`, `api-node-3`, `gateway`) hacia sus direcciones IP internas dinámicas.
- Nginx expone únicamente el puerto `8080` hacia el exterior, manteniendo aislados los puertos internos de los nodos Java y de Redis (`6379`).

## Alcance de la persistencia
- **Inicialización segura de nodos:** Al arrancar, cada nodo Java ejecuta `initSiNoExiste(initialCapacity)` (script Lua `EXISTS` + `SET`), inicializando las claves solo si el evento aún no existe. Reiniciar un nodo (`docker restart unieventos-node-1`) conserva intactos el cupo restante, las reservas confirmadas y las llaves de idempotencia.
- **Persistencia en disco de Redis:** El contenedor `unieventos-redis` ejecuta `--appendonly yes` (AOF) respaldado por el volumen nombrado `redis-data:/data` en `docker-compose.yml`. Los datos sobreviven a reinicios o recreación del contenedor Redis (`docker compose up -d --force-recreate redis`) y solo se purgan explícitamente mediante `POST /api/v1/admin/reset` o `docker compose down -v`.

## Evolución del contrato HTTP (`/api/v1` vs `/api/v2`)
- **Cambios retrocompatibles (se mantienen en `/api/v1`):**
  - Agregar campos opcionales en las respuestas JSON (por ejemplo, `evento_nombre`, `expira_en` o metadatos de trazabilidad). Los clientes existentes que deserializan campos conocidos siguen operando sin modificaciones.
  - Incorporar nuevos encabezados opcionales o nuevos endpoints de consulta (como `GET /api/v1/reservas/{requestId}`).
- **Cambios rupturistas (*breaking changes* — justifican introducir `/api/v2`):**
  - Cambiar la semántica síncrona de `POST /api/v1/reservas` (`201 Created`) por un flujo asíncrono basado en cola (`202 Accepted` con polling de estado).
  - Exigir nuevos campos obligatorios en el payload (por ejemplo, `evento_id` múltiple o selección de `zona_asiento`), renombrar/eliminar campos existentes (`reserva_id`, `cupo_restante`) o imponer autenticación obligatoria (`Authorization: Bearer`).
- **Estrategia de transición:** Publicar `/api/v2` en paralelo desde Nginx manteniendo `/api/v1` activo durante una ventana de migración con encabezados `Deprecation: true` y `Sunset` antes de retirar la versión anterior.

## Análisis del flujo de reservación (síncrono vs. asíncrono)
- **Partes que requieren respuesta inmediata (ruta crítica síncrona):**
  - La validación de idempotencia (`Idempotency-Key`), la comprobación y decremento atómico del cupo disponible y la generación del identificador único de reserva (`reserva_id`). El usuario requiere certeza inmediata (`201 Created` o `409 Conflict`) para saber si aseguró su lugar antes de abandonar el flujo de registro.
- **Tareas relacionadas que pueden completarse después (ruta asíncrona diferida):**
  - Envío de correo electrónico o notificación push con el comprobante y código QR, registro en bitácoras de auditoría/analítica, y sincronización con sistemas externos (CRM o emisión de constancias). Estas acciones no afectan el invariante de cupo y pueden publicarse en una cola de eventos (`ReservaConfirmada`) tras confirmar en Redis.
- **Garantías y manejo de duplicados en el flujo posterior:**
  - **Entrega *at-least-once* + patrón Outbox/Stream:** Para evitar que una reserva se confirme en Redis pero se pierda la notificación si el nodo Java cae justo después, el evento debe registrarse atómicamente (por ejemplo, mediante `XADD` en Redis Streams dentro del mismo script Lua de confirmación).
  - **Consumidores idempotentes:** Como la entrega *at-least-once* puede reenviar un mensaje tras un fallo de red o *timeout* del *worker* de notificaciones, cada consumidor debe registrar el `reserva_id` procesado (`notificado:<reserva_id>`) antes o junto con el envío, descartando mensajes duplicados sin emitir correos repetidos.