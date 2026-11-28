# 1. Formato y convenciones compartidas

Estado: pendiente de revisión e integración en el PoC. El repositorio local de reglas ya está creado con la etiqueta `v1.0.0`.

Esta guía forma parte del plan acordado el 25 de noviembre de 2026. Describe trabajo futuro; no significa que los cambios estén implementados. Ejecutar los comandos desde Git Bash, salvo que se indique otro directorio.

## Ruta completa

| Orden | Guía | Resultado |
| --- | --- | --- |
| 1 | [Formato y convenciones](01-formato-y-convenciones.md) | Aplicar el formato desde Maven y VS Code. |
| 2 | [Reintentos y DLT](02-kafka-reintentos-dlt-y-reprocesamiento.md) | Recuperar fallos del flujo actual de notificaciones. |
| 3 | [Payments asíncrono](03-payments-asincrono-y-contratos.md) | Solicitar pagos mediante Kafka y consultar la inscripción pendiente. |
| 4 | [Saga, orquestación y fan-out](04-saga-orquestacion-y-fanout.md) | Coordinar el negocio y recuperarlo ante resultados tardíos o duplicados. |
| 5 | [Observabilidad y alertas](05-observabilidad-grafana-y-alertas.md) | Entender el flujo completo desde Grafana. |
| 6 | [Caché del catálogo](06-cache-redis-para-catalogo.md) | Reducir consultas repetidas a PostgreSQL con Redis. |
| 7 | [Pruebas y cierre](07-pruebas-integracion-cucumber-y-cierre.md) | Demostrar los flujos y dejar reproducible el laboratorio local. |

Las pruebas concretas de cada guía se hacen durante esa etapa. La última guía consolida y automatiza la cobertura; no exige esperar al final para comprobar los cambios.

## Qué se aprende

Atributo principal: **mantenibilidad**. El código tiene un estilo consistente, las revisiones muestran cambios funcionales con menos ruido y la misma regla se puede aplicar en distintos equipos.

Spotless es un plugin de construcción que ejecuta formateadores. En Java usaremos el motor Eclipse JDT. No es una dependencia de ejecución del servicio ni cambia la lógica de negocio.

## Punto de partida

- Reglas: `C:/paideia/paideia-tool-code-style`.
- PoC: `C:/paideia/pocs/paideia-poc-microservices-spring`.
- Java 21, Spring Boot 4.0.6 y Maven multimódulo.
- Preferencia elegida: mantener llamadas largas en una línea cuando quepan, con ancho preferido de 200 columnas.
- Hay modificaciones funcionales locales en el PoC. Revisarlas antes de aplicar formato masivo para que no queden mezcladas sin poder distinguirlas.

## Paso 1. Revisar los ejemplos antes de adoptar las reglas

Abrir el repositorio de reglas en una ventana de VS Code y revisar:

| Archivo | Qué revisar |
| --- | --- |
| `java/eclipse-formatter.xml` | Perfil Paideia: 4 espacios y ancho 200. |
| `examples/java/StyleExample.java` | Resultado sobre Java. |
| `typescript/prettier.config.mjs` | Prettier: 2 espacios, comillas simples y ancho 200. |
| `go/format.sh` | Aplicar y comprobar el formato estándar de Go. |
| `docs/java.md` | Cómo conectar Maven y el editor. |

Desde ese repositorio:

~~~bash
bash ./mvnw spotless:check
npm ci
npm run format:check
bash go/format.sh check examples/go
~~~

Java necesita Java 21; Prettier necesita Node y npm; la última comprobación necesita Go instalado y `gofmt` disponible. El PoC solo necesita la integración Java: no agregar Node ni Go como requisitos de sus servicios.

Si una regla no gusta, modificarla en el repositorio de reglas y probar ejemplos representativos: logs, constructores, records, anotaciones e interfaces HTTP. Los 200 caracteres son una preferencia del motor, no una garantía de que todas las construcciones permanecerán en una línea.

## Paso 2. Elegir una versión de las reglas

No modificar la etiqueta existente. Si se ajustó el estilo, actualizar VERSION, package.json y pom.xml en el repositorio de reglas, registrar los cambios y crear otra etiqueta.

Si se acepta la primera versión, usar `v1.0.0`:

~~~bash
cd /c/paideia/paideia-tool-code-style
git show --stat v1.0.0
bash scripts/sync-config.sh /c/paideia/pocs/paideia-poc-microservices-spring v1.0.0
~~~

Resultado esperado en el PoC: carpeta `.config/paideia-code-style/` con reglas, VERSION y SOURCE_COMMIT. El script copia archivos confirmados en Git; no usa modificaciones sin confirmar ni formatea el PoC.

Versionar esa carpeta junto al proyecto permite aplicar el formato sin necesitar el repositorio central al lado.

## Paso 3. Conectar Spotless en el POM padre

Abrir el `pom.xml` raíz del PoC y agregar `build/plugins` si todavía no existe. Dentro de `plugins` pegar el contenido del elemento `plugin` de:

~~~text
.config/paideia-code-style/java/spotless-plugin.xml
~~~

No reemplazar el parent de Spring Boot y no pegar todo el fragmento dentro de `dependencies` o solamente en `pluginManagement`.

El fragmento fija:

- Spotless 3.12.0.
- Eclipse JDT 4.41.
- El perfil ubicado en la raíz multimódulo.
- Revisión sin caché por marcas de tiempo, para que una actualización del perfil también revise archivos cuyo contenido no cambió.

Los servicios heredan el plugin del POM padre. Spotless actúa sobre fuentes Java; no reformatea automáticamente los POM, YAML o Markdown.

## Paso 4. Probar primero sobre un archivo

Desde la raíz del PoC:

~~~bash
bash ./mvnw -pl services/enrollment-service "-DspotlessFiles=.*OutboxPublisher[.]java" spotless:apply
git diff -- services/enrollment-service/src/main/java/io/paideia/enrollment/service/service/events/OutboxPublisher.java
~~~

Comprobar que cambió el formato, conservando instrucciones, imports y comportamiento. Si el resultado no gusta, ajustar las reglas antes de extenderlo al resto.

No usar una restauración general de Git para deshacer formato si el archivo ya tenía cambios funcionales: se perderían también esos cambios. Revisar el diff por partes.

## Paso 5. Aplicar y comprobar el proyecto

Una vez aceptado el ejemplo:

~~~bash
bash ./mvnw spotless:apply
bash ./mvnw spotless:check
git diff --stat
git diff --check
~~~

Guardar el formato en un commit separado de las funcionalidades pendientes cuando sea posible. No hace falta refactorizar métodos o introducir una librería común para conseguir uniformidad visual.

Inicialmente la comprobación se ejecuta mediante un comando explícito. Si después se quiere integrarla al ciclo Maven, agregar una ejecución de `spotless:check` en `validate` y valorar que entonces también bloqueará construcciones Docker con archivos sin formato.

## Paso 6. Conectar VS Code

1. Instalar o habilitar la extensión Java de Red Hat.
2. Incorporar las claves de `.config/paideia-code-style/vscode/java.settings.json` a los ajustes existentes del proyecto.
3. Conservar el resto de ajustes. Si se usa un archivo `.code-workspace`, comprobar en qué nivel está configurado el editor.
4. Confirmar que `java.format.settings.profile` sea `Paideia` y que la URL apunte al XML copiado.
5. Abrir un archivo Java, desordenar una línea y guardar.
6. Ejecutar `spotless:check` para comprobar que el editor y Maven producen un resultado compatible.

El editor usa su propia versión del motor Eclipse. Maven con las versiones fijadas es la referencia si aparece una diferencia.

## Paso 7. Agregar tareas sencillas

Incorporar dos objetos a la lista `tasks` del `.vscode/tasks.json` existente; no reemplazar las tareas de los entornos:

~~~json
{
  "label": "Formato: aplicar Java",
  "type": "process",
  "command": "bash",
  "args": ["./mvnw", "spotless:apply"],
  "detail": "bash ./mvnw spotless:apply",
  "options": {"cwd": "${workspaceFolder}"},
  "windows": {"command": "${env:ProgramFiles}\\Git\\bin\\bash.exe"},
  "problemMatcher": []
}
~~~

Para la segunda tarea cambiar `label` a `Formato: comprobar Java` y `spotless:apply` a `spotless:check` en `args` y `detail`.

Ejecutarlas con Ctrl+P, escribir `task ` con espacio y elegir la tarea. No se necesita instalar Maven globalmente.

## Paso 8. Mantener una adopción explícita

Cuando cambie el repositorio central:

1. Crear una etiqueta nueva allí.
2. Sincronizar esa etiqueta en el PoC.
3. Revisar VERSION y SOURCE_COMMIT.
4. Aplicar formato, revisar el diff y comprobar.
5. Guardar el cambio en el PoC.

El repositorio central puede crecer con orden de imports acordado, ejemplos más representativos y adaptadores para otros editores. Seguridad, despliegues y reglas de negocio siguen teniendo otro propósito.

## Criterios de terminado

- [ ] Se aceptó visualmente el formato Java.
- [ ] El PoC conserva una versión concreta de las reglas.
- [ ] `spotless:apply` y `spotless:check` funcionan desde la raíz.
- [ ] VS Code aplica el perfil al guardar.
- [ ] Las tareas muestran en detail los comandos reales.
- [ ] Los cambios de formato se pueden distinguir de los funcionales.

La integración de TypeScript y Go queda documentada en el repositorio de reglas para sus futuros consumidores; no hay que agregar proyectos de esos lenguajes al PoC.

## Referencia

El plugin permite aplicar y comprobar formato desde Maven: [documentación oficial de Spotless](https://github.com/diffplug/spotless/tree/main/plugin-maven).

Siguiente: [2. Reintentos, DLT y reprocesamiento](02-kafka-reintentos-dlt-y-reprocesamiento.md).

