package io.paideia.enrollment.service.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.paideia.enrollment.service.client.CourseClient;
import io.paideia.enrollment.service.client.PaymentClient;
import io.paideia.enrollment.service.client.dto.CourseClientDTO;
import io.paideia.enrollment.service.client.dto.PaymentClientResponseDTO;
import io.paideia.enrollment.service.controller.dto.EnrollmentRequestDTO;
import io.paideia.enrollment.service.enums.EnrollmentStatus;
import io.paideia.enrollment.service.exception.custom.CourseNotAvailableException;
import io.paideia.enrollment.service.exception.custom.EnrollmentAlreadyExistsException;
import io.paideia.enrollment.service.model.entity.EnrollmentEntity;
import io.paideia.enrollment.service.model.repository.EnrollmentRepository;
import io.paideia.enrollment.service.service.events.EnrollmentCreatedEvent;
import io.paideia.enrollment.service.service.events.EnrollmentOutboxWriter;
import io.paideia.enrollment.service.service.mapper.EnrollmentMapper;

@ExtendWith(MockitoExtension.class)
class EnrollmentServiceTest {

    private static final UUID STUDENT_ID = UUID.randomUUID();
    private static final UUID COURSE_ID = UUID.randomUUID();
    private static final String EMAIL = "alumno@example.com";
    private static final EnrollmentRequestDTO REQUEST = new EnrollmentRequestDTO(COURSE_ID);

    @Mock
    private EnrollmentRepository enrollmentRepository;
    @Mock
    private CourseClient courseClient;
    @Mock
    private PaymentClient paymentClient;
    @Mock
    private EnrollmentOutboxWriter outboxWriter;

    private EnrollmentService service;

    @BeforeEach
    void setUp() {
        service = new EnrollmentService(enrollmentRepository, new EnrollmentMapper(), courseClient, paymentClient, outboxWriter);
    }

    private void courseIs(String status) {
        when(courseClient.findById(COURSE_ID)).thenReturn(new CourseClientDTO(COURSE_ID, "Spring Boot", new BigDecimal("79.99"), status));
    }

    private void paymentReturns(String status) {
        when(paymentClient.process(any(), any())).thenReturn(new PaymentClientResponseDTO(UUID.randomUUID(), new BigDecimal("79.99"), status));
        when(enrollmentRepository.saveAndFlush(any(EnrollmentEntity.class))).thenAnswer(inv -> {
            EnrollmentEntity e = inv.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });
    }

    @Test
    void approvedPaymentEnrollsAndWritesOutboxEvent() {
        courseIs("PUBLISHED");
        paymentReturns("APPROVED");

        var response = service.enroll(STUDENT_ID, EMAIL, "NORMAL", REQUEST);

        assertThat(response.status()).isEqualTo(EnrollmentStatus.ENROLLED);
        var captor = ArgumentCaptor.forClass(EnrollmentCreatedEvent.class);
        verify(outboxWriter).save(captor.capture());
        assertThat(captor.getValue().notificationType()).isEqualTo("ENROLLMENT_CONFIRMED");
        assertThat(captor.getValue().recipientEmail()).isEqualTo(EMAIL);
    }

    @Test
    void rejectedPaymentSavesRejectedEnrollment() {
        courseIs("PUBLISHED");
        paymentReturns("REJECTED");

        var response = service.enroll(STUDENT_ID, EMAIL, "NORMAL", REQUEST);

        assertThat(response.status()).isEqualTo(EnrollmentStatus.REJECTED);
    }

    @Test
    void unpublishedCourseIsRejectedBeforeCharging() {
        courseIs("DRAFT");

        assertThatThrownBy(() -> service.enroll(STUDENT_ID, EMAIL, "NORMAL", REQUEST)).isInstanceOf(CourseNotAvailableException.class);

        verifyNoInteractions(paymentClient, outboxWriter);
    }

    @Test
    void alreadyEnrolledStudentIsNotChargedTwice() {
        courseIs("PUBLISHED");
        when(enrollmentRepository.existsByCourseIdAndStudentIdAndStatus(COURSE_ID, STUDENT_ID, EnrollmentStatus.ENROLLED)).thenReturn(true);

        assertThatThrownBy(() -> service.enroll(STUDENT_ID, EMAIL, "NORMAL", REQUEST)).isInstanceOf(EnrollmentAlreadyExistsException.class);

        verifyNoInteractions(paymentClient);
        verify(enrollmentRepository, never()).saveAndFlush(any());
    }
}
