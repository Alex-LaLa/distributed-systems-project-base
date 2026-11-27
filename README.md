# Proyecto integrador — Sistemas Distribuidos

Esta base contiene las instrucciones, escenarios asignados, plantillas y entornos de desarrollo para el proyecto integrador del curso. **No contiene una solución de referencia.** Cada alumno trabajará en su propio fork y resolverá solamente el escenario que le corresponde.

## Cómo empezar

1. En GitHub, crea tu propio **fork** de [`jrenewhite/distributed-systems-project-base`](https://github.com/jrenewhite/distributed-systems-project-base). No trabajes directamente en el repositorio fuente.
2. Clona tu fork y abre esa carpeta en VS Code.
3. Elige un solo Dev Container de la tabla siguiente. En VS Code ejecuta **Dev Containers: Reopen in Container** y selecciona el entorno de tu lenguaje. También puedes iniciarlo con la instrucción de terminal indicada.
4. Trabaja en tu fork, registra decisiones y evidencia con las plantillas y conserva instrucciones que permitan reproducir tu solución.

No se crean cinco repositorios de proyectos por escenario: hay una sola base y cada alumno crea su propio fork.

## Entornos disponibles

Cada Dev Container tiene su propio runtime y Dockerfile. Se construye e inicia únicamente el entorno seleccionado; los otros cuatro no se levantan.

| Lenguaje | Entorno | Versiones base | Inicio desde la raíz del repositorio |
| --- | --- | --- | --- |
| Python | `python` | Python 3.12 | `devcontainer up --workspace-folder . --config .devcontainer/python/devcontainer.json` |
| Java | `java` | JDK 21, Maven 3.10.2 | `devcontainer up --workspace-folder . --config .devcontainer/java/devcontainer.json` |
| JavaScript | `javascript` | Node.js 26 LTS, npm incluido | `devcontainer up --workspace-folder . --config .devcontainer/javascript/devcontainer.json` |
| C# | `csharp` | .NET SDK 10 LTS | `devcontainer up --workspace-folder . --config .devcontainer/csharp/devcontainer.json` |
| Go | `go` | Go 1.27.4 | `devcontainer up --workspace-folder . --config .devcontainer/go/devcontainer.json` |

Se necesita Docker Engine/Desktop y VS Code con la extensión Dev Containers, o bien Docker y Dev Container CLI para usar los comandos. El contenedor de desarrollo incluye el runtime elegido, Git, Make, `curl`, `jq`, utilidades DNS, `protoc`, `grpcurl` y Docker CLI con Compose v2. Docker Compose servirá para levantar procesos, proxies, colas, workers u otros servicios que requiera la arquitectura que diseñes; no se inicia ninguna arquitectura de ejemplo automáticamente.

Las bibliotecas y generadores específicos del proyecto se agregan con el administrador del lenguaje elegido (pip, Maven, npm, NuGet o módulos Go). El JDK proporciona Java RMI. COM/DCOM, CORBA/IDL, LVS, Beowulf, GridEngine y Slurm se estudian como tecnologías históricas o comparativas y no se requieren como SDKs dentro de los cinco entornos.

Para comprobar herramientas desde un Dev Container ya iniciado:

```bash
./scripts/check-tooling.sh python
./scripts/smoke-network.sh
```

Cambia `python` por `java`, `javascript`, `csharp` o `go` según el entorno que levantaste. La prueba de red usa una red Compose local temporal y se limpia al terminar.

## Asignaciones y escenarios

Las iniciales identifican la elección indicada para cada estudiante. La base contiene cinco escenarios elegidos; cada fork conserva este índice, pero cada alumno debe desarrollar solo el escenario asignado a sus iniciales.

| Iniciales | Escenario |
| --- | --- |
| CCH | [TaskHive](scenarios/escenario-10-taskhive.pdf) |
| DDJNE | [Webflix](scenarios/escenario-09-webflix.pdf) |
| AEFG | [UniEventos](scenarios/escenario-08-unieventos.pdf) |
| JERG | [CaféNube](scenarios/escenario-02-cafenube.pdf) |
| JALC | [LabTrack](scenarios/escenario-06-labtrack.pdf) |

### CCH — TaskHive: asignación y seguimiento de trabajos

Diseña un prototipo que reciba tareas seguras de dos tipos, las distribuya entre al menos dos trabajadores y permita consultar el estado y resultado de cada tarea por su identidad. El problema central es saber qué trabajador atendió cada trabajo y qué ocurre si falla o se reintenta. Define cómo se distingue un reintento de una tarea nueva y cómo se evita ejecutar código arbitrario. Una comparación entre un trabajador único y varios trabajadores puede mostrar cuándo la distribución ayuda y qué costo agrega.

### DDJNE — Webflix: procesamiento reproducible de archivos

Diseña un proceso que tome un lote pequeño de archivos sintéticos, aplique una transformación determinista y reúna resultados identificables. Compara una ejecución centralizada con una ejecución en varios workers y mide el tiempo o capacidad con un procedimiento repetible. Considera qué sucede cuando se interrumpe un archivo y cómo se registran los trabajos incompletos. No uses material con copyright ni implementes una plataforma de streaming; no se requiere codificación real de video.

### AEFG — UniEventos: cupo limitado con solicitudes concurrentes

Simula un evento de aforo fijo y recibe solicitudes concurrentes de reservación. El problema es preservar el cupo disponible bajo concurrencia y responder con claridad si una solicitud queda confirmada o rechazada. Demuestra que las reservas confirmadas nunca superan el aforo y define el resultado de repetir la misma solicitud después de un timeout. No se requieren pagos, boletos ni datos personales reales.

### JERG — CaféNube: pedidos repetidos durante un pico

Simula un menú pequeño y una operación de recepción de pedidos con identificadores, además de una forma de consultar su estado. Genera un pico reproducible de solicitudes y reenvía deliberadamente una petición para estudiar cómo evitar que el mismo pedido se procese dos veces. Registra respuestas, tiempos y el efecto de una demora o interrupción. Pagos, inventario real y plataformas comerciales quedan fuera del alcance.

### JALC — LabTrack: análisis asíncrono consultable

Diseña un flujo que acepte un trabajo de análisis determinista sobre datos sintéticos, lo asigne a uno o más workers y permita consultar su estado y resultado sin mantener una petición abierta durante todo el procesamiento. Simula la caída de un worker y explica si el trabajo se reintenta, se recupera o queda fallido; identifica qué pasa al repetir una solicitud. No uses muestras biológicas, datos médicos ni información personal.

## Requisitos comunes

El proyecto debe demostrar una necesidad concreta de distribución y comparar la propuesta con una alternativa centralizada razonable. La solución debe incluir:

- Al menos dos procesos o servicios independientes que se comuniquen por red.
- Una operación remota observable con contrato, entradas, salidas y manejo de errores explicados.
- Una propiedad distribuida pertinente al escenario: coordinación, mensajería, paralelismo, balanceo, escalabilidad o resiliencia. No es necesario implementar todas.
- Al menos un fallo controlado, con evidencia de degradación, recuperación o límite observado.
- Ejecución reproducible, pruebas, logs o métricas relevantes y una explicación de costos y tradeoffs.

Puedes elegir cualquiera de los cinco lenguajes soportados. No es necesario implementar COM/DCOM, RMI, CORBA, LVS o HPC en tu solución; esos temas se estudian en las sesiones correspondientes. Las plantillas de [`templates/`](templates/) son guías vacías, no respuestas.

## Estructura de tu fork

Se recomienda mantener en la raíz un `README.md` con el problema, cómo ejecutar y probar la solución, y enlaces a:

- `architecture.md`: diagrama y recorrido de una operación.
- `decisions/`: decisiones técnicas y alternativa centralizada considerada.
- `experiments/`: mediciones, configuraciones y observaciones.
- `tests/`: comprobaciones reproducibles.
- `AI_USAGE.md`: declaración breve del apoyo de IA, revisión y decisiones verificadas.

Copia las plantillas que necesites desde [`templates/`](templates/) y adáptalas a tu caso. No hay una arquitectura, base de datos, cola, proxy o framework obligatorio. Las fechas, modalidad de entrega y rúbrica final se comunicarán por separado.
