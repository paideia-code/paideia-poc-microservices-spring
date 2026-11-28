# 4. Saga, orquestación y fan-out

Estado: pendiente. Construir sobre [3. Payments asíncrono](03-payments-asincrono-y-contratos.md), sin otra implementación paralela.

Siguiente: [5. Grafana y alertas](05-observabilidad-grafana-y-alertas.md).

## Qué se aprende

Atributos: **confiabilidad**, consistencia del negocio, recuperabilidad y mantenibilidad.

Una saga coordina varias transacciones locales y sus posibles compensaciones. No revierte varias bases como un único rollback.

- **Orquestación:** un coordinador decide el siguiente paso. Enrollment coordinará inscripción, pago y eventual devolución.
- **Coreografía:** cada participante reacciona a eventos sin ese coordinador explícito.
- **Fan-out:** diferentes grupos procesan independientemente el mismo evento.
- **Compensación:** una nueva operación de negocio que contrarresta una anterior. Una devolución no borra el pago original.

Para este PoC se implementa una saga orquestada pequeña y se compara con coreografía mediante un diagrama. No hace falta programar dos sistemas completos.

## Paso 1. Delimitar la saga

Proceso principal: **inscribir a un estudiante y resolver su pago**.

Enrollment es dueño del estado de la inscripción y de la coordinación. Payments es dueño del pago y la devolución. Notification comunica resultados; un correo fallido no cancela una inscripción pagada.

Primero consolidar la saga mínima: solicitud de pago, resultado, estado final. Después agregar una cancelación mientras se espera el pago para practicar una compensación con una razón real.

## Paso 2. Definir estados y transiciones

No basta con un enum: escribir qué mensajes se aceptan desde cada estado.

| Estado actual | Entrada | Acción | Estado siguiente |
| --- | --- | --- | --- |
| PAYMENT_PENDING | PaymentApproved | Asociar pago y publicar confirmación. | ENROLLED |
| PAYMENT_PENDING | PaymentRejected | Asociar resultado y publicar rechazo. | REJECTED |
| PAYMENT_PENDING | Vence plazo operativo | Marcar revisión; no afirmar que el pago falló. | PAYMENT_REVIEW |
| PAYMENT_REVIEW | PaymentApproved válido | Confirmar, si no hay cancelación. | ENROLLED |
| PAYMENT_REVIEW | PaymentRejected válido | Rechazar. | REJECTED |
| ENROLLED | Mismo resultado repetido | Omitir sin otro efecto. | ENROLLED |
| Estado terminal | Resultado contradictorio | Registrar inconsistencia y escalar. | Sin sobrescritura automática |

Para la práctica de compensación agregar después:

| Estado actual | Entrada | Acción | Estado siguiente |
| --- | --- | --- | --- |
| PAYMENT_PENDING / PAYMENT_REVIEW | Cancelación del usuario | Registrar intención persistente. | CANCEL_REQUESTED |
| CANCEL_REQUESTED | PaymentApproved | Pedir RefundPayment mediante Outbox. | REFUND_PENDING |
| CANCEL_REQUESTED | PaymentRejected | Cerrar sin devolución. | CANCELLED |
| REFUND_PENDING | PaymentRefunded | Publicar cancelación completada. | CANCELLED |
| REFUND_PENDING | Error técnico al devolver | Reintentar/revisar. | REFUND_PENDING o COMPENSATION_REVIEW |

Definir si la cancelación después de ENROLLED estará permitida. Para esta primera práctica se puede rechazar con 409 y limitarla a la inscripción pendiente. No aceptar casos que el modelo no sabe resolver.

Actualizar enum, restricción CHECK de PostgreSQL y filtros de unicidad en migraciones nuevas antes de usar estos estados.

## Paso 3. Persistir la coordinación

Para una saga por inscripción, agregar campos en enrollments en lugar de otra infraestructura:

| Campo propuesto | Uso |
| --- | --- |
| payment_requested_at | Inicio de la espera. |
| payment_deadline_at | Momento para revisión. |
| cancel_requested_at | Intención de cancelación. |
| refund_requested_at | Inicio de compensación. |
| last_failure_code | Motivo operativo sin stacktrace ni secretos. |
| @Version / version | Detectar actualizaciones concurrentes si se elige bloqueo optimista. |

Usar enrollmentId como sagaId/correlationId. Conservar messageId y causationId en los mensajes, no un nuevo UUID de saga en cada intento.

Elegir una estrategia de concurrencia:

- Bloqueo pesimista de la fila mientras se decide una transición breve, o
- UPDATE con estado esperado y comprobación del número de filas, o
- @Version y recuperación acotada del conflicto.

No mantener un bloqueo PostgreSQL mientras se espera una llamada de red. Los comandos se escriben en Outbox y se publican después.

## Paso 4. Implementar transiciones en un único lugar

Crear un servicio de aplicación pequeño, por ejemplo EnrollmentProcessService, responsable de aplicar resultados y decisiones de la saga.

1. Recibir el mensaje ya validado.
2. Abrir transacción JPA.
3. Registrar messageId en la tabla de procesados.
4. Obtener la inscripción con la estrategia de concurrencia elegida.
5. Evaluar la tabla de transiciones.
6. Cambiar estado y guardar un nuevo mensaje en Outbox cuando corresponda.
7. Confirmar la transacción.

El listener convierte y entrega mensajes. El servicio decide el negocio. Evitar un switch de transiciones duplicado entre listener, controlador y scheduler.

Los ejemplos de nombres en esta guía son propuestas para archivos nuevos, no clases ya existentes.

## Paso 5. Tratar duplicados semánticos y mensajes tardíos

Hay dos duplicados:

1. **Técnico:** mismo messageId. Se omite mediante la tabla de procesados.
2. **Semántico:** otro messageId que vuelve a afirmar el mismo resultado del mismo pago. La máquina de estados debe evitar otra confirmación o devolución.

Validar paymentId, enrollmentId, studentId, amount y currency. Dos resultados incompatibles no se solucionan conservando arbitrariamente el último recibido.

Conservar la misma key ordena mensajes de un mismo tópico y partición. No garantiza orden global entre payment.commands, payment.events y enrollment.events.

## Paso 6. Incorporar el plazo de revisión

Ejemplo de propiedad local propuesta:

~~~yaml
enrollments:
  saga:
    payment-result-timeout: 30s
    review-interval: 5s
~~~

Implementar un scheduler que busque PAYMENT_PENDING con deadline vencido y las pase a PAYMENT_REVIEW mediante actualización condicional.

Un timeout significa “no tengo el resultado a tiempo”, no “el pago fue rechazado”. Payments podría estar detenido, el evento pendiente en Outbox o el resultado en DLT.

Para la primera versión:

1. Mostrar la inscripción en revisión.
2. Mantener el seguimiento del resultado.
3. Al recuperarse Payments, aceptar el resultado compatible.
4. Agregar consulta/reconciliación administrativa solo si se necesita resolver un caso sin mensaje recuperable.

No crear otra inscripción o pago porque venció el plazo.

## Paso 7. Agregar una cancelación reproducible

Endpoint propuesto, todavía inexistente:

~~~http
POST http://localhost:8080/enrollments/<enrollmentId>/cancellation
Authorization: Bearer <access_token>
~~~

Implementación:

1. Validar propietario.
2. Aceptar solo estados pendientes definidos en la tabla.
3. Persistir cancel_requested_at y CANCEL_REQUESTED.
4. Si se repite, devolver la cancelación actual sin duplicarla.
5. No marcar CANCELLED mientras siga siendo desconocido si hubo pago aprobado.
6. Si llega aprobación, escribir RefundPayment en el Outbox.
7. Si llega rechazo, cerrar como CANCELLED.

El filtro HTTP actual solo cubre POST /enrollments. No asumir que protege este endpoint. Hacer que la operación sea idempotente por su estado y, si se extiende el filtro, documentar el alcance adicional.

## Paso 8. Implementar la devolución simulada

Agregar RefundPayment en payment.commands y PaymentRefunded en payment.events.

El comando necesita enrollmentId, paymentId, refundId, importe, moneda y motivo. Generar refundId una vez al solicitar la compensación y conservarlo en cada reintento.

En Payments:

1. Validar que el pago existe y coincide.
2. Registrar messageId.
3. Crear una devolución con refundId único y paymentId único para una única devolución total.
4. Simular la devolución.
5. Guardar resultado y Outbox en una transacción.
6. Publicar PaymentRefunded.

Conservar el pago original y registrar una nueva operación de devolución. Para este PoC no se necesitan devoluciones parciales.

Si se cambia el estado del pago a REFUNDED, migrar también las restricciones actuales: hoy solo aceptan APPROVED/REJECTED y determinadas combinaciones de failure_reason. Otra opción más pequeña es conservar APPROVED en el pago y representar su devolución en una tabla refunds. Elegir esta última inicialmente evita mezclar el resultado original con una acción posterior.

Ante fallo de la compensación, conservarla pendiente o en revisión; no anunciar cancelación económica completada.

## Paso 9. Revisar la unicidad después de la cancelación

La protección de una inscripción activa debe considerar todos los estados donde aún puede existir un pago o devolución pendientes:

~~~text
PAYMENT_PENDING
PAYMENT_REVIEW
CANCEL_REQUESTED
REFUND_PENDING
COMPENSATION_REVIEW
ENROLLED
~~~

Actualizar el índice parcial conforme a los estados realmente implementados. CANCELLED y REJECTED permiten una nueva operación solo cuando el negocio ya está resuelto.

No liberar esa protección al recibir la petición de cancelar: podría permitir un segundo pago mientras llega el primero.

## Paso 10. Evolucionar el evento de inscripción

El contrato actual se llama EnrollmentCreatedEvent y contiene campos de correo. Ahora conviene diferenciar:

- EnrollmentConfirmed.
- EnrollmentRejected.
- EnrollmentCancelled.

Usar el envelope versionado de la guía 3 y publicar solo datos de negocio necesarios. Notification puede construir asunto y cuerpo a partir del tipo y del título. Evitar convertir a Enrollment en dueño de las plantillas de correo.

Migración local propuesta:

1. Crear un tópico nuevo enrollment.lifecycle.events con el contrato nuevo.
2. Preparar Notification para leerlo con otro listener y su DLT.
3. Probar con datos nuevos.
4. Cambiar Enrollment para publicar los eventos finales únicamente en el tópico nuevo.
5. Drenar los mensajes y Outbox del tópico legado.
6. Retirar el listener legado cuando no queden pendientes.

Durante la transición no publicar la misma notificación lógica por los dos contratos: eventIds distintos no evitan un correo duplicado.

Para cambios compatibles posteriores, agregar campos opcionales y probar lectores anteriores. Un cambio de significado o tipo requiere otra versión y una estrategia de adopción explícita.

## Paso 11. Practicar fan-out sin crear otro microservicio

Usar el mismo tópico enrollment.lifecycle.events con dos grupos:

| Consumidor | Grupo | Efecto |
| --- | --- | --- |
| Notification | notification-service-lifecycle | Generar la notificación. |
| Auditoría dentro de Enrollment | enrollment-audit | Registrar una proyección de auditoría. |

Crear en Enrollment un listener separado y una tabla enrollment_audit_events con messageId único. Su objetivo es guardar hechos recibidos para la práctica, no actualizar de nuevo la inscripción.

Cada grupo recibe los registros independientemente. Varias instancias **del mismo grupo** reparten particiones; eso es distribución de trabajo, no fan-out. Con una partición, solo una instancia de ese grupo la consume a la vez.

Usar DLT por grupo y deduplicación local para cada proyección. Si una tabla de deduplicación se comparte entre varios consumidores, incluir consumer_name y message_id en su clave para que uno no suprima el trabajo del otro.

## Paso 12. Comparar con coreografía

Dibujar la alternativa:

~~~mermaid
flowchart LR
    E[Enrollment] -->|EnrollmentRequested| K[Kafka]
    K --> P[Payments]
    P -->|PaymentApproved o Rejected| K
    K --> E
    K --> N[Notification]
~~~

Discutir:

- ¿Quién decide que debe pagarse?
- ¿Quién sabe si el proceso completo terminó?
- ¿Dónde vive el plazo de espera?
- ¿Qué ocurre si se agrega un tercer participante?
- ¿Qué consumidores solo observan y cuáles desencadenan acciones?

En la implementación elegida Enrollment envía un comando explícito a Payments. Notification y auditoría pueden seguir reaccionando por coreografía a hechos finales. Ambos estilos pueden convivir.

## Paso 13. Ejecutar la matriz de práctica

| Escenario | Preparación | Verificación |
| --- | --- | --- |
| Aprobación normal | Todo disponible. | Una inscripción confirmada, un pago y notificación final. |
| Rechazo normal | Simulación REJECTED. | Inscripción rechazada, sin devolución. |
| Resultado tardío | Detener Payments más allá del plazo. | REVIEW y después resolución compatible. |
| Cancelación antes del resultado | Detener Payments, inscribir, cancelar y reiniciar. | Si aprueba, devolución; si rechaza, cancelación sin devolución. |
| Evento repetido | Republicar el mismo resultado. | Sin otra transición ni otra devolución. |
| Resultado contradictorio | Otro resultado para el mismo pago. | Inconsistencia visible, estado terminal conservado. |
| Fallo al devolver | Simulador local de devolución. | Reintentos/DLT y compensación pendiente. |
| Fan-out | Detener solo el grupo de notificación. | Auditoría avanza; notificación recupera al reiniciar. |
| Reinicio del coordinador | Reiniciar Enrollment durante la espera. | Se conserva la intención y se retoma por estado persistido. |

Registrar IDs y estados en cada prueba para reutilizarlos en Grafana.

## Criterios de terminado

- [ ] Existe una tabla de transiciones y el código la respeta.
- [ ] La espera no se confunde con rechazo.
- [ ] La cancelación y la devolución sobreviven a reinicios.
- [ ] Duplicados y resultados tardíos no abren otra operación económica.
- [ ] Dos grupos reciben el mismo hecho y mantienen progreso independiente.
- [ ] El fallo del correo no deshace una inscripción pagada.
- [ ] Se puede explicar por qué se eligió orquestación y dónde se usa reacción a eventos.

