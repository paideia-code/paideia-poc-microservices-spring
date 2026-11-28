package io.paideia.enrollment.service.idempotency;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public class IdempotencyFilter extends OncePerRequestFilter {

    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final String PROCESSING = "processing";
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redis;
    private final Duration ttl;

    public IdempotencyFilter(ObjectMapper objectMapper, StringRedisTemplate redis, Duration ttl) {
        this.objectMapper = objectMapper;
        this.redis = redis;
        this.ttl = ttl;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !"/enrollments".equals(request.getServletPath()) || request.getHeader(IDEMPOTENCY_HEADER) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {

        String clientKey = request.getHeader(IDEMPOTENCY_HEADER);

        if (clientKey.isBlank() || clientKey.length() > 200) {
            error(response, 400, "Idempotency-Key debe tener entre 1 y 200 caracteres");
            return;
        }

        String studentId = request.getUserPrincipal().getName();
        String key = "idempotency:enrollments:" + studentId + ":" + clientKey;

        // 1. Reservar o recuperar una respuesta anterior.
        try {
            Boolean reserved = redis.opsForValue().setIfAbsent(key, PROCESSING, ttl);

            if (!Boolean.TRUE.equals(reserved)) {
                String saved = redis.opsForValue().get(key);

                if (saved == null || PROCESSING.equals(saved)) {
                    error(response, 409, "Petición en procesamiento o con resultado pendiente de verificar");
                } else {
                    replay(response, objectMapper.readValue(saved, StoredHttpResponse.class));
                }

                return;
            }
        } catch (DataAccessException | JacksonException ex) {
            error(response, 503, "No se pudo comprobar la idempotencia; reintenta con la misma clave");
            return;
        }

        // 2. Ejecutar la petición y capturar su respuesta.
        var cached = new ContentCachingResponseWrapper(response);
        chain.doFilter(request, cached);

        // 3. Guardar el resultado y entregarlo al cliente.
        try {
            if (cached.getStatus() < 500) {
                var result = new StoredHttpResponse(cached.getStatus(), cached.getContentType(), cached.getHeader("Location"), new String(cached.getContentAsByteArray(), StandardCharsets.UTF_8));

                redis.opsForValue().set(key, objectMapper.writeValueAsString(result), ttl);

            } else if (Boolean.TRUE.equals(request.getAttribute("idempotency.retryAllowed"))) {
                redis.delete(key);
            }
        } catch (DataAccessException | JacksonException ex) {
            logger.warn("No se pudo guardar la respuesta en Redis", ex);
        } finally {
            cached.copyBodyToResponse();
        }
    }

    private void replay(HttpServletResponse response, StoredHttpResponse saved) throws IOException {

        response.setStatus(saved.statusCode());

        if (saved.contentType() != null) {
            response.setContentType(saved.contentType());
        }

        if (saved.location() != null) {
            response.setHeader("Location", saved.location());
        }

        response.getOutputStream().write(saved.body().getBytes(StandardCharsets.UTF_8));
    }

    private void error(HttpServletResponse response, int status, String message) throws IOException {

        response.setStatus(status);
        response.setContentType("application/json");

        objectMapper.writeValue(response.getOutputStream(), Map.of("message", message));
    }
}
