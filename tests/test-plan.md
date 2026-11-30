# Plan de pruebas

| Escenario | Preparación | Acción | Resultado esperado | Evidencia |
| --- | --- | --- | --- | --- |
| **Operación normal** | Clúster activo (3 nodos Java + Redis), evento reiniciado con `aforo=15`. | Ejecutar ráfaga concurrente de 60 solicitudes `POST /api/v1/reservas` distintas. | Exactamente 15 respuestas `201 Created`, 45 respuestas `409 Conflict` (`AFORO_AGOTADO`) y `cupo_disponible=0`. | `experiments/experiment-log.csv` (`run-4754`): 15 confirmadas, 45 rechazadas, 0 errores, 57.4 ms prom. |
| **Error conocido (Idempotencia tras timeout)** | Evento reiniciado con `aforo=5`. Cliente configurado con timeout de `800 ms`. | Enviar `POST /api/v1/reservas` con `Idempotency-Key: req-timeout-test-001` y header `X-Simulate-Response-Loss: true`; tras el timeout, reintentar con la misma llave. | Intento 1 produce `HttpTimeoutException` tras comprometer en `node-2`; Intento 2 responde `200 OK` desde `node-3` con `idempotencia_replay: true` y `cupo_disponible=4`. | Salida de `LoadTester idempotency`: reserva `RES-0001` devuelta sin doble descuento. |
| **Fallo controlado (Caída de nodo)** | Clúster activo con 3 nodos; ejecutar `docker stop unieventos-node-1` antes de la ráfaga. | Lanzar 60 solicitudes concurrentes con `aforo=15` hacia Nginx. | Nginx enruta tráfico a `node-2` y `node-3`. Se degradan latencia y throughput por los reintentos iniciales hacia `node-1`, pero se confirman exactamente 15 lugares sin sobreventa. | `experiments/experiment-log.csv` (`run-8747`): 15 confirmadas (`node-2=20`, `node-3=20` atendidas), 0 sobreventa. |
| **Alternativa sin coordinación (Referencia negativa)** | Reiniciar nodos con `STORAGE_MODE=local` (memoria RAM aislada por instancia) y `aforo=15`. | Lanzar 60 solicitudes concurrentes hacia Nginx. | Demuestra la condición de carrera distribuida: cada nodo confirma 15 lugares de forma independiente (45 confirmadas en total). | `experiments/experiment-log.csv` (`run-3652`): 45 confirmadas para un aforo de 15. |

## Reproducibilidad
- **Entorno y versiones:** Dev Container `java` con OpenJDK `21.0.13`, Apache Maven `3.10.2`, Docker `29.10.1`, Docker Compose `v2.40.3`, imágenes `redis:7.4-alpine` y `nginx:1.27-alpine`.
- **Datos sintéticos:** Generados dinámicamente por `com.unieventos.LoadTester` (`participante_id` `usr-001`..`usr-060` y UUIDs únicos por intento de reserva).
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