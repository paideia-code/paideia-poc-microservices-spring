# 7. Pruebas de integración, Cucumber y cierre del PoC

Estado: pendiente. Automatizar progresivamente durante las etapas anteriores y consolidar aquí.

Anterior: [6. Caché](06-cache-redis-para-catalogo.md). Volver a la [ruta completa](01-formato-y-convenciones.md).

## Qué se aprende

Atributos: **mantenibilidad**, capacidad de prueba y evidencia de confiabilidad.

El objetivo no es un porcentaje de cobertura aislado. Hay que demostrar que el flujo funciona, que no duplica pagos y que se recupera de los fallos que el laboratorio permite simular.

## Punto de partida comprobado

Todavía existen pruebas unitarias en Course, Payments y Content. También existen runners y steps de Cucumber en Course y Content con repositorios simulados.

Sin embargo, los runners apuntan a ../../features/course y ../../features/content, y la carpeta features no existe actualmente. No basta con ver la clase CucumberTest para concluir que se están ejecutando escenarios.

La guía distinguirá:

| Tipo | Dependencias | Qué demuestra |
| --- | --- | --- |
| Unitaria | Mocks o clases en memoria. | Decisiones y transiciones aisladas. |
| Integración de servicio | Aplicación + PostgreSQL/Redis/Kafka reales de prueba. | Transacciones, contratos e infraestructura del servicio. |
| Cucumber | Puede usar cualquiera de las dos anteriores. | Escenarios de negocio legibles y ejecutables. |
| Recorrido completo | Servicios, Gateway, Keycloak y dependencias. | El flujo integrado por la entrada pública. |

Cucumber es una forma de expresar y ejecutar comportamiento; por sí mismo no convierte una prueba con mocks en una prueba de integración.

## Paso 1. Recuperar una línea base

Desde la raíz:

~~~bash
bash ./mvnw test
~~~

Revisar surefire-reports por módulo. Anotar fallos actuales antes de atribuirlos al trabajo nuevo.

1. Revisar los runners Cucumber que seleccionan directorios inexistentes.
2. Recuperar o reescribir los escenarios necesarios.
3. No cambiar de versión de JUnit o Cucumber solo para silenciar un error de selección.
4. Mantener las pruebas unitarias que aportan valor.
5. Corregir sus fixtures cuando cambien constructores o DTOs por las guías anteriores.

Si una suite informa cero escenarios, no contar ese resultado como cobertura de negocio.

## Paso 2. Separar pruebas rápidas y de integración

Convención propuesta:

- Clases *Test: pruebas unitarias con Surefire.
- Clases *IT: integración con Failsafe.
- Features de cada servicio en src/test/resources/features/.
- Reportes en target/, sin versionarlos.

En el POM padre agregar este plugin si no existe:

~~~xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-failsafe-plugin</artifactId>
    <executions>
        <execution>
            <goals>
                <goal>integration-test</goal>
                <goal>verify</goal>
            </goals>
        </execution>
    </executions>
</plugin>
~~~

Spring Boot administra versiones de plugins en su parent. Comprobar el effective-pom si se cambia el parent o si Maven avisa que falta versión; no copiar una versión aleatoria de un tutorial.

Comandos una vez configurado:

~~~bash
# Unitarias.
bash ./mvnw test

# Unitarias e integración.
bash ./mvnw verify

# Un servicio, incluyendo sus módulos requeridos.
bash ./mvnw -pl services/enrollment-service -am verify
~~~

No ejecutar solo integration-test y omitir verify: Failsafe verifica el resultado en esa fase.

## Paso 3. Agregar infraestructura de prueba aislada

Usar Testcontainers con las versiones administradas por Spring Boot 4. Antes de agregar dependencias, revisar las que ya tiene el módulo.

Dependencias de test propuestas según necesidad:

| Dependencia | Para qué |
| --- | --- |
| spring-boot-testcontainers | Conexiones de prueba de Spring Boot. |
| org.testcontainers:testcontainers-junit-jupiter | Ciclo de vida de contenedores con JUnit. |
| org.testcontainers:testcontainers-postgresql | PostgreSQL real. |
| org.testcontainers:testcontainers-kafka | Kafka real. |
| org.testcontainers:testcontainers | GenericContainer para Redis. |
| org.awaitility:awaitility | Esperar condiciones asíncronas con plazo. |

Usar scope test. No fijar otra versión de cada módulo por separado ni mezclar las coordenadas antiguas de Testcontainers 1.x con las nuevas de 2.x.

Fijar las imágenes de PostgreSQL, Redis y Kafka en una configuración de test común. Usar puertos aleatorios; no los puertos del Compose de desarrollo.

Con Kafka utilizar org.testcontainers.kafka.KafkaContainer, compatible con imágenes Apache Kafka, no la clase antigua de otro paquete copiada de un ejemplo.

## Paso 4. Crear un perfil de prueba sin dependencias externas accidentales

Agregar src/test/resources/application-test.yml por servicio:

1. Deshabilitar Spring Cloud Config y su comprobación de import cuando corresponda.
2. Deshabilitar Eureka.
3. Evitar exportación OTLP fuera de la prueba.
4. Mantener Flyway y ddl-auto validate.
5. Obtener conexiones desde los contenedores.
6. Desactivar simulaciones salvo cuando el escenario las requiera.
7. Reemplazar SMTP por un sender controlado, nunca Gmail real.

Usar @ServiceConnection donde Boot reconozca el contenedor. Para Redis genérico, proporcionar el nombre redis o propiedades dinámicas explícitas. Para conexiones que no se detecten, usar @DynamicPropertySource.

No conectar los tests al PostgreSQL de desarrollo y luego borrar sus tablas como preparación.

## Paso 5. Probar primero PostgreSQL y Outbox

Crear EnrollmentPersistenceIT con un PostgreSQL de test.

Casos:

1. Crear inscripción y Outbox, confirmar y verificar ambas filas.
2. Lanzar una excepción después de guardar el Outbox y comprobar que no queda ninguna de las dos.
3. Ejecutar dos altas concurrentes para el mismo estudiante/curso y verificar una sola inscripción activa.
4. Comprobar que PAYMENT_REVIEW y los estados de compensación usados se aceptan en el CHECK.
5. Verificar que un estado inventado se rechaza.

El HTTP hacia Courses puede ser un servidor local de prueba o un cliente sustituido en esta suite: aquí se comprueba persistencia, no toda la red.

Para probar un commit real, evitar que una transacción del método de test mantenga todo sin confirmar. Usar TransactionTemplate o límites explícitos según el caso.

## Paso 6. Probar publicación y redelivery

Crear OutboxPublisherIT con PostgreSQL y Kafka.

1. Guardar una fila pendiente.
2. Ejecutar el publicador.
3. Consumir del tópico de prueba con un grupo propio.
4. Verificar payload, key, messageId y published_at.
5. Hacer que el envío falle y verificar que published_at siga nulo.
6. Forzar un fallo después de que Kafka acepte el registro y antes de confirmar published_at.
7. Volver a publicar y demostrar que el consumidor tolera ese duplicado.

El último caso prueba la ventana real del Outbox. No afirmar exactamente una vez porque el productor tenga acks=all o idempotencia interna de Kafka.

## Paso 7. Probar consumidores, DLT y correo

Crear NotificationConsumerIT con PostgreSQL, Kafka y un sender de correo controlado.

| Caso | Preparación | Aserción |
| --- | --- | --- |
| Éxito | Evento válido. | Un evento procesado y una notificación. |
| Duplicado | Mismo eventId dos veces. | Una notificación local. |
| Fallo transitorio | Dos errores controlados y luego éxito. | Tres intentos, sin DLT para ese evento. |
| Fallo persistente | Fallar todos los intentos. | Registro en DLT; sin evento procesado confirmado. |
| Contrato inválido | JSON roto o falta identificador. | DLT sin reintentos de negocio inútiles. |
| Recuperador falla | Hacer fallar publicación DLT. | No dar por consumido como recuperado. |
| Reprocesamiento | Corregir causa y republicar. | Éxito y deduplicación posterior. |

Para contar intentos usar un spy o un sender de prueba con contador, no tres correos reales. Usar esperas acotadas para DLT y consultar el registro por messageId, no por “cantidad total del tópico”, que puede contener otros escenarios.

El test no puede garantizar que SMTP nunca duplicará un correo si este fue aceptado antes de fallar el commit. Mantener documentado ese límite o implementar más adelante el worker de entregas indicado en la guía 2.

## Paso 8. Probar Payments y la saga

Crear pruebas pequeñas de transiciones y suites de integración por servicio.

Casos imprescindibles:

- Aprobación y rechazo normales.
- Comando duplicado con igual messageId.
- Otro messageId para el mismo enrollmentId.
- Payload incompatible para una operación de pago existente.
- Resultado repetido y resultado contradictorio.
- Payments detenido y recuperación.
- Plazo vencido que pasa a revisión, sin afirmar rechazo.
- Cancelación antes de resultado y compensación tras aprobación.
- Devolución repetida con el mismo refundId.
- Fallo de compensación y recuperación.
- Reinicio con coordinación pendiente.
- Grupos de fan-out independientes.

En tests unitarios, inyectar Clock para avanzar el plazo sin esperar treinta segundos reales. En integración, usar un timeout más corto del perfil de prueba y esperar condiciones.

No usar Thread.sleep como criterio de éxito. Una espera de este estilo comprueba el estado en lugar de confiar en el tiempo:

~~~java
await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
    assertThat(repository.findById(enrollmentId).orElseThrow().getStatus())
            .isEqualTo(EnrollmentStatus.ENROLLED);
});
~~~

Limpiar el contexto de persistencia o leer desde una transacción nueva si una entidad ya cargada puede ocultar el estado confirmado por otro hilo.

## Paso 9. Probar Redis para cada responsabilidad

No confundir las tres funciones:

| Función | Qué verificar |
| --- | --- |
| Idempotencia HTTP | Reserva, respuesta repetida, processing y liberación solo cuando el reintento es seguro. |
| Rate limit | Límite por identidad definida, recarga y comportamiento cuando Redis falla. |
| Caché | Hit/miss, claves por página, TTL, invalidación después del commit y fallback. |

La versión mínima actual de idempotencia permite omitir la clave, no valida fingerprint del body y puede conservar processing ante un resultado incierto. Escribir pruebas de ese contrato real antes de ampliarlo.

Casos adicionales útiles de idempotencia:

1. Misma clave y mismo usuario: devolver la respuesta original sin invocar otra vez el negocio.
2. Misma clave y otro usuario: no compartir resultado.
3. Enviar una clave vacía o demasiado larga: 400.
4. Redis no disponible al reservar: 503 sin inscripción.
5. Misma clave con otro body: registrar como limitación actual; decidir si se incorpora fingerprint en otra mejora.
6. Expiración mientras la operación sigue en curso: documentar la ventana; la unicidad de negocio de PostgreSQL sigue siendo necesaria.

Para probar TTL usar duraciones pequeñas y espera acotada, no cambiar el reloj del equipo. No usar FLUSHALL sobre el Redis del entorno.

## Paso 10. Recuperar Cucumber con rutas portables

Mover o crear features en:

~~~text
services/course-service/src/test/resources/features/course/
services/content-service/src/test/resources/features/content/
services/enrollment-service/src/test/resources/features/enrollment/
~~~

Cambiar los runners que usan @SelectDirectories con rutas relativas por @SelectClasspathResource("features/course"), y equivalentes. Así la selección no depende de si Maven o VS Code iniciaron desde la raíz o desde el módulo.

Si una suite usa infraestructura real, llamarla por ejemplo EnrollmentCucumberIT para ejecutarla con Failsafe. Evitar que Surefire y Failsafe ejecuten la misma suite dos veces.

Agregar cucumber-spring si los steps necesitan inyección Spring, con la propiedad cucumber.version que ya administra el proyecto. Usar una clase @CucumberContextConfiguration con @SpringBootTest y perfil de test; no iniciar otro contexto por cada clase de steps.

Guardar el estado del escenario en objetos de alcance de escenario, no en campos static compartidos entre todos los casos.

## Paso 11. Escribir escenarios de negocio, no de implementación

Ejemplo propuesto:

~~~gherkin
# language: es
Característica: Inscripción con pago asíncrono

  Escenario: Confirmar una inscripción cuando el pago es aprobado
    Dado un estudiante que aún no está inscrito
    Y un curso publicado con precio válido
    Cuando solicita su inscripción
    Entonces recibe una inscripción pendiente de pago
    Cuando el pago es aprobado
    Entonces la inscripción queda confirmada
    Y se publica una sola confirmación lógica

  Escenario: Recuperar una solicitud mientras Payments no está disponible
    Dado que Payments no está disponible
    Cuando el estudiante solicita una inscripción
    Entonces la inscripción permanece pendiente
    Cuando Payments vuelve a estar disponible
    Entonces la inscripción termina según el resultado del pago

  Escenario: No repetir un pago por recibir dos veces el mismo comando
    Dado un comando de pago procesado
    Cuando se recibe nuevamente ese comando
    Entonces existe un solo pago para la inscripción
~~~

Agregar features para rechazo, cancelación y compensación, DLT/reprocesamiento y acceso a contenido solo con inscripción confirmada.

Los steps deben ejecutar una entrada real del nivel elegido: HTTP de la aplicación de prueba, publicación Kafka o servicio de aplicación. No escribir un Then que solo compruebe el mismo valor que el Given asignó a una variable.

Los detalles SQL pertenecen a integración; reservar Gherkin para comportamiento comprensible desde negocio.

## Paso 12. Probar autorización y tokens en el recorrido completo

No es necesario rediseñar toda la seguridad para comprobar lo existente:

1. Catálogo público accesible.
2. Inscripción sin token rechazada.
3. Token inválido o expirado rechazado.
4. Un estudiante no consulta recursos de otro.
5. Solo ENROLLED concede contenido comprado.
6. PAYMENT_PENDING, PAYMENT_REVIEW y estados de cancelación no conceden acceso.
7. Administrador puede crear cursos según la política actual.

En las suites de servicio se puede usar un JwtDecoder o identidad de prueba controlada. Eso no sustituye un smoke test de Keycloak real.

Al pasar Payments a Kafka, no reenviar el JWT como parte del comando. Las llamadas HTTP que permanezcan siguen necesitando su propia autenticación y la propagación que corresponda.

## Paso 13. Revisar limpieza y retención

Definir plazos separados antes del cierre:

- Redis de idempotencia: ventana de reintento HTTP.
- Deduplicación Kafka: debe cubrir el período posible de redelivery y replay.
- Kafka: retención de origen y DLT.
- Outbox publicado: retención suficiente para diagnóstico.
- Auditoría: conservación según lo que se quiere demostrar.

No borrar deduplicación de Payments si con ello se permite repetir una operación económica antigua. El índice por enrollmentId y los registros de pago/devolución son defensas de negocio persistentes.

El publicador actual está pensado para una instancia. Documentarlo o implementar selección con bloqueo/claim y expiración antes de ejecutar varias réplicas. No afirmar soporte multinodo solo por agregar otra instancia en Compose.

## Paso 14. Hacer una demostración reproducible en ambos modos

Preparación:

1. Confirmar Java 21 para hybrid y Docker en funcionamiento.
2. Validar Compose para full y hybrid.
3. Usar datos de laboratorio identificables y credenciales fuera de Git.
4. Verificar los puertos efectivos; el default de PostgreSQL en Compose actualmente es 25432, mientras varias configuraciones y el README todavía dicen 15432. Unificar el valor elegido sin leer ni publicar secretos del .env.
5. Levantar solo un modo cada vez para evitar conflictos de puertos.

~~~bash
docker compose -f docker/compose.yml --profile hybrid config --quiet
docker compose -f docker/compose.yml --profile full config --quiet
~~~

Recorrer:

1. Consulta pública del catálogo.
2. Registro/login en Keycloak.
3. Inscripción pendiente.
4. Pago aprobado y acceso al contenido.
5. Pago rechazado.
6. Caída y recuperación de Payments o Kafka.
7. Reintentos, DLT y reprocesamiento de Notification.
8. Cancelación y compensación.
9. Caché del catálogo.
10. Dashboard y alertas.
11. Reinicio conservando datos.
12. Detención mediante la tarea correspondiente.

La comprobación de reproducción desde datos nuevos debe hacerse con otro proyecto/volúmenes de prueba aislados. No usar down -v sobre el entorno habitual para obtener una captura limpia.

## Paso 15. Actualizar la documentación mínima

Mantener el README breve. Enlazar estas guías si se desea, sin trasladar todos los pasos al inicio.

Corregir al cerrar:

- Diagrama de arquitectura: HTTP frente a comandos/eventos y caché.
- Diagrama de negocio: actores, casos de uso y servicios.
- Respuesta pendiente del POST y consulta posterior.
- Contrato real de idempotencia: opcionalidad y limitaciones.
- Puertos de PostgreSQL consistentes.
- Tópicos, grupos y DLT.
- Cómo provocar, observar y recuperar fallos.
- Cómo ejecutar formato, tests unitarios e integración.
- Qué prácticas son simulaciones locales y qué queda pendiente.

Guardar la colección Postman sin access_tokens, contraseñas ni variables personales.

## Paso 16. Mantener separados los pendientes aplazados

Estos temas se mencionaron antes, pero no bloquean terminar la ruta principal de siete etapas. Sus pasos siguientes son una propuesta de entrada para cuando se retomen.

| Ampliación | Pasos de entrada | Qué aporta |
| --- | --- | --- |
| MFA | Crear usuario de prueba, exigir segundo factor en un flujo de Keycloak, probar alta y recuperación, documentar el efecto en login. | Seguridad de autenticación. |
| Autenticación federada | Conectar un proveedor de laboratorio, mapear identidad/roles, probar vinculación y evitar cuentas duplicadas. | Integración de identidades. |
| Desacoplar el proveedor | Definir claims internos y roles, aislar adaptación de Keycloak, probar con otro emisor validado. | Portabilidad y mantenibilidad. |
| Phantom Token | Definir límite externo/interno, elegir componente que resuelva el token opaco, validar/cachear introspección, probar expiración y fallos. | Exposición y control de tokens. |
| Secretos / Vault | Externalizar credenciales de desarrollo, levantar Vault de laboratorio, conectar Spring, probar acceso y rotación. | Gestión de secretos. |
| MinIO | Crear almacenamiento local, implementar carga/consulta de contenido, separar metadatos y objetos, comprobar autorización. | Manejo de archivos. |
| Mailpit | Levantar SMTP local y su visor, apuntar Notification según full/hybrid, retirar credenciales Gmail del flujo local y probar mensajes. | Reproducción del correo sin cuentas personales. |
| Interfaces HTTP restantes | Migrar cliente por cliente, conservar errores/seguridad/observación y verificar las llamadas existentes. | Mantenibilidad. |
| Kubernetes + Argo | Primero cerrar Compose; después elegir cluster local, traducir un subconjunto y observar reconciliación desde Git. | Comparación opcional de operación. |

La futura seguridad tiene notas en [seguridad actual y futura](../temp/seguridad-actual-y-futura.md). Revisarlas antes de implementar esa ampliación.

Phantom Token no implica eliminar autenticación entre servicios ni convertir studentId en una credencial. La mensajería necesita confianza en los productores y consumidores y permisos sobre tópicos, aunque no transporte el token del usuario.

### Mensajería avanzada que queda como segunda vuelta

| Tema | Práctica posterior | Por qué no se exige ahora |
| --- | --- | --- |
| Retry topics | Sustituir la estrategia bloqueante en un consumidor y comparar orden/latencia. | Primero debe entenderse una estrategia completa. |
| Kafka Streams | Crear una proyección o agregación con una necesidad concreta. | No hace falta para enviar comandos y consumir resultados. |
| Seguridad Kafka | Incorporar autenticación/cifrado/ACLs en un entorno local separado. | El broker actual es una práctica PLAINTEXT. |
| Varios brokers | Medir replicación y fallos de broker. | El Compose actual tiene un broker; no ofrece alta disponibilidad. |
| Schema Registry | Validar compatibilidad de contratos automáticamente. | Primero se documentarán y probarán JSON y versiones. |
| Escalar publicadores | Claim/bloqueo de Outbox y recuperación de leases. | La primera implementación declara una instancia. |
| Worker de correo | Separar aceptación del evento y entrega pendiente durable. | Es una evolución distinta del reintento Kafka inicial. |
| Idempotencia HTTP más fuerte | Fingerprint, manejo de lease y recuperación de resultados inciertos. | La versión mínima actual tiene límites deliberados. |

No es necesario implementar todos estos puntos para dar por terminado el PoC local acordado.

### Fuera del alcance actual

| Fuera | Decisión |
| --- | --- |
| AWS | No desplegar el PoC en la nube. |
| Terraform | No incorporar infraestructura como código para AWS. |
| GitHub Actions | No agregar un pipeline remoto como requisito del laboratorio. |
| Kubernetes / Argo obligatorios | Solo una comparación local al final si se decide retomarlos. |
| Cobros reales | Payments continúa simulado. |
| Alta disponibilidad de producción | No se promete con un PostgreSQL, Redis y broker locales. |

## Criterios de cierre

- [ ] Formato aceptado, versionado y ejecutable.
- [ ] Reintentos, DLT y reprocesamiento demostrados.
- [ ] Pagos asíncronos con Outbox e idempotencia persistente.
- [ ] Saga con estados claros y compensación simulada.
- [ ] Fan-out entre grupos independientes.
- [ ] Grafana muestra espera, fallos y recuperación; alertas versionadas.
- [ ] Caché con TTL, invalidación y fallback probado.
- [ ] Tests unitarios, integración y Cucumber ejecutan escenarios reales del nivel declarado.
- [ ] Full e hybrid se pueden levantar y detener siguiendo instrucciones.
- [ ] README y Postman reflejan el comportamiento final.
- [ ] Límites y ampliaciones están escritos sin presentarlos como implementados.

## Referencias

Boot puede obtener conexiones desde contenedores de prueba: [Testcontainers con Spring Boot 4.0](https://docs.spring.io/spring-boot/4.0/reference/testing/testcontainers.html).

Los módulos oficiales documentan PostgreSQL y las imágenes compatibles de Kafka: [PostgreSQL](https://java.testcontainers.org/modules/databases/postgres/), [Kafka](https://java.testcontainers.org/modules/kafka/).

Failsafe descubre pruebas según patrones de nombres y verifica su resultado al final: [selección de pruebas](https://maven.apache.org/surefire/maven-failsafe-plugin/examples/inclusion-exclusion.html).

Cucumber ejecuta escenarios Gherkin mediante steps y puede compartir el contexto de Spring: [referencia Cucumber](https://cucumber.io/docs/cucumber/api/), [integración Spring](https://github.com/cucumber/cucumber-jvm/tree/main/cucumber-spring).

