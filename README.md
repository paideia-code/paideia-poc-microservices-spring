# paideia-poc-microservices-spring

Laboratorio local de microservicios con Spring para repasar atributos de calidad usando una plataforma de cursos online como dominio.


## Arquitectura actual

```mermaid
flowchart LR
    Client --> GW
    Client -->|login| KC
    GW --> svc
    svc --> msg
    svc --> store
    svc --> obs

    Client(["Cliente / Postman"])

    subgraph svc["Servicios de negocio"]
        direction LR
        Enrollment["enrollment-service :8082"]
        Course["course-service :8081"]
        Payment["payment-service :8083"]
        Notification["notification-service :8086"]
        User["user-service :8084"]
        Content["content-service :8085"]
    end

    subgraph plat["Plataforma"]
        GW["api-gateway :8080"]
        EUR["discovery :8761"]
        CFG["config-server :8888"]
        CFR["config-repo"]
    end

    subgraph sec["Seguridad"]
        KC["Keycloak :8090"]
    end

    subgraph msg["Mensajería"]
        KF["Apache Kafka :9092"]
    end

    subgraph store["Persistencia"]
        PG[("PostgreSQL :15432")]
        MDB[("MongoDB :27017")]
        REDIS[("Redis :6379 · idempotencia")]
    end

    subgraph obs["Observabilidad · contenedor otel-lgtm"]
        PRO["Prometheus :9090"]
        GRF["Grafana :3000"]
        TEMPO["Tempo · trazas"]
        LOKI["Loki · logs"]
    end
```


## Flujos de negocio y casos de uso

1. Consulta pública del catálogo.
2. Registro e inicio de sesión en Keycloak.
3. Inscripción con pago simulado aprobado o rechazado y notificación mediante eventos.
4. Consulta de recursos propios: perfil, inscripciones y contenido comprado.
5. Administración de cursos y carga de contenidos.

```mermaid
flowchart LR
    subgraph A["Actores"]
        Admin["Administrador"]
        Visitante["Visitante"]
        Estudiante["Estudiante"]
    end

    subgraph F["Flujos de negocio"]
        F1["1. Consulta catálogo"]
        F2["2. Registro e inicio de sesión"]
        F3["3. Inscripción, pago y notificación"]
        F4["4. Recursos propios y contenido comprado"]
        F5["5. Gestiona cursos y contenidos"]
    end

    subgraph S["Servicios"]
        Course["course-service"]
        Content["content-service"]
        Identity["Keycloak"]
        User["user-service"]
        Enrollment["enrollment-service"]
        Payment["payment-service"]
        Notification["notification-service"]
    end

    Admin --> F5

    Visitante --> F1
    Visitante --> F2

    Estudiante --> F3
    Estudiante --> F4

    F1 --> Course
    F2 --> Identity
    F3 --> Enrollment
    F4 --> User
    F4 --> Enrollment
    F4 --> Content
    F5 --> Course
    F5 --> Content

    Enrollment -->|http /agregar endpoint| Course
    Enrollment -->|http /agregar endpoint| Payment
    Enrollment -->|evento vía Kafka| Notification

    Content -->|http /agregar endpoint| Enrollment
```


## Stack

| Componente | Versión / configuración |
| --- | --- |
| Java | 21 (`pom.xml`) |
| Spring Boot | 4.0.6 (`pom.xml`) |
| Spring Cloud | 2025.1.2 (`pom.xml`): Gateway, Eureka, Config y LoadBalancer |
| Cucumber | 7.34.3 (`pom.xml`) |
| PostgreSQL | `postgres:17-alpine` |
| MongoDB | `mongo:8` |
| Redis | `redis:7.4-alpine` |
| Keycloak | `quay.io/keycloak/keycloak:26.7` |
| Kafka | `apache/kafka:4.3.1` |
| Observabilidad | `grafana/otel-lgtm:0.33.0` |
| Kafka UI | `provectuslabs/kafka-ui:latest` (herramienta auxiliar) |


## Estructura de carpetas

```text
.mvn/               # Wrapper de maven
.vscode/            # Tareas de VS Code y scripts auxiliares para manejar ciclo de vida de los servicios
docker/             # Servicios dependencias y sus configuraciones (grafana, keycloak, postgres, kafka, etc), Compose y Dockerfile
platform/           # Servicios de plataforma (API Gateway, Eureka, Config Server y configuración compartida)
services/           # Servicios de negocio (content-service, course-service, enrollment-service, etc)
postman/            # Colección para recorrer las APIs
pom.xml             # Maven principal multimódulo
README.md           # Esta documentación
```


## Ejecución local

### Prerrequisitos

- **Docker con Docker Compose v2.**
- **Bash y `curl`.** En Windows, usar Git Bash; las tareas esperan Git instalado en `%ProgramFiles%\Git`.
- **Java 21**, solo para el modo híbrido. Maven viene incluido mediante Maven Wrapper (`mvnw`).
- **VS Code**, opcional para ejecutar las tareas del proyecto.

### Preparación del entorno

1. Iniciar Docker. Si se usa Docker Desktop, seleccionar el motor de contenedores Linux.
2. Desde la raíz del repositorio, copiar el archivo de variables y completar los valores necesarios:

   ```bash
   cp docker/.env.example docker/.env
   ```

   Compose carga `docker/.env` por estar junto a `compose.yml`; las terminales Maven no lo cargan automáticamente.

3. Verificar que estén disponibles los puertos: `3000`, `4317`, `4318`, `6379`, `8080–8087`, `8090`, `8761`, `8888`, `9090`, `9092`, `15432` y `27017`.

### Correo para notificaciones

#### Configurar remitente

Para enviar correos con Gmail, configurar:

- `MAIL_USERNAME`: correo del remitente.
- `MAIL_PASSWORD`: [contraseña de aplicación de Google](https://support.google.com/mail/answer/185833?hl=es). Requiere verificación en dos pasos y que esta opción esté disponible en la cuenta.

En modo **full**, definirlas en `docker/.env`. En modo **hybrid**, definirlas en el entorno de la terminal que inicia `notification-service` con Maven.

#### Configurar destinatario

El usuario debe registrarse en Keycloak con un correo válido al que tenga acceso: allí recibirá las notificaciones.

### Iniciar y detener el entorno

#### Perfiles por modo de ejecución

Elegir un perfil según dónde se ejecutarán las aplicaciones:

| Perfil | En Docker Compose | Con Maven |
| --- | --- | --- |
| `hybrid` | PostgreSQL, MongoDB, Redis, observabilidad, Keycloak, Kafka y Kafka UI | Plataforma y seis servicios de negocio |
| `full` | Todo el sistema | — |

Basta activar uno de los dos perfiles. Sin perfil, `up` no levanta servicios.

#### Opción 1: Docker completo

Ejecutar desde la raíz del proyecto:

```bash
# Construir y levantar todo
docker compose -f docker/compose.yml --profile full up -d --build

# Consultar estado y logs
docker compose -f docker/compose.yml --profile full ps
docker compose -f docker/compose.yml --profile full logs -f

# Detener sin borrar los datos
docker compose -f docker/compose.yml --profile full down
```

Esperar que los servicios estén disponibles antes de probar las APIs. Si falla una descarga de Maven, reintentar el arranque; la caché conserva las dependencias descargadas.

#### Opción 2: Docker + Maven

Levantar las dependencias:

```bash
docker compose -f docker/compose.yml --profile hybrid up -d
```

Iniciar cada aplicación en una terminal separada, desde la raíz. Esperar el arranque de Config Server y Eureka antes de continuar:

```bash
bash ./mvnw spring-boot:run -pl platform/config-server
bash ./mvnw spring-boot:run -pl platform/discovery
bash ./mvnw spring-boot:run -pl platform/api-gateway
bash ./mvnw spring-boot:run -pl services/course-service
bash ./mvnw spring-boot:run -pl services/payment-service
bash ./mvnw spring-boot:run -pl services/user-service
bash ./mvnw spring-boot:run -pl services/notification-service
bash ./mvnw spring-boot:run -pl services/enrollment-service
bash ./mvnw spring-boot:run -pl services/content-service
```

`docker/.env` solo se aplica a Compose. Para Maven, definir las variables en cada terminal; el correo actual requiere `MAIL_USERNAME` y `MAIL_PASSWORD`.

#### Opción 3: tareas de VS Code

1. Abrir la carpeta raíz de esta PoC en VS Code.
2. Presionar **Ctrl+P** y escribir `task ` (con un espacio al final).
3. Seleccionar la tarea:

| Tarea | Acción |
| --- | --- |
| `Entorno: up full (todo en docker)` | Levanta todo en Docker. |
| `Entorno: up hybrid (docker + maven)` | Levanta las dependencias en Docker y las aplicaciones con Maven. |
| `Entorno: down full (todo en docker)` | Baja los contenedores del modo completo. |
| `Entorno: down hybrid (docker + maven)` | Detiene las aplicaciones Java y baja sus dependencias Docker. |

### Puntos de verificación

#### Servicios y APIs

| Recurso | Dirección local |
| --- | --- |
| API Gateway | [localhost:8080](http://localhost:8080) |
| Catálogo público | [localhost:8080/courses](http://localhost:8080/courses) |
| Eureka | [localhost:8761](http://localhost:8761) |
| Keycloak | [localhost:8090](http://localhost:8090) |
| Descubrimiento OIDC | [Configuración del realm](http://localhost:8090/realms/paideia/.well-known/openid-configuration) |
| Grafana | [localhost:3000](http://localhost:3000) |
| Prometheus | [localhost:9090](http://localhost:9090) |
| Kafka UI | [localhost:8087](http://localhost:8087) |

Usar `postman/paideia-poc-microservices-spring.postman_collection.json` para recorrer las APIs y contrastar sus solicitudes con los contratos actuales.

#### Idempotencia de inscripciones

`POST /enrollments` requiere `Idempotency-Key` con un UUID generado por el cliente. En Postman, definir `enrollment_idempotency_key` y conservarlo al reintentar; usar otro UUID para una inscripción nueva.

- Mismo usuario, clave y datos: devuelve `201`, el mismo cuerpo y la ubicación de la inscripción original, sin volver a solicitar el pago ni publicar el evento.
- Misma clave con otro curso, correo del usuario o cabecera `X-Payment-Simulation`: devuelve `409`. Omitir esa cabecera también cuenta como un valor distinto de enviarla explícitamente.
- Petición en curso o con resultado incierto tras un fallo: devuelve `409` al reintentar. Verificar lo ocurrido antes de crear otra petición; no se recuperan automáticamente operaciones incompletas.
- Redis no disponible al reservar: devuelve `503` sin iniciar la inscripción.

La ventana es de 24 horas desde la primera reserva (`ENROLLMENT_IDEMPOTENCY_TTL`). Al expirar o perderse la clave termina esta protección. Las precondiciones que fallan antes de solicitar el pago liberan la reserva.

Redis usa un volumen, AOF y `noeviction`. Esto no hace atómicos Redis, PostgreSQL, Kafka ni el pago HTTP; quedan pendientes la recuperación de fallos parciales y la idempotencia de Payments. En modo híbrido se conecta a `localhost:6379`; si se cambia el puerto, definir `REDIS_PORT` también en la terminal Maven.

#### Validar la configuración de Compose

Comprobar los dos perfiles sin iniciar contenedores:

```bash
docker compose -f docker/compose.yml --profile hybrid config --quiet
docker compose -f docker/compose.yml --profile full config --quiet
```

#### Ejecutar las pruebas

Desde la raíz del proyecto:

```bash
bash ./mvnw test
```

