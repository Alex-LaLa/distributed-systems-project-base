# Uso de herramientas de IA

## Apoyo utilizado
Se utilizó un asistente de inteligencia artificial (Gemini) como apoyo para:
- Estructurar el proyecto Maven en Java 21 con el micro-framework Javalin y el cliente Jedis.
- Redactar el script Lua atómico para validar llaves de idempotencia y decrementar el cupo en Redis en una sola operación.
- Depurar problemas de montaje de archivos y resolución de red en el entorno Docker-out-of-Docker del Dev Container en Windows.
- Estructurar los documentos técnicos a partir de las plantillas del curso.

## Verificación propia
- Se compilaron y ejecutaron localmente los contenedores mediante `docker compose up -d --build` y los scripts `./scripts/check-tooling.sh java` y `./scripts/smoke-network.sh`.
- Se verificó manualmente el comportamiento de los endpoints REST con `curl` y `jq`.
- Se ejecutó la suite automatizada `./scripts/run-experiments.sh` obteniendo mediciones empíricas reales en `experiments/experiment-log.csv`, comprobando que el aforo nunca se supera bajo concurrencia ni ante la caída de un nodo, y contrastándolo contra el modo sin coordinación en memoria local.

## Decisiones que asumo
- Elegir Java 21 con Javalin en lugar de Spring Boot para minimizar el tiempo de arranque y huella de memoria de los 3 nodos contenedores.
- Implementar el modo dual (`STORAGE_MODE=redis` vs. `STORAGE_MODE=local`) para evidenciar empíricamente la sobreventa cuando no existe coordinación compartida.
- Diseñar la inyección controlada de pérdida de respuesta mediante el encabezado `X-Simulate-Response-Loss` para validar la idempotencia ante *timeouts*.