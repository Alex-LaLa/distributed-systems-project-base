# Plan de pruebas

| Escenario | Preparación | Acción | Resultado esperado | Evidencia (`experiments/experiment-log.csv`) |
| --- | --- | --- | --- | --- |
| **1. Operación normal** | Clúster activo (3 nodos Java + Redis), evento reiniciado con `aforo=15`. | Ejecutar ráfaga concurrente de 60 solicitudes `POST /api/v1/reservas` distintas (`LoadTester burst 15 60 ... strict`). | Exactamente 15 respuestas `201 Created`, 45 respuestas `409 Conflict`, 0 errores de transporte y `cupo_disponible=0`. Falla con `AssertionError` si se viola el invariante. | `run-5572`: `confirmadas_201=15`, `rechazadas_409=45`, `errores_transporte=0`, `88.7 ms` prom. |
| **2. Error conocido (Timeout e idempotencia)** | Evento reiniciado con `aforo=5`. Cliente con timeout de `800 ms`. | Enviar `POST /api/v1/reservas` con `Idempotency-Key: req-timeout-test-001` y `X-Simulate-Response-Loss: true`; tras el timeout, reintentar con la misma llave (`LoadTester idempotency`). | Intento 1 produce `HttpTimeoutException` tras comprometer en `node-1`; Intento 2 responde `200 OK` desde `node-2` con `idempotencia_replay=true`, `reserva_id=RES-0001` y `cupo_disponible=4`. | `run-859`: `replays_200=1`, `errores_transporte=1`, `reserva=RES-0001`, `cupo_final=4`. |
| **3. Conservación de estado tras reinicio de nodo** | Evento reiniciado con `aforo=10`. Reservar 3 lugares (`req-restart-001..003`). | Ejecutar `docker restart unieventos-node-1`, consultar `/api/v1/disponibilidad` y reintentar `req-restart-001` (`LoadTester restart-verify`). | El reinicio no borra claves compartidas (`initSiNoExiste`): se mantienen `cupo_disponible=7`, `reservas_confirmadas=3` y el replay devuelve `200 OK`. | `run-6435`: `confirmadas_201=3`, `replays_200=1`, `cupo_conservado=7`, `replay_ok=true`. |
| **4. Fallo controlado (Caída de nodo)** | Clúster activo con 3 nodos; ejecutar `docker stop unieventos-node-1`. | Lanzar 60 solicitudes concurrentes con `aforo=15` (`LoadTester burst 15 60 ... degraded-node`). | Nginx enruta tráfico a `node-2` (30 req) y `node-3` (30 req); se confirman exactamente 15 lugares (`201`) y 45 rechazos (`409`) sin sobreventa. | `run-4484`: `confirmadas_201=15`, `rechazadas_409=45`, `errores_transporte=0`, `54.7 ms` prom. |
| **5. Alternativa sin coordinación (Referencia negativa)** | Reiniciar nodos con `STORAGE_MODE=local` (memoria RAM aislada) y `aforo=15`. | Lanzar 60 solicitudes concurrentes (`LoadTester burst 15 60 ... expect-oversell`). | Cada nodo confirma 15 lugares de forma independiente, demostrando sobreventa del 300% (`45 > 15`). | `run-1114`: `confirmadas_201=45`, `rechazadas_409=15`, `errores_transporte=0`. |

## Reproducibilidad
- **Entorno y versiones:** Dev Container `java` con OpenJDK `21.0.13`, Apache Maven `3.10.2`, Docker `29.10.1`, Docker Compose `v2.40.3`, imágenes `redis:7.4-alpine` (con volumen `redis-data:/data`) y `nginx:1.27-alpine`.
- **Datos sintéticos:** Generados dinámicamente por `com.unieventos.LoadTester` (`participante_id` `usr-001`..`usr-060` y UUIDs únicos por solicitud).
- **Comandos:**
  ```bash
  docker compose up -d --build
  ./scripts/run-experiments.sh
  ```
- **Cómo limpiar el estado:**
  ```bash
  curl -X POST "http://localhost:8080/api/v1/admin/reset?aforo=15"
  docker compose down -v
  ```