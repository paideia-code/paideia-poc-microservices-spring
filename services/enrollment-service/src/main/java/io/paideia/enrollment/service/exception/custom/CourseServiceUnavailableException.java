package io.paideia.enrollment.service.exception.custom;

public class CourseServiceUnavailableException extends RuntimeException {

    public CourseServiceUnavailableException(Throwable cause) {
        super("El servicio de cursos no está disponible temporalmente", cause);
    }
}
