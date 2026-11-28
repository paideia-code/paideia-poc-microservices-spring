package io.paideia.enrollment.service.exception.handler;

import java.time.Instant;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.HttpServerErrorException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.bulkhead.BulkheadFullException;

import io.paideia.enrollment.service.exception.custom.CourseNotAvailableException;
import io.paideia.enrollment.service.exception.custom.CourseServiceUnavailableException;
import io.paideia.enrollment.service.exception.custom.EnrollmentAlreadyExistsException;
import io.paideia.enrollment.service.exception.custom.EnrollmentNotFoundException;
import io.paideia.enrollment.service.exception.handler.ErrorResponseDTO.FieldErrorDTO;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // --- Errores de dominio ---

    @ExceptionHandler(EnrollmentNotFoundException.class)
    public ResponseEntity<ErrorResponseDTO> handleEnrollmentNotFound(EnrollmentNotFoundException ex, WebRequest request) {
        return build(HttpStatus.NOT_FOUND, ex.getMessage(), request);
    }

    @ExceptionHandler(CourseNotAvailableException.class)
    public ResponseEntity<ErrorResponseDTO> handleCourseNotAvailable(CourseNotAvailableException ex, WebRequest request) {
        return build(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage(), request);
    }

    @ExceptionHandler(EnrollmentAlreadyExistsException.class)
    public ResponseEntity<ErrorResponseDTO> handleEnrollmentConflict(EnrollmentAlreadyExistsException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), request);
    }

    // --- Errores de validación ---

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponseDTO> handleValidation(MethodArgumentNotValidException ex, WebRequest request) {
        List<FieldErrorDTO> fieldErrors = ex.getBindingResult().getFieldErrors().stream().map(e -> new FieldErrorDTO(e.getField(), e.getDefaultMessage())).toList();
        return build(HttpStatus.valueOf(422), "Validation failed", request, fieldErrors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponseDTO> handleUnreadable(HttpMessageNotReadableException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Malformed or unreadable request body", request);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ErrorResponseDTO> handleMissingRequestHeader(MissingRequestHeaderException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Missing required header: " + ex.getHeaderName(), request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponseDTO> handleTypeMismatch(MethodArgumentTypeMismatchException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Invalid request value: " + ex.getName(), request);
    }

    @ExceptionHandler({ResourceAccessException.class, HttpServerErrorException.class})
    public ResponseEntity<ErrorResponseDTO> handleDependencyUnavailable(Exception ex, WebRequest request) {
        log.warn("HTTP dependency unavailable or timed out", ex);
        return build(HttpStatus.SERVICE_UNAVAILABLE, "Un servicio necesario no está disponible o demoró demasiado", request);
    }

    @ExceptionHandler(CallNotPermittedException.class)
    public ResponseEntity<ErrorResponseDTO> handleCircuitOpen(CallNotPermittedException ex, WebRequest request, HttpServletRequest servletRequest) {
        servletRequest.setAttribute("idempotency.retryAllowed", true);
        return build(HttpStatus.SERVICE_UNAVAILABLE, "El circuito de Courses está abierto. La llamada fue bloqueada temporalmente; reintenta más tarde.", request);
    }

    @ExceptionHandler(CourseServiceUnavailableException.class)
    public ResponseEntity<ErrorResponseDTO> handleCourseUnavailable(CourseServiceUnavailableException ex, WebRequest request, HttpServletRequest servletRequest) {
        servletRequest.setAttribute("idempotency.retryAllowed", true);
        return build(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request);
    }

    @ExceptionHandler(BulkheadFullException.class)
    public ResponseEntity<ErrorResponseDTO> handleBulkheadFull(BulkheadFullException ex, WebRequest request, HttpServletRequest servletRequest) {
        servletRequest.setAttribute("idempotency.retryAllowed", true);
        return build(HttpStatus.SERVICE_UNAVAILABLE, "Se alcanzó el límite de llamadas simultáneas a Courses. Reintenta más tarde.", request);
    }

    // --- Fallback general ---

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponseDTO> handleGeneric(Exception ex, WebRequest request) {
        log.error("Unexpected error", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error", request);
    }

    // --- Helpers ---

    private ResponseEntity<ErrorResponseDTO> build(HttpStatus status, String message, WebRequest request) {
        ErrorResponseDTO body = new ErrorResponseDTO(Instant.now(), status.value(), status.getReasonPhrase(), message, extractPath(request));
        return ResponseEntity.status(status).body(body);
    }

    private ResponseEntity<ErrorResponseDTO> build(HttpStatus status, String message, WebRequest request, List<FieldErrorDTO> fieldErrors) {
        ErrorResponseDTO body = new ErrorResponseDTO(Instant.now(), status.value(), status.getReasonPhrase(), message, extractPath(request), fieldErrors);
        return ResponseEntity.status(status).body(body);
    }

    private String extractPath(WebRequest request) {
        return request.getDescription(false).replace("uri=", "");
    }
}
