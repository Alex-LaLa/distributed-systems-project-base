# Arquitectura

<!-- Dibuja procesos y servicios como nodos separados. Indica las conexiones de red. -->

```mermaid
flowchart LR
    client[Cliente] --> serviceA[Servicio A]
    serviceA --> serviceB[Servicio B]
```

## Recorrido de la operación remota
1. [Solicitud]
2. [Validación y procesamiento]
3. [Respuesta o error observable]

## Descubrimiento y direccionamiento
[Explica cómo localiza cada proceso al otro.]
