package io.paideia.enrollment.service.service.events;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.paideia.enrollment.service.model.entity.OutboxEventEntity;
import io.paideia.enrollment.service.model.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class EnrollmentOutboxWriter {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void save(EnrollmentCreatedEvent event) {
        var outboxEvent = OutboxEventEntity.builder().id(event.eventId()).enrollmentId(event.enrollmentId()).payload(objectMapper.writeValueAsString(event)).createdAt(event.occurredAt()).build();

        outboxEventRepository.save(outboxEvent);
    }
}
