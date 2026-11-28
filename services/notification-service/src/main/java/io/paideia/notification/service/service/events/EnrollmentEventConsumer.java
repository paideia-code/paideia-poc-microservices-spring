package io.paideia.notification.service.service.events;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.paideia.notification.service.controller.dto.NotificationRequestDTO;
import io.paideia.notification.service.exception.custom.InvalidEnrollmentEventException;
import io.paideia.notification.service.model.repository.NotificationRepository;
import io.paideia.notification.service.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
@Slf4j
public class EnrollmentEventConsumer {

    private final NotificationService notificationService;
    private final NotificationRepository notificationRepository;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = "enrollment.events", groupId = "${spring.kafka.consumer.group-id}")
    @Transactional
    public void consume(String payload) {

        EnrollmentCreatedEvent event = readEvent(payload);

        if (notificationRepository.registerEvent(event.eventId()) == 0) {
            log.info("event=notification.duplicate eventId={} enrollmentId={}", event.eventId(), event.enrollmentId());
            return;
        }

        NotificationRequestDTO notification = new NotificationRequestDTO(event.notificationType(), event.subject(), event.body());

        notificationService.create(notification, event.studentId(), event.recipientEmail());

        log.info("event=notification.processed eventId={} enrollmentId={}", event.eventId(), event.enrollmentId());
    }

    private EnrollmentCreatedEvent readEvent(String payload) {
        try {
            EnrollmentCreatedEvent event = objectMapper.readValue(payload, EnrollmentCreatedEvent.class);
            if (event == null || event.eventId() == null || event.enrollmentId() == null || event.studentId() == null) {
                throw new InvalidEnrollmentEventException("Faltan identificadores obligatorios");
            }
            return event;
        } catch (JacksonException ex) {
            throw new InvalidEnrollmentEventException("El mensaje no cumple el contrato", ex);
        }
    }
}
