# Decisión: Coordinación atómica e idempotencia mediante scripts Lua en Redis frente a memoria local o bloqueo relacional

- Fecha: 2026-11-30
- Estado: aceptada

## Contexto
UniEventos requiere procesar ráfagas de solicitudes concurrentes de reservación sobre un evento de aforo fijo, distribuyendo la carga HTTP entre múltiples instancias Java 21 sin superar jamás el cupo disponible y soportando reintentos seguros tras *timeouts* de red.

## Alternativa centralizada razonable
Un único servidor monolítico en Java que mantenga el contador de cupo y el mapa de peticiones procesadas en memoria RAM protegidos con bloques `synchronized` o `ReentrantLock`.
- **Ventajas:** Latencia mínima (nanosegundos en memoria) y cero complejidad de red.
- **Costos y riesgos:** Punto único de fallo (SPOF). Si el contenedor o proceso JVM falla, el servicio completo cae y se pierde el estado de las reservas confirmadas. Tampoco permite escalar horizontalmente la capa de API.

## Opciones consideradas
1. **Estado en memoria local por cada réplica Java (`STORAGE_MODE=local`):** Cada nodo gestiona su propio cupo en RAM sin comunicarse con los demás.
2. **Base de datos relacional (PostgreSQL) con bloqueo pesimista (`SELECT ... FOR UPDATE`):** Transacciones ACID en disco con contención por fila.
3. **Almacén compartido en memoria (Redis) con scripts Lua atómicos (`STORAGE_MODE=redis`):** Ejecución indivisible de validación de idempotencia, comprobación de cupo, decremento y registro de respuesta en una sola operación de red.

## Decisión y justificación
Se eligió la **Opción 3 (Redis con scripts Lua atómicos)** respaldado por 3 nodos Java *stateless* detrás de Nginx:
- **Por qué se descarta la Opción 1:** Como se demostró en el Experimento 4, sin estado compartido cada uno de los 3 nodos acepta hasta el límite local (15 lugares cada uno), confirmando 45 reservas para un evento de 15 lugares (sobreventa del 300%).
- **Por qué se prefiere Redis Lua sobre PostgreSQL:** Un script Lua ejecuta la lectura de idempotencia, la validación `cupo > 0`, el `DECR` y el `SET` de respuesta en un único viaje de red (*RTT*) sin riesgo de *deadlocks* ni agotamiento de *pools* de conexiones bajo ráfagas concurrentes, manteniendo una latencia promedio de ~57 ms.

## Consecuencias y límites
- **Tradeoff de consistencia vs. latencia (PACELC):** Se prioriza consistencia fuerte (*CP*) sobre disponibilidad absoluta en caso de partición hacia Redis; si Redis queda inaccesible, los nodos rechazan operaciones en lugar de permitir reservas inconsistentes.
- **Límite de despliegue:** En este prototipo se usa una única instancia de Redis con persistencia AOF (`--appendonly yes`). Para tolerar la caída del propio almacén de estado sería necesario incorporar Redis Sentinel o un clúster con quórum.