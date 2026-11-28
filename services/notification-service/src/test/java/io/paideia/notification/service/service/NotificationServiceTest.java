package io.paideia.notification.service.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import io.paideia.notification.service.controller.dto.NotificationRequestDTO;
import io.paideia.notification.service.enums.NotificationStatus;
import io.paideia.notification.service.exception.custom.InvalidNotificationException;
import io.paideia.notification.service.exception.custom.NotificationDeliveryException;
import io.paideia.notification.service.model.entity.NotificationEntity;
import io.paideia.notification.service.model.repository.NotificationRepository;
import io.paideia.notification.service.service.mapper.NotificationMapper;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final UUID STUDENT_ID = UUID.randomUUID();
    private static final NotificationRequestDTO REQUEST = new NotificationRequestDTO("EMAIL", "Inscripción", "Hola");

    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private JavaMailSender mailSender;

    private NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(notificationRepository, new NotificationMapper(), mailSender);
        ReflectionTestUtils.setField(service, "fromEmail", "no-reply@paideia.io");
    }

    private void repositoryReturnsWhatItSaves() {
        when(notificationRepository.save(any(NotificationEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void sendsMailAndMarksAsSent() {
        repositoryReturnsWhatItSaves();

        var response = service.create(REQUEST, STUDENT_ID, "alumno@example.com");

        var captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        assertThat(captor.getValue().getTo()).containsExactly("alumno@example.com");
        assertThat(captor.getValue().getFrom()).isEqualTo("no-reply@paideia.io");
        assertThat(response.status()).isEqualTo(NotificationStatus.SENT);
    }

    @Test
    void mailFailureIsPropagatedAsRetryable() {
        repositoryReturnsWhatItSaves();
        doThrow(new MailSendException("SMTP caído")).when(mailSender).send(any(SimpleMailMessage.class));

        assertThatThrownBy(() -> service.create(REQUEST, STUDENT_ID, "alumno@example.com")).isInstanceOf(NotificationDeliveryException.class).hasCauseInstanceOf(MailSendException.class);
    }

    @Test
    void missingEmailIsRejectedBeforeSavingOrSending() {
        assertThatThrownBy(() -> service.create(REQUEST, STUDENT_ID, "  ")).isInstanceOf(InvalidNotificationException.class);

        verify(notificationRepository, never()).save(any());
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }
}
