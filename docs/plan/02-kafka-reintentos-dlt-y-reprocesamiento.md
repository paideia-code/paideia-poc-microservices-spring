# 2. Kafka: reintentos, DLT y reprocesamiento

Estado: pendiente. Completar sobre el flujo actual antes de cambiar Payments.

Anterior: [1. Formato](01-formato-y-convenciones.md). Siguiente: [3. Payments asíncrono](03-payments-asincrono-y-contratos.md).

## Qué se aprende

Atributos principales: **confiabilidad**, recuperación ante fallos y **observabilidad**.

| Concepto | Responsabilidad |
| --- | --- |
| Outbox | Conservar el mensaje que debe publicarse junto a la transacción de negocio. |
| Reintento del publicador | Volver a intentar llegar a Kafka cuando no se pudo publicar. |
| Reintento del consumidor | Repetir un procesamiento que falló. |
| DLT: Dead Letter Topic | Conservar un mensaje que el consumidor no pudo procesar. |
| Idempotencia persistente | Evitar repetir efectos locales de un evento ya procesado. |
| Reprocesamiento | Volver a presentar un mensaje después de resolver su causa de fallo. |

El mensaje no desaparece por estar en DLT, pero tampoco se procesa correctamente por estar guardado allí.

## Punto de partida comprobado

- Tópico `enrollment.events`, una partición y una réplica.
- Enrollment persiste la inscripción y `outbox_events` en una transacción PostgreSQL.
- `OutboxPublisher` publica cada dos segundos, espera la confirmación y marca `published_at`.
- Notification registra `event_id` en `processed_enrollment_events` con `ON CONFLICT DO NOTHING`.
- El listener de Notification usa una transacción JPA.
- `NotificationService.create` captura `MailException`, guarda `FAILED` y retorna normalmente. Para Kafka eso es una ejecución correcta: ese error no activa los reintentos.

Archivos principales:

~~~text
services/notification-service/src/main/java/io/paideia/notification/service/
  config/KafkaTopicConfig.java
  service/events/EnrollmentEventConsumer.java
  service/events/EnrollmentCreatedEvent.java
  service/NotificationService.java
  model/repository/NotificationRepository.java
platform/config-repo/notification-service.yml
~~~

## Paso 1. Acordar una práctica mínima

Usar inicialmente reintentos bloqueantes del listener: tres intentos totales, separados por dos segundos, y después DLT.

Para una partición y poco tráfico es fácil de observar. Mientras se reintenta un registro, se retrasa el procesamiento que dependa de ese hilo. Los retry topics permiten otro modelo, pero pueden alterar el orden y no son necesarios para la primera implementación.

No agregar simultáneamente `@RetryableTopic` y un `DefaultErrorHandler` que reintente lo mismo.

## Paso 2. Simplificar la lectura del JSON

Propuesta para esta práctica: consumir el valor Kafka como String y deserializarlo explícitamente dentro del listener. El evento sigue siendo JSON; se evita configurar varios serializadores para recuperar mensajes inválidos en DLT.

En `platform/config-repo/notification-service.yml`, conservar bootstrap, grupo, earliest y observación; configurar:

~~~yaml
spring:
  kafka:
    consumer:
      enable-auto-commit: false
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
    producer:
      acks: all
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.apache.kafka.common.serialization.StringSerializer
    listener:
      ack-mode: record
      observation-enabled: true
~~~

Este bloque se integra en `spring.kafka` existente: no crear un segundo `spring` ni sobrescribir otras propiedades. Retirar de ese consumidor las propiedades JSON y delegate deserializer que ya no se usan.

El productor de Enrollment puede continuar enviando el evento con su serializador JSON. Notification recibe ese JSON como texto.

## Paso 3. Separar datos inválidos de fallos temporales

Crear excepciones propias que hereden de RuntimeException:

| Excepción propuesta | Ejemplo | Tratamiento |
| --- | --- | --- |
| `InvalidEnrollmentEventException` | JSON inválido, eventId ausente o contrato incompatible. | DLT sin reintentar. |
| `InvalidNotificationException` | Destinatario ausente o configuración de remitente inválida. | DLT sin reintentar. |
| `NotificationDeliveryException` | Conexión SMTP interrumpida o fallo temporal. | Reintentar y luego DLT. |

No llamar permanente a toda `MailSendException`: puede envolver causas transitorias o definitivas. Clasificar las causas conocidas y conservar una política limitada para las desconocidas. Una contraseña incorrecta se corrige operativamente antes del reprocesamiento.

En el listener, agregar `ObjectMapper` de Jackson 3, que el proyecto importa desde `tools.jackson.databind`:

~~~java
private EnrollmentCreatedEvent readEvent(String payload) {
    try {
        var event = objectMapper.readValue(payload, EnrollmentCreatedEvent.class);
        if (event == null || event.eventId() == null || event.enrollmentId() == null || event.studentId() == null) {
            throw new InvalidEnrollmentEventException("Faltan identificadores obligatorios");
        }
        return event;
    } catch (tools.jackson.core.JacksonException ex) {
        throw new InvalidEnrollmentEventException("El mensaje no cumple el contrato", ex);
    }
}
~~~

Agregar constructores con mensaje y causa a las excepciones. El ejemplo es un fragmento para incorporar a la clase, no otra implementación paralela.

Cambiar la firma del listener a `consume(String payload)`. Dentro, leer el evento y mantener el orden actual: registrar eventId, omitir duplicados y crear notificación. Mantener `@Transactional` sobre ese método público.

## Paso 4. Hacer que el fallo llegue al listener

En `NotificationService.create`:

1. Validar el destinatario antes de guardar y antes de enviar.
2. Si falta, lanzar `InvalidNotificationException`.
3. Conservar la creación de la entidad y el envío.
4. Si el envío falla, lanzar una excepción propia adecuada conservando la causa.
5. Retornar solo cuando el procesamiento haya finalizado correctamente.

Eliminar el retorno exitoso que actualmente deja `FAILED` después de un error SMTP. No capturar la excepción en `EnrollmentEventConsumer` para convertirla en un log y continuar.

Al propagarse la excepción, la transacción PostgreSQL revierte tanto la notificación como el registro de evento procesado. El siguiente intento podrá entrar de nuevo. El registro de deduplicación debe confirmarse en la misma transacción que el efecto local.

**Límite de esta primera práctica:** SMTP no participa en la transacción PostgreSQL. Si el servidor acepta el correo y después falla el commit, podría enviarse dos veces. La tabla de eventos procesados no garantiza envío externo exactamente una vez.

Una evolución posible es aceptar el evento y crear una entrega pendiente en una transacción, y enviar con un worker separado. En ese diseño los reintentos de SMTP pertenecen al worker, no al listener Kafka. No mezclar ambos modelos mientras se aprende la primera versión.

## Paso 5. Crear el tópico DLT

Agregar en `KafkaTopicConfig` de Notification:

~~~java
@Bean
NewTopic enrollmentNotificationsDlt() {
    return TopicBuilder.name("enrollment.events.notification.dlt").partitions(1).replicas(1).build();
}
~~~

El nombre incluye al consumidor: cuando existan varios grupos, el fallo de uno no significa que los demás hayan fallado.

Los tópicos de origen y DLT tendrán inicialmente una partición. Si se aumenta el número de particiones, revisar el destino porque conservaremos el número de partición original.

Una réplica es adecuada para este laboratorio de un broker; no ofrece tolerancia a la pérdida de ese broker.

## Paso 6. Configurar la recuperación

Crear `config/KafkaErrorHandlingConfig.java` en Notification:

~~~java
@Bean
DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
    var recoverer = new DeadLetterPublishingRecoverer(template,
            (record, ex) -> new TopicPartition("enrollment.events.notification.dlt", record.partition()));
    recoverer.setFailIfSendResultIsError(true);

    var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(2000L, 2L));
    handler.addNotRetryableExceptions(InvalidEnrollmentEventException.class, InvalidNotificationException.class);
    return handler;
}
~~~

Imports principales:

~~~text
org.springframework.kafka.listener.DefaultErrorHandler
org.springframework.kafka.listener.DeadLetterPublishingRecoverer
org.springframework.kafka.core.KafkaTemplate
org.apache.kafka.common.TopicPartition
org.springframework.util.backoff.FixedBackOff
org.springframework.context.annotation.Bean
org.springframework.context.annotation.Configuration
~~~

Dos reintentos más el primer intento dan **tres ejecuciones totales**.

Usar la factory autoconfigurada por Boot y comprobar que adopta este handler. Si se define una factory propia, asignarle explícitamente el mismo common error handler y conservar los customizers de Boot.

Esta guía usa una transacción **JPA** en el método, sin transacción Kafka del contenedor. Si más adelante se habilita esta última, revisar el diseño con `DefaultAfterRollbackProcessor`. No son la misma transacción.

El envío a DLT debe confirmarse antes de considerar recuperado el registro. Si publicar en DLT falla, el error debe propagarse: no avanzar como si estuviera resuelto.

## Paso 7. Probar un mensaje válido

1. Reiniciar Notification para cargar la configuración.
2. Crear una inscripción con un usuario nuevo para ese curso.
3. Revisar el evento en Kafka UI, `http://localhost:8087`.
4. Revisar `processed_enrollment_events` y `notifications`.
5. Confirmar que el correo se envió y que no apareció un registro en DLT.

Desde la raíz, en modo full:

~~~bash
docker compose -f docker/compose.yml --profile full up -d --build notification-service
docker compose -f docker/compose.yml --profile full logs -f notification-service
~~~

En hybrid reiniciar su proceso Maven. No interpretar `up -d` como disponibilidad de la aplicación.

## Paso 8. Simular fallos sin tocar el servicio de correo

Agregar un simulador pequeño detrás de una propiedad local, por ejemplo `notifications.simulation.enabled`, desactivada por defecto.

1. Cambiar temporalmente el argumento del listener a `ConsumerRecord<String, String>` para poder leer headers y `record.value()`.
2. Reconocer el header Kafka `X-Notification-Simulation`.
3. Aceptar `NORMAL`, `ERROR` y una secuencia `ERROR,ERROR,NORMAL`.
4. Contar intentos por eventId en memoria y lanzar `NotificationDeliveryException` **antes de crear o enviar**.
5. Limitar o limpiar ese mapa; sirve para el laboratorio y se reinicia con el proceso.
6. Activarlo únicamente en la configuración de práctica.

Es un header del registro Kafka. Un header HTTP enviado a Enrollment no aparece automáticamente en Kafka: haría falta incorporarlo deliberadamente al publicador. Para la primera prueba, publicarlo desde Kafka UI.

Con `ERROR,ERROR,NORMAL` deben verse tres intentos y un efecto local. Con `ERROR` debe llegar a DLT tras el tercer intento.

## Paso 9. Probar datos inválidos y DLT indisponible

| Prueba | Cómo producirla | Resultado esperado |
| --- | --- | --- |
| JSON inválido | Publicar texto `{invalid` en enrollment.events. | DLT sin tres intentos de negocio; ningún correo. |
| Identificador ausente | Publicar JSON sin eventId. | DLT por contrato inválido. |
| Error transitorio | Evento válido con simulación ERROR,ERROR,NORMAL. | Tercer intento exitoso; DLT vacío para ese evento. |
| Error persistente | Evento válido con simulación ERROR. | Tres intentos y luego DLT. |
| DLT no publicable | En una prueba automatizada, hacer fallar su envío. | No tratar el evento como recuperado. |
| Evento duplicado | Publicar dos veces el mismo evento válido. | Un efecto local y log de duplicado. |

Mantener identificadores y correo de prueba válidos. No hacer las pruebas de envío masivo contra destinatarios reales.

## Paso 10. Reprocesar de forma controlada

1. Abrir el DLT en Kafka UI y elegir un registro concreto.
2. Inspeccionar tópico, partición, offset, payload y headers de error.
3. Corregir la causa: desactivar la simulación, reparar SMTP o desplegar un consumidor compatible.
4. Publicar el **mismo evento** en `enrollment.events` conservando eventId y la key de enrollmentId.
5. No copiar un header de simulación que vuelva a forzar el fallo.
6. Confirmar el éxito y repetirlo una vez para comprobar la deduplicación.
7. Registrar el registro DLT reprocesado y el resultado. Publicar de nuevo no borra el original del DLT.

Si se cambia el significado del evento, producir un evento de corrección con otro eventId y una referencia al original; no reutilizar el identificador para hechos distintos.

Si un grupo ya procesó el evento y otro falló, republicarlo hará que el primero lo vea de nuevo y lo omita por su deduplicación. Cada grupo conserva su propio historial.

No crear un consumidor DLT que reenvíe todo indefinidamente: produciría un bucle sin intervención ni diagnóstico.

## Paso 11. Verificar también el Outbox

Detener Kafka, crear una inscripción, comprobar que queda una fila sin published_at y volver a iniciarlo:

~~~bash
docker compose -f docker/compose.yml --profile full stop kafka
docker compose -f docker/compose.yml --profile full start kafka
~~~

Ejecutar la creación entre ambos comandos y esperar las comprobaciones de salud al reiniciar. En hybrid usar el mismo comando con su perfil.

La inscripción actual todavía depende del pago HTTP y de Courses; no confundir su disponibilidad con la de Kafka.

Existe una ventana entre la confirmación de Kafka y el commit de published_at: puede producir un duplicado. La idempotencia del consumidor es parte del diseño, no una anomalía.

El publicador actual procesa de diez en diez y se detiene ante el primer fallo. Antes del cierre agregar intentos, último error y siguiente ejecución para distinguir una caída de Kafka de un payload permanentemente inválido. No descartar filas automáticamente: marcar una fila bloqueada y hacerla visible para corrección.

## Criterios de terminado

- [ ] Un fallo temporal se recupera y un fallo persistente llega a DLT.
- [ ] Un contrato inválido no se reintenta como si fuera un fallo de red.
- [ ] Un fallo no deja eventId confirmado como procesado.
- [ ] Reprocesar un evento válido no duplica efectos locales.
- [ ] Un fallo al publicar en DLT no se considera recuperación exitosa.
- [ ] Se puede identificar y recuperar una fila Outbox pendiente.
- [ ] Se conoce el límite de consistencia entre SMTP y PostgreSQL.

## Referencia

Spring Kafka ofrece recuperación con DLT y distingue el manejo de errores de contenedores con y sin transacción Kafka: [manejo de excepciones, versión 4.0](https://docs.spring.io/spring-kafka/reference/4.0/kafka/annotation-error-handling.html).

