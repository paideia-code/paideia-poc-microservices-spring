package io.paideia.notification.service.exception.custom;

public class InvalidEnrollmentEventException extends RuntimeException {

    public InvalidEnrollmentEventException(String message) {
        super(message);
    }

    public InvalidEnrollmentEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
