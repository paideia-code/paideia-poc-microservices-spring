# 3. Payments asíncrono y contratos de mensajes

Estado: pendiente. Empezar después de validar la [guía 2](02-kafka-reintentos-dlt-y-reprocesamiento.md).

Siguiente: [4. Saga, orquestación y fan-out](04-saga-orquestacion-y-fanout.md).

## Qué se aprende

Atributos: **confiabilidad**, capacidad de evolución y comportamiento ante indisponibilidad.

La API dejará de esperar el resultado del pago. Una inscripción se crea pendiente y se completa cuando llega un resultado por Kafka. Esto reduce la dependencia temporal entre Enrollment y Payments, pero introduce estados intermedios y consistencia eventual.

No elimina la necesidad de timeouts, contratos, idempotencia o autorización.

## Situación actual y objetivo

Hoy `EnrollmentService.enroll` consulta Courses, llama `PaymentClient.process` por HTTP, guarda ENROLLED o REJECTED y escribe EnrollmentCreatedEvent en su Outbox.

Objetivo:

~~~mermaid
sequenceDiagram
    participant C as Cliente
    participant E as Enrollment
    participant K as Kafka
    participant P as Payments
    C->>E: POST /enrollments
    E->>E: Guardar PAYMENT_PENDING + comando en Outbox
    E-->>C: 201 + Location + inscripción pendiente
    E->>K: payment.commands
    K->>P: ProcessPayment
    P->>P: Guardar pago + resultado en Outbox
    P->>K: payment.events
    K->>E: PaymentApproved o PaymentRejected
    E->>E: Actualizar inscripción + evento final en Outbox
    C->>E: GET /enrollments/{id}
    E-->>C: Estado actual
~~~

Las escrituras dobles del dibujo son transacciones PostgreSQL **locales**, una por servicio; Kafka no convierte ambas bases en una sola transacción.

## Paso 1. Definir contratos antes de tocar el flujo

Crear contratos versionados en `docs/contracts/` cuando se implemente esta etapa. No es necesario un módulo Java compartido: cada servicio puede tener records propios, compatibles con el JSON acordado.

Convenciones propuestas:

| Campo | Significado |
| --- | --- |
| messageId | UUID estable de ese comando o evento; no cambia en una redelivery. |
| type | Nombre del comando o hecho. |
| schemaVersion | Versión del esquema, inicialmente 1. |
| occurredAt | Instante UTC de creación del mensaje. |
| correlationId | Identifica el proceso completo; usar enrollmentId. |
| causationId | messageId del mensaje que causó este; puede ser null en el primer comando. |
| aggregateId | Identificador del agregado; en este flujo se usará enrollmentId para correlación y key. |
| data | Datos necesarios para ejecutar o comprender el mensaje. |

Ejemplo de comando:

~~~json
{
  "messageId": "aaaaaaaa-0000-4000-8000-000000000001",
  "type": "ProcessPayment",
  "schemaVersion": 1,
  "occurredAt": "2026-11-25T12:00:00Z",
  "correlationId": "bbbbbbbb-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateId": "bbbbbbbb-0000-4000-8000-000000000001",
  "data": {
    "enrollmentId": "bbbbbbbb-0000-4000-8000-000000000001",
    "studentId": "cccccccc-0000-4000-8000-000000000001",
    "amount": 149.99,
    "currency": "USD",
    "simulation": "APPROVED"
  }
}
~~~

USD es una convención propuesta para el laboratorio. El modelo actual no tiene moneda: elegirla explícitamente antes de incorporar el campo. Utilizar BigDecimal para el importe.

El precio se obtiene de Courses y se guarda como snapshot al crear la inscripción. No confiar en un precio enviado por el cliente ni volver a consultar un precio diferente durante el pago.

El comando es una petición a Payments. PaymentApproved es un hecho publicado después del commit de su resultado. Un rechazo de negocio no es una excepción técnica para enviar a DLT.

## Paso 2. Definir tópicos, keys y grupos

| Tópico | Tipo | Key | Grupo consumidor inicial |
| --- | --- | --- | --- |
| `payment.commands` | ProcessPayment | enrollmentId | payment-service |
| `payment.events` | PaymentApproved / PaymentRejected | enrollmentId | enrollment-service |
| `enrollment.events` | Evento final de inscripción | enrollmentId | notification-service |

Crear NewTopic con una partición y una réplica en los servicios responsables. Declaraciones repetidas deben coincidir. Configurar además DLT por consumidor, reutilizando la práctica anterior.

No crear grupos nuevos en cada arranque. Cambiar el nombre del grupo crea otro historial de offsets y puede reprocesar datos retenidos.

El evento final de inscripción conserva inicialmente el contrato plano EnrollmentCreatedEvent para no cambiar Notification al mismo tiempo. La evolución del contrato de inscripción se hace explícitamente en la guía 4.

## Paso 3. Preparar las bases con migraciones nuevas

No modificar migraciones que ya se ejecutaron.

### Enrollment

La última migración actual es V2__create_outbox_events.sql. Elegir el siguiente número libre al implementar.

Agregar snapshot de importe, moneda, título y destinatario si son necesarios para reconstruir los mensajes finales. Los datos históricos pueden quedar nulos hasta tener una estrategia de backfill fiable; no inventar el importe original consultando el precio actual.

Antes de agregar unicidad para estados activos, detectar duplicados:

~~~sql
SELECT student_id, course_id, count(*)
FROM enrollments
WHERE status IN ('PAYMENT_PENDING', 'PAYMENT_REVIEW', 'ENROLLED')
GROUP BY student_id, course_id
HAVING count(*) > 1;
~~~

Resolver los casos encontrados con una decisión de negocio. Después reemplazar el índice que hoy solo protege ENROLLED:

~~~sql
ALTER TABLE enrollments DROP CONSTRAINT enrollments_status_check;

ALTER TABLE enrollments ADD CONSTRAINT enrollments_status_check
CHECK (status IN ('REQUESTED', 'PAYMENT_PENDING', 'PAYMENT_REVIEW', 'ENROLLED', 'REJECTED'));

DROP INDEX idx_enrollments_student_course_enrolled;

CREATE UNIQUE INDEX idx_enrollments_student_course_active
ON enrollments (student_id, course_id)
WHERE status IN ('PAYMENT_PENDING', 'PAYMENT_REVIEW', 'ENROLLED');
~~~

PAYMENT_REVIEW ya existe en el enum, pero no en la restricción actual de PostgreSQL. No usar COURSE_VALIDATED solo porque aparece en el enum: agregarlo requiere definir su necesidad y migrar la restricción.

La unicidad PostgreSQL es la defensa final frente a dos peticiones concurrentes con claves Redis distintas.

### Payments

La tabla actual contiene importe, estado y motivo; no tiene enrollmentId.

Agregar:

- enrollment_id y student_id para los pagos del flujo nuevo.
- currency.
- processed_payment_commands con message_id único.
- outbox_events.
- Índice único de enrollment_id para impedir dos pagos del mismo proceso.

No exigir enrollment_id a pagos HTTP históricos que no lo tienen. PostgreSQL permite varios null en un índice único ordinario. Para el flujo Kafka, validarlo como obligatorio en la aplicación.

La clave de negocio y messageId resuelven problemas distintos: dos comandos con distinto messageId podrían estar solicitando el mismo pago.

## Paso 4. Generalizar lo mínimo el Outbox de Enrollment

El publicador actual solo conoce EnrollmentCreatedEvent y un tópico fijo.

1. Agregar topic, message_key, message_type y schema_version a outbox_events.
2. Completar las filas existentes con enrollment.events, enrollment_id como key y el tipo legado.
3. Hacer obligatorios los campos operativos después de completar el backfill.
4. Conservar payload como JSON textual.
5. Cambiar el writer para aceptar el destino y el contrato correspondiente.
6. Cambiar el publicador a KafkaTemplate<String, String>.
7. Usar StringSerializer para el valor y enviar el JSON sin volver a serializarlo como un String JSON entre comillas.
8. Conservar id/messageId, created_at y published_at.

El mensaje debe verse en Kafka UI como un objeto JSON, no como una cadena que contiene JSON escapado.

La creación de inscripción y comando siguen dentro del mismo @Transactional. El método writer puede conservar Propagation.MANDATORY para exigir una transacción existente.

Preparar un Outbox equivalente en Payments. No hace falta construir una librería genérica antes de tener dos implementaciones pequeñas y entendidas.

## Paso 5. Cambiar la creación de la inscripción

Modificar EnrollmentService.enroll con este algoritmo:

1. Obtener studentId y correo del JWT validado, como ahora.
2. Consultar y validar el curso mediante la interfaz HTTP existente.
3. Revisar si ya hay una inscripción activa.
4. Guardar la inscripción en PAYMENT_PENDING, sin paymentId.
5. Guardar el snapshot necesario para pagos y notificaciones.
6. Generar ProcessPayment y escribirlo en el Outbox.
7. Confirmar la transacción y devolver el DTO pendiente.

Retirar de este camino la llamada PaymentClient.process. El circuit breaker, retry y bulkhead de Courses permanecen porque esa consulta sigue siendo HTTP.

Mantener 201 Created y Location: el recurso inscripción ya existe, aunque el pago aún no haya terminado. Una alternativa sería 202 para otro contrato, pero no combinar ambas sin necesidad.

El IdempotencyFilter actual guarda respuestas con estado menor a 500, por lo que conservará el 201 pendiente. Una repetición de POST debe devolver esa misma respuesta. **Para conocer el resultado nuevo se usa GET**, no se espera que Redis reescriba la respuesta original cuando llegue el pago.

La clave HTTP sigue siendo opcional en la implementación mínima actual. No asumir el contrato más estricto que todavía describe una parte del README.

## Paso 6. Agregar el consumidor en Payments

Agregar el starter Kafka administrado por el parent, sin fijar otra versión de Spring Kafka, y configurar:

- En hybrid: bootstrap localhost:9092.
- En full: KAFKA_BOOTSTRAP_SERVERS=kafka:29092.
- Grupo payment-service, enable-auto-commit false y ack-mode record.
- Deserialización String y parsing explícito, como en la guía 2.
- Productor String/String para el Outbox.

Algoritmo de ProcessPayment en un servicio transaccional:

1. Validar tipo, versión, identificadores, importe y moneda.
2. Registrar messageId con INSERT ... ON CONFLICT DO NOTHING.
3. Si el comando ya se procesó, retornar sin cobrar ni crear otro resultado.
4. Buscar un pago por enrollmentId.
5. Si ya existe para otro messageId, comparar identidad e importe. Si coinciden, no cobrar otra vez; conservar el resultado original. Si difieren, registrar un conflicto operativo y no reemplazar el pago.
6. Resolver la simulación local y guardar APPROVED o REJECTED.
7. Crear PaymentApproved o PaymentRejected en el Outbox.
8. Confirmar todo en una transacción PostgreSQL.

El índice único de enrollmentId protege también la carrera entre dos consumidores. Traducir el conflicto sin dejar una transacción marcada rollback-only continuando como si estuviera sana; usar INSERT ... ON CONFLICT o volver a leer en una transacción posterior.

Una excepción técnica revierte el registro de comando, el pago y el Outbox para permitir el reintento. Un rechazo de negocio confirma los tres, con PaymentRejected.

Mantener la simulación restringida al laboratorio. El header HTTP X-Payment-Simulation debe copiarse explícitamente al comando si se desea conservar esa práctica: Kafka no hereda los headers HTTP.

## Paso 7. Publicar el resultado

Ejemplo de data de PaymentApproved:

~~~json
{
  "paymentId": "dddddddd-0000-4000-8000-000000000001",
  "enrollmentId": "bbbbbbbb-0000-4000-8000-000000000001",
  "studentId": "cccccccc-0000-4000-8000-000000000001",
  "amount": 149.99,
  "currency": "USD",
  "status": "APPROVED",
  "failureReason": null
}
~~~

El envelope tiene messageId nuevo y causationId igual al del comando. Mantener correlationId y key de enrollmentId. Para rechazo usar type PaymentRejected, status REJECTED y motivo de negocio.

El publicador de Payments sigue la misma regla que Enrollment: confirmar envío y después marcar published_at; aceptar posibles redeliveries.

## Paso 8. Consumir el resultado en Enrollment

Crear una tabla processed_payment_events y un listener transaccional.

1. Validar el contrato.
2. Registrar messageId con unicidad.
3. Bloquear o actualizar condicionalmente la inscripción esperada.
4. Comprobar studentId, importe, moneda y estado compatible.
5. Si aprueba, asignar paymentId y pasar a ENROLLED.
6. Si rechaza, pasar a REJECTED.
7. Escribir el evento final de inscripción en el Outbox.
8. Confirmar todo junto.

No sobrescribir un estado terminal con cualquier mensaje nuevo solo porque tenga otro UUID. La guía 4 especifica las transiciones y los resultados tardíos.

Un mensaje para una inscripción inexistente debe tratarse como inconsistencia, con intentos limitados y DLT. No fabricar una inscripción incompleta para absorberlo.

## Paso 9. Exponer y proteger la consulta de estado

Revisar GET /enrollments/{id}. Hoy recibe solo el UUID, sin comprobar en ese método quién es su propietario.

Al incorporar el polling:

1. Recibir el JWT validado.
2. Buscar por id y studentId, o comprobar propiedad con una política explícita.
3. Permitir acceso administrativo solo si se necesita y se valida su rol.
4. Probar que otro estudiante no puede consultar una inscripción ajena.

GET /enrollments/me actualmente filtra ENROLLED. Decidir si debe incluir pendientes y rechazadas o mantenerlo como “cursos adquiridos”; no cambiar su significado sin documentarlo.

## Paso 10. Probar desde Postman

Usar un usuario de prueba que no esté inscrito en el curso elegido.

~~~http
POST http://localhost:8080/enrollments
Authorization: Bearer <access_token>
Content-Type: application/json
Idempotency-Key: pago-async-001
X-Payment-Simulation: APPROVED

{"courseId":"11111111-0000-0000-0000-000000000002"}
~~~

Respuesta: 201, id de inscripción y status PAYMENT_PENDING. Guardar el id y consultar:

~~~http
GET http://localhost:8080/enrollments/<enrollmentId>
Authorization: Bearer <access_token>
~~~

Como Payments puede ser rápido, el primer GET ya podría mostrar ENROLLED. Para observar el pendiente, detener Payments antes de crear la inscripción.

| Caso | Acción | Resultado |
| --- | --- | --- |
| Pago aprobado | APPROVED | PAYMENT_PENDING → ENROLLED. |
| Pago rechazado | REJECTED, otro usuario/operación | PAYMENT_PENDING → REJECTED. |
| Payments detenido | Crear, consultar y luego reiniciar Payments | Pendiente y posteriormente resultado. |
| Kafka detenido | Crear y luego recuperar Kafka | Comando pendiente en Outbox, luego publicación. |
| Mismo POST y misma clave | Repetir sin cambiar datos | Misma respuesta pendiente; un proceso de pago. |
| Comando duplicado | Republicar con mismo messageId | Un pago y un resultado lógico. |
| Otra clave HTTP, mismo curso y usuario | Ejecutar en paralelo | Una inscripción activa como máximo. |

## Paso 11. Cerrar la transición

Cuando el flujo nuevo esté probado:

- Retirar PaymentClient y su configuración HTTP de Enrollment si ya no tienen consumidores.
- Mantener o retirar POST /payments según su utilidad de laboratorio. Si se conserva, no hacerlo un segundo camino sin deduplicación para cobrar la misma inscripción.
- Actualizar el contrato Postman y los ejemplos de respuesta pendiente.
- Confirmar que Notification recibe el resultado final, no una confirmación de pago antes de que este exista.
- Registrar que el pago es simulado. Un proveedor real requerirá su propia idempotencia y reconciliación.

## Criterios de terminado

- [ ] El POST no depende de la disponibilidad inmediata de Payments.
- [ ] Pending, aprobado y rechazado se pueden observar por separado.
- [ ] Cada servicio confirma negocio y Outbox en su propia transacción.
- [ ] Duplicados técnicos y solicitudes concurrentes no producen otro pago.
- [ ] Los contratos conservan IDs estables y no contienen access_token o refresh_token.
- [ ] Una consulta de estado no expone inscripciones de otro usuario.

