# 6. Caché Redis para el catálogo

Estado: pendiente. Redis ya existe para idempotencia y rate limit; el catálogo todavía consulta PostgreSQL.

Anterior: [5. Observabilidad](05-observabilidad-grafana-y-alertas.md). Siguiente: [7. Pruebas y cierre](07-pruebas-integracion-cucumber-y-cierre.md).

## Qué se aprende

Atributos: **eficiencia de desempeño**, escalabilidad y consistencia.

Usaremos cache-aside mediante Spring Cache: buscar en Redis, consultar PostgreSQL si no está y guardar el resultado con TTL. PostgreSQL continúa siendo la fuente de verdad.

La caché es descartable. Las claves de idempotencia y del limitador tienen otra función y no deben borrarse como parte de una limpieza del catálogo.

## Punto de partida

- CourseService.findById(UUID) retorna CourseResponseDTO.
- CourseService.findAll(Pageable) retorna Page<CourseResponseDTO>.
- CourseController expone GET /courses, GET /courses/{id} y POST /courses.
- No hay endpoints de actualización o eliminación de cursos en ese controlador.
- course-service todavía no declara conexión Redis ni dependencia de caché.
- El Redis compartido usa AOF y noeviction.

## Paso 1. Definir una política inicial pequeña

| Caché | Contenido | Clave | TTL propuesto |
| --- | --- | --- | --- |
| course-by-id | CourseResponseDTO | UUID del curso | 2 minutos |
| course-pages | Página de DTOs, sin entidades JPA | Página y tamaño | 30 segundos |

Prefijo propuesto:

~~~text
paideia:course:cache:v1:course-by-id::<uuid>
paideia:course:cache:v1:course-pages::page:0:size:20
~~~

No cachear excepciones, entidades JPA ni respuestas privadas por usuario con una key pública.

Los TTL son de práctica y se ajustan después de medir. No son los mismos de idempotencia ni de rate limit.

## Paso 2. Agregar dependencias

En services/course-service/pom.xml agregar, sin versiones particulares:

~~~xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-cache</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
~~~

Agregar @EnableCaching en una clase config/CacheConfig.java.

No agregar otra implementación local de caché en paralelo para la misma práctica: se quiere observar explícitamente Redis.

## Paso 3. Configurar la conexión

Integrar en platform/config-repo/course-service.yml:

~~~yaml
spring:
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      connect-timeout: 1s
      timeout: 1s
~~~

En el servicio course-service de docker/compose.yml agregar:

~~~yaml
environment:
  REDIS_HOST: redis
  REDIS_PORT: 6379
~~~

Conservar las variables existentes. Opcionalmente agregar redis con condition service_healthy a depends_on; eso solo ayuda al arranque y no reemplaza el manejo de una caída posterior.

En hybrid, los valores predeterminados apuntan a localhost. Si se publica otro puerto, definir REDIS_PORT también en la terminal Maven.

## Paso 4. Usar DTOs estables para serializar

Para findById, el record CourseResponseDTO ya es apropiado.

Para listados, no almacenar directamente PageImpl: su representación interna y deserialización no son un contrato de caché estable.

Crear un record propuesto:

~~~java
public record CatalogPageDTO(
        List<CourseResponseDTO> content,
        int page,
        int size,
        long totalElements,
        int totalPages) {
}
~~~

Para conservar la firma y respuesta HTTP actuales:

1. Crear CatalogPageCacheService con un método público findPage(int page, int size).
2. Ese método consulta CourseRepository y construye CatalogPageDTO.
3. CourseService.findAll llama a ese bean y reconstruye PageImpl con PageRequest y totalElements.
4. Mantener el controlador y su Page de respuesta.

Esta clase adicional tiene una responsabilidad concreta: consulta cacheada de una página con un contrato serializable. No crea otra capa para todo el dominio.

Las anotaciones de caché funcionan mediante un proxy: llamar desde un método de la misma instancia a otro anotado no activa ese proxy. Por eso la consulta cacheada de páginas está en otro bean.

## Paso 5. Elegir serialización JSON explícita

Evitar que las claves nuevas terminen con un formato binario difícil de revisar o que dependan de que todos los DTOs implementen Serializable.

Crear un RedisSerializer tipado por cada clase de valor. Se puede reutilizar esta implementación genérica:

~~~java
public final class TypedJsonRedisSerializer<T> implements RedisSerializer<T> {

    private final ObjectMapper objectMapper;
    private final Class<T> type;

    public TypedJsonRedisSerializer(ObjectMapper objectMapper, Class<T> type) {
        this.objectMapper = objectMapper;
        this.type = type;
    }

    @Override
    public byte[] serialize(T value) throws SerializationException {
        if (value == null) {
            return new byte[0];
        }
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (tools.jackson.core.JacksonException ex) {
            throw new SerializationException("No se pudo serializar la caché", ex);
        }
    }

    @Override
    public T deserialize(byte[] bytes) throws SerializationException {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return objectMapper.readValue(bytes, type);
        } catch (tools.jackson.core.JacksonException ex) {
            throw new SerializationException("No se pudo leer la caché", ex);
        }
    }
}
~~~

Imports de ObjectMapper desde tools.jackson.databind, y RedisSerializer/SerializationException desde org.springframework.data.redis.serializer. Usar el ObjectMapper configurado por Boot para conservar fechas y records.

No activar deserialización polimórfica global para interpretar nombres de clases procedentes de Redis. Cada caché conoce su tipo concreto.

## Paso 6. Configurar las dos cachés

En CacheConfig, definir un RedisCacheManager:

1. Crear RedisCacheConfiguration base con prefijo paideia:course:cache:v1: y disableCachingNullValues.
2. Para course-by-id usar TypedJsonRedisSerializer<CourseResponseDTO> y TTL de dos minutos.
3. Para course-pages usar TypedJsonRedisSerializer<CatalogPageDTO> y TTL de treinta segundos.
4. Pasar ambas configuraciones a withInitialCacheConfigurations.
5. Habilitar estadísticas locales si se van a medir hits/misses.
6. Mantener los nombres de caché como constantes para evitar errores de escritura.

Para conectar el serializador con la configuración se usa:

~~~java
RedisSerializationContext.SerializationPair.fromSerializer(
        new TypedJsonRedisSerializer<>(objectMapper, CourseResponseDTO.class))
~~~

Aplicarlo mediante serializeValuesWith en la configuración de esa caché. Repetir con CatalogPageDTO para la otra.

En esta guía la invalidación se hará explícitamente AFTER_COMMIT. Usar un manager sin diferimiento transactionAware para esa invalidación, de modo que el callback borre inmediatamente cuando ya se confirmó PostgreSQL.

Si se elige la alternativa de anotaciones de invalidación dentro de una transacción, revisar el orden de interceptores y el manager transactionAware; no combinar mecanismos sin entender cuándo se ejecuta cada borrado.

## Paso 7. Cachear el detalle

Agregar al método público CourseService.findById:

~~~java
@Cacheable(cacheNames = "course-by-id", key = "#id")
@Transactional(readOnly = true)
public CourseResponseDTO findById(UUID id) {
    // Mantener aquí la consulta y el mapper actuales.
}
~~~

El cuerpo continúa lanzando CourseNotFoundException cuando no existe. No se guarda esa excepción como dato.

En un cache hit el cuerpo no se ejecuta y no se consulta PostgreSQL. El controlador de simulación sigue ejecutándose antes de llamar al servicio: X-Course-Simulation ERROR continuará devolviendo un error aunque el dato esté cacheado.

## Paso 8. Cachear el listado sin mezclar páginas

En CatalogPageCacheService:

~~~java
@Cacheable(cacheNames = "course-pages", key = "'page:' + #page + ':size:' + #size")
@Transactional(readOnly = true)
public CatalogPageDTO findPage(int page, int size) {
    // Consultar el repositorio y mapear content y metadatos.
}
~~~

El endpoint actual solo acepta page y size. Validar page >= 0 y un tamaño acotado, por ejemplo de 1 a 100.

Si después se agregan filtros, orden, idioma o visibilidad, incorporarlos a la key en forma normalizada. Dos consultas distintas no pueden compartir clave por olvidar un filtro.

Evitar variaciones de orden arbitrarias sin una key canónica. La primera implementación puede conservar exactamente la paginación actual.

## Paso 9. Invalidar después del commit

Hoy existe creación de cursos. Crear un evento interno CourseChanged(courseId), publicado dentro de CourseService.create.

En un bean separado agregar @TransactionalEventListener(phase = AFTER_COMMIT):

1. Borrar course-by-id para ese UUID.
2. Limpiar course-pages, porque la creación puede alterar contenido y totales.
3. Registrar si falla la invalidación.
4. No emitir el evento si la transacción se revierte.

Si más adelante se implementa actualización, invalidar detalle y páginas después del commit. Para eliminación, hacer lo mismo. No crear endpoints nuevos solo para completar esta práctica de caché.

Borrar después del commit evita repoblar inmediatamente desde datos todavía sin confirmar. Aun así puede haber carreras con lecturas concurrentes: el TTL limita el tiempo de desactualización; este diseño no ofrece consistencia fuerte entre Redis y PostgreSQL.

## Paso 10. Definir qué pasa si Redis cae

Política elegida: el catálogo debe poder consultar PostgreSQL cuando falle la caché.

Crear un bean que implemente CachingConfigurer y devuelva un CacheErrorHandler con:

- handleCacheGetError: registrar y permitir ejecutar la consulta.
- handleCachePutError: registrar y entregar el dato obtenido.
- handleCacheEvictError y handleCacheClearError: registrar el fallo de invalidación y alertarlo.

No lanzar un error al cliente después de confirmar la creación en PostgreSQL solo porque no se pudo limpiar la caché, sin explicar que el recurso sí se creó. Mantener un aviso operativo y el TTL como límite de recuperación.

El logger no debe incluir credenciales o todos los datos de un curso. La caída de Redis debe sumar una métrica de error de caché.

Esta decisión es específica del catálogo. La idempotencia HTTP puede rechazar operaciones si no puede reservar y el Gateway puede fallar por su rate limit. Compartir Redis no implica compartir la misma política ante fallos.

## Paso 11. Probar con peticiones y redis-cli

Usar la consulta pública:

~~~http
GET http://localhost:8080/courses/11111111-0000-0000-0000-000000000002
~~~

1. Revisar que no existe la key.
2. Ejecutar una primera petición: miss y consulta PostgreSQL.
3. Revisar la key y su TTL.
4. Repetir: hit, mismo dato y sin otra consulta del método cacheado.
5. Esperar el TTL y repetir: nuevo miss.

Comandos desde la raíz:

~~~bash
docker compose -f docker/compose.yml --profile hybrid exec redis redis-cli --scan --pattern 'paideia:course:cache:v1:*'
docker compose -f docker/compose.yml --profile hybrid exec redis redis-cli TTL 'paideia:course:cache:v1:course-by-id::11111111-0000-0000-0000-000000000002'
docker compose -f docker/compose.yml --profile hybrid exec redis redis-cli GET 'paideia:course:cache:v1:course-by-id::11111111-0000-0000-0000-000000000002'
~~~

Adaptar la clave si al implementarla se elige otro prefijo. TTL -2 indica que no existe; -1 indica que no tiene expiración y debe revisarse.

Para observar consultas, activar temporalmente logs SQL en el perfil de práctica o agregar un contador en el método que consulta PostgreSQL. Comparar solo milisegundos de Postman no demuestra por sí mismo un hit.

## Paso 12. Probar listado e invalidación

1. Consultar /courses?page=0&size=2 dos veces.
2. Consultar /courses?page=1&size=2.
3. Confirmar dos keys diferentes y contenidos coherentes.
4. Crear un curso con un token administrador y un título único.
5. Confirmar que se invalidan las páginas.
6. Volver a consultar y verificar el nuevo total.
7. Forzar una creación inválida y comprobar que no se invalida por una transacción revertida.

No usar FLUSHALL ni FLUSHDB: se borrarían también las claves de idempotencia y rate limit. Para una comprobación manual borrar únicamente una key exacta del prefijo de catálogo.

## Paso 13. Probar degradación y medir

Detener Redis y consultar directamente course-service en http://localhost:8081/courses. Usar ese acceso para aislar la caché: si se pasa por Gateway, su limitador Redis puede impedir llegar al catálogo.

Después recuperar Redis y comprobar que la caché vuelve a poblarse.

Medir:

- Hits y misses.
- Lecturas PostgreSQL evitadas.
- Tiempo de consulta.
- Errores Redis y fallos de invalidación.

El Redis compartido usa noeviction. Los TTL reducen acumulación, pero si se limita memoria y se llena, las escrituras pueden fallar. No activar una política de expulsión global para mejorar el catálogo: podría expulsar claves de idempotencia.

Una evolución posterior es separar redis-cache de las claves de control, con su propio presupuesto de memoria y política de expulsión. Distintas bases lógicas del mismo Redis no separan memoria ni fallos del proceso.

## Criterios de terminado

- [ ] Detalle y páginas usan claves diferentes y tienen TTL.
- [ ] Los valores son JSON de DTOs, no entidades ni PageImpl.
- [ ] La creación invalida páginas después del commit.
- [ ] Una caída de caché permite leer directamente desde PostgreSQL.
- [ ] Las pruebas no borran claves de idempotencia o rate limit.
- [ ] Se observan hits/misses o consultas evitadas, además de latencia.

## Referencias

Spring Cache aplica caché e invalidación mediante interceptores: [anotaciones declarativas](https://docs.spring.io/spring-framework/reference/integration/cache/annotations.html).

Spring Data Redis permite TTL, prefijos y serialización por caché: [Redis Cache](https://docs.spring.io/spring-data/redis/reference/redis/redis-cache.html). Boot también permite configurar valores por propiedades: [caché en Spring Boot 4.0](https://docs.spring.io/spring-boot/4.0/reference/io/caching.html).

