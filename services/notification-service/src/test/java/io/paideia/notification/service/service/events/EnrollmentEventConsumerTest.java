package io.paideia.notification.service.service.events;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.paideia.notification.service.exception.custom.InvalidEnrollmentEventException;
import io.paideia.notification.service.model.repository.NotificationRepository;
import io.paideia.notification.service.service.NotificationService;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class EnrollmentEventConsumerTest {

    private static final UUID EVENT_ID = UUID.fromString("9bf665c6-430d-44cb-818b-bbab6cfed448");

    @Mock
    private NotificationService notificationService;
    @Mock
    private NotificationRepository notificationRepository;

    private EnrollmentEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new EnrollmentEventConsumer(notificationService, notificationRepository, JsonMapper.builder().build());
    }

    private String validPayload() {
        return """
                {"eventId":"%s","enrollmentId":"%s","studentId":"%s",
                 "notificationType":"EMAIL","subject":"Inscripción","body":"Hola",
                 "recipientEmail":"alumno@example.com"}
                """.formatted(EVENT_ID, UUID.randomUUID(), UUID.randomUUID());
    }

    @Test
    void newEventCreatesNotification() {
        when(notificationRepository.registerEvent(EVENT_ID)).thenReturn(1);

        consumer.consume(validPayload());

        verify(notificationService).create(any(), any(), eq("alumno@example.com"));
    }

    @Test
    void duplicateEventIsSkipped() {
        when(notificationRepository.registerEvent(EVENT_ID)).thenReturn(0);

        consumer.consume(validPayload());

        verify(notificationService, never()).create(any(), any(), any());
    }

    @Test
    void brokenJsonIsRejectedWithoutTouchingDatabase() {
        assertThatThrownBy(() -> consumer.consume("{invalid")).isInstanceOf(InvalidEnrollmentEventException.class);

        verify(notificationRepository, never()).registerEvent(any());
    }

    @Test
    void missingEventIdIsRejected() {
        assertThatThrownBy(() -> consumer.consume("{\"subject\":\"sin ids\"}")).isInstanceOf(InvalidEnrollmentEventException.class);
    }
}
