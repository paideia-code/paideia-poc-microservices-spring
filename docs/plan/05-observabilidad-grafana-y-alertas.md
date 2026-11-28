# 5. Observabilidad del flujo y alertas reproducibles

Estado: pendiente de ampliación. Ya hay trazas, logs, métricas, dashboards y una alerta de circuit breaker.

Anterior: [4. Saga y fan-out](04-saga-orquestacion-y-fanout.md). Siguiente: [6. Caché](06-cache-redis-para-catalogo.md).

## Qué se aprende

Atributos: **observabilidad**, operabilidad y apoyo a la confiabilidad.

Necesitamos responder: qué pasó con una inscripción, dónde espera, qué se reintentó y qué requiere intervención. El dashboard no sustituye al estado persistido ni al reprocesamiento.

## Punto de partida comprobado

| Recurso | Ubicación |
| --- | --- |
| Dashboard actual del flujo | docker/grafana/dashboards/Flujo de inscripciones-1790196640475.json |
| Circuit breaker | docker/grafana/dashboards/circuit-breaker-courses.json |
| Provisioning de dashboards | docker/grafana/dashboards-provisioning.yml |
| Alertas existentes | docker/grafana/alerting/ |
| Scraping | docker/prometheus/prometheus.yml |
| Observación compartida | platform/config-repo/application.yml |

El dashboard del flujo está exportado con esquema `dashboard.grafana.app/v2`: sus paneles viven en `spec.elements`, no en un array clásico `panels`. Su nombre de recurso es `g9xnnl` y su título está en `spec.title`. No reemplazarlo con otro formato por copiar propiedades de un dashboard distinto.

Actualmente muestra tráfico, errores y latencia del Gateway y logs del flujo. Ampliaremos ese dashboard primero.

## Paso 1. Acordar tres niveles de evidencia

| Nivel | Sirve para | No usar para |
| --- | --- | --- |
| Métricas | Tasas, duraciones, acumulación y alertas. | Enumerar cada inscripción con su UUID como label. |
| Logs | Explicar decisiones, errores y transiciones. | Ser la única fuente del estado de negocio. |
| Trazas | Relacionar llamadas y procesamiento distribuido. | Suponer que el scheduler hereda el contexto HTTP. |

Conservar enrollmentId/correlationId, messageId, causationId y paymentId en logs o campos de eventos. No convertirlos en labels de Prometheus: producirían series por operación.

## Paso 2. Revisar la instrumentación disponible antes de duplicarla

1. Iniciar el entorno y comprobar Targets en Prometheus.
2. Abrir `/actuator/prometheus` en Enrollment, Payments y Notification.
3. Buscar métricas existentes de HTTP, Kafka y Resilience4j.
4. Comprobar nombres y labels reales en Prometheus.
5. Verificar que las consultas del dashboard utilizan esos nombres.
6. Conservar `spring.kafka.template.observation-enabled` y `spring.kafka.listener.observation-enabled` en los servicios que publican y consumen.

En full, Prometheus actualmente consulta puertos publicados mediante host.docker.internal; en hybrid también llega a los procesos del host. Comprobar su resolución si se cambia de sistema operativo.

La observación de Kafka puede modificar qué instrumentos aparecen respecto a ejemplos antiguos de timers. No crear paneles suponiendo nombres sin inspeccionar la exposición real.

~~~bash
curl -fsS http://localhost:8082/actuator/prometheus
curl -fsS http://localhost:8083/actuator/prometheus
curl -fsS http://localhost:8086/actuator/prometheus
~~~

Si la seguridad requiere credenciales para esos endpoints, mantener el mecanismo del entorno; no abrir todos los endpoints Actuator para solucionar un panel vacío.

## Paso 3. Agregar métricas de negocio y recuperación

Los nombres siguientes son **propuestos**: no existen hasta instrumentarlos.

| Métrica Micrometer | Tipo | Punto de actualización |
| --- | --- | --- |
| paideia.enrollment.transitions | Counter, tags from/to | Al confirmar una transición. |
| paideia.payment.results | Counter, tag result | Al confirmar un pago aprobado o rechazado. |
| paideia.message.retries | Counter, tags consumer/topic | En cada reintento después del inicial. |
| paideia.message.dlt | Counter, tags consumer/topic | Después de confirmar la publicación en DLT. |
| paideia.message.duplicates | Counter, tag consumer | Al omitir un messageId ya procesado. |
| paideia.outbox.pending | Gauge, tag service | Filas pendientes actuales. |
| paideia.outbox.oldest.pending.seconds | Gauge, tag service | Edad del pendiente más antiguo; 0 si no hay. |
| paideia.enrollment.pending | Gauge, tag state | Cantidad actual en estados de espera/revisión. |
| paideia.refund.pending | Gauge | Compensaciones aún sin resolver. |
| paideia.enrollment.completion | Timer, tag result | Duración desde creación hasta resolución. |

Usar valores acotados para los tags. Los códigos de error deben pertenecer a un catálogo pequeño; no usar el texto completo de la excepción.

Los counters son observaciones del proceso: pueden reiniciarse y una caída puede impedir incrementarlos. La verdad durable del negocio está en PostgreSQL. Si se necesita un total contable, derivarlo de datos persistidos y no de increase(counter).

## Paso 4. Instrumentar sin contar operaciones revertidas

1. Emitir una notificación interna de transición dentro de la transacción.
2. Incrementar la métrica de negocio en un listener AFTER_COMMIT.
3. Para los gauges, consultar periódicamente agregaciones PostgreSQL y guardar el último resultado en un objeto estable.
4. Registrar ese objeto con MeterRegistry una sola vez.
5. Exponer también la antigüedad de esa última lectura o un indicador de fallo si la consulta deja de funcionar.

No hacer una consulta pesada por cada scrape. Un muestreo cada cinco segundos es suficiente para el laboratorio.

Para retries usar un RetryListener del DefaultErrorHandler. Para DLT envolver la recuperación e incrementar solo cuando el envío quede confirmado. Contar el intento de envío como DLT exitoso ocultaría fallos de recuperación.

Para Outbox medir por separado:

- Pendientes.
- Pendiente más antiguo.
- Fallos de publicación.
- Filas bloqueadas por contrato o payload incorrecto.

No marcar publicado solo para que baje el gauge.

## Paso 5. Resolver la propagación a través del Outbox

El scheduler publica después de terminar el request HTTP. No tendrá automáticamente el traceId de la inscripción original.

Implementar:

1. En el writer, capturar el contexto de propagación W3C mientras la petición aún está activa.
2. Persistir traceparent y tracestate junto al mensaje; también baggage solo si se ha permitido y filtrado explícitamente.
3. En el publicador, extraer ese contexto como padre o enlace del span de publicación.
4. Abrir un scope corto para esa publicación.
5. Permitir que la instrumentación de KafkaTemplate inyecte headers en el registro.
6. Restaurar/cerrar el scope al terminar cada mensaje.
7. En el listener, dejar que la instrumentación Kafka extraiga el contexto recibido.
8. Conservar correlationId en todos los mensajes aunque falte una traza.

Usar los propagadores de la librería de tracing ya adoptada; no fabricar un traceId y escribirlo solamente en MDC. Un ID en logs no crea una relación entre spans.

Si no se desea mantener una traza abierta conceptualmente durante esperas largas, usar una nueva traza con span link al origen y mantener la correlación de negocio. Elegir y documentar un modelo; no prometer un único traceId en todos los reprocesamientos.

No persistir Authorization, JWT o refresh_token dentro del Outbox o de headers Kafka.

## Paso 6. Hacer legibles los logs

Propuesta de eventos estructurados:

~~~text
event=enrollment.transition enrollmentId=... from=PAYMENT_PENDING to=ENROLLED messageId=...
event=payment.approved enrollmentId=... paymentId=... messageId=...
event=kafka.retry consumer=notification-service topic=enrollment.events attempt=2 messageId=...
event=kafka.dlt consumer=notification-service topic=enrollment.events messageId=...
event=kafka.duplicate consumer=notification-service messageId=...
event=refund.pending enrollmentId=... paymentId=... refundId=...
~~~

No imprimir correo completo, payloads sensibles o credenciales para poder filtrar por operación.

El dashboard actual filtra por trace_id. Agregar una variable de texto enrollment_id para encontrar todas las trazas y reprocesamientos de una inscripción, incluso si tienen otro traceId. Mantener ambos filtros como opciones independientes.

## Paso 7. Organizar el dashboard existente

Crear secciones, en este orden:

1. **Negocio:** pendientes, confirmadas, rechazadas y compensaciones pendientes.
2. **Mensajería:** reintentos, DLT, duplicados y duración de listeners.
3. **Publicación:** pendientes Outbox, edad máxima y fallos.
4. **Protecciones HTTP:** enlace al dashboard Courses o un resumen del circuito.
5. **Diagnóstico:** logs y acceso a trazas filtrados por inscripción.

Evitar un panel por cada UUID. Usar gauges para situación actual, series para evolución y tablas/logs para detalles.

No confundir conceptos:

- Entradas nuevas al DLT no son “pendientes de resolver”.
- Consumer lag no equivale a DLT acumulado.
- Un grupo que leyó el DLT no necesariamente corrigió sus mensajes.
- Un pago rechazado no es necesariamente una incidencia técnica.

Si se necesita contar DLT sin resolver, crear un registro persistente de incidencias con estado OPEN/REPROCESSED/RESOLVED y una acción de cierre; no inferirlo restando contadores aproximados.

## Paso 8. Construir consultas después de instrumentar

Ejemplos para los nombres propuestos:

~~~promql
sum by (to) (increase(paideia_enrollment_transitions_total[5m]))
~~~

~~~promql
sum by (consumer) (increase(paideia_message_retries_total[5m]))
~~~

~~~promql
sum by (consumer) (increase(paideia_message_dlt_total[5m]))
~~~

~~~promql
max by (service) (paideia_outbox_oldest_pending_seconds)
~~~

~~~promql
sum by (state) (paideia_enrollment_pending)
~~~

Una métrica puede no existir hasta el primer evento. Registrar series conocidas al iniciar cuando tenga sentido y distinguir “cero” de “sin datos”. No rellenar indisponibilidad con cero en una alerta crítica.

Para duraciones, empezar con promedio si se necesita. Si se quiere p95, habilitar histogramas del Timer y comprobar los buckets antes de usar histogram_quantile.

## Paso 9. Agregar alertas pequeñas

Umbrales iniciales para el laboratorio, ajustables después:

| Alerta | Condición | Espera |
| --- | --- | --- |
| Outbox atrasado | Edad máxima > 30 segundos. | 30 segundos. |
| Mensajes enviados a DLT | Incremento en los últimos cinco minutos > 0. | Sin espera adicional. |
| Pago pendiente de revisión | Cantidad en PAYMENT_REVIEW > 0. | 30 segundos. |
| Compensación pendiente | Antigüedad de devolución > plazo acordado. | 30 segundos. |
| Servicio no observable | Target esperado con up=0. | 30 segundos. |

Ejemplo de condición para Outbox:

~~~promql
max by (service) (paideia_outbox_oldest_pending_seconds) > 30
~~~

La alerta de incremento DLT se resolverá al salir el evento de la ventana temporal aunque nadie lo haya reparado. Su texto debe decir “nuevas entradas en DLT”, no “incidencias resueltas”.

Conservar la alerta actual de circuito abierto. No reemplazarla por las de mensajería.

## Paso 10. Versionar y reproducir

1. Construir y validar paneles y reglas en la UI.
2. Exportar el dashboard en un formato compatible con la instancia local.
3. Guardarlo en su archivo existente conservando su identidad.
4. Exportar las alertas en formato **de provisioning**, no como JSON de dashboard.
5. Guardar reglas en docker/grafana/alerting/ con UID estable y datasourceUid real.
6. Revisar el diff para excluir IDs de otra instancia o secretos de contact points.
7. Reiniciar otel-lgtm o recargar provisioning mediante el mecanismo admitido.
8. Comprobar que los recursos aparecen sin crearlos a mano.

~~~bash
docker compose -f docker/compose.yml --profile hybrid restart otel-lgtm
~~~

El contenedor ya monta las carpetas de dashboards y alertas. No hace falta agregar otra instancia de Grafana.

Las alertas tienen estado visible en Grafana. Para que llegue un correo o mensaje externo se necesita un contact point y su política de notificación; no existe una bandeja universal que entregue automáticamente todos los avisos.

## Paso 11. Ejecutar el recorrido de observación

1. Inscripción aprobada: seguir una operación completa.
2. Detener Kafka: observar Outbox y alerta por antigüedad.
3. Recuperar Kafka: observar descenso del pendiente.
4. Simular fallos de Notification: ver reintentos y luego DLT.
5. Reprocesar: ver éxito y, si se repite, duplicado.
6. Detener Payments más allá del plazo: ver PAYMENT_REVIEW.
7. Cancelar una inscripción y completar su devolución: ver compensación.
8. Reiniciar Grafana: confirmar paneles y reglas provisionados.

El estado DLT histórico no debe borrarse de un panel por el simple hecho de reiniciar una aplicación.

## Criterios de terminado

- [ ] Una inscripción se puede seguir por ID entre HTTP, Outbox, Kafka y pagos.
- [ ] Los paneles distinguen negocio, reintentos y recuperación.
- [ ] Las métricas no llevan UUIDs como labels.
- [ ] Se conoce la limitación de counters y se usa PostgreSQL para estados actuales.
- [ ] Las alertas se pueden disparar y recuperar mediante pruebas.
- [ ] Dashboards y reglas aparecen desde archivos versionados.

## Referencias

La instrumentación de Kafka integra observación y métricas: [monitorización de Spring Kafka 4.0](https://docs.spring.io/spring-kafka/reference/4.0/kafka/micrometer.html).

Grafana permite cargar reglas desde archivos y controlar su ciclo mediante provisioning: [provisioning de alertas](https://grafana.com/docs/grafana/latest/alerting/set-up/provision-alerting-resources/file-provisioning/).

