package io.paideia.enrollment.service.service.events;

import java.time.Instant;
import java.util.concurrent.ExecutionException;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.paideia.enrollment.service.model.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import static io.paideia.enrollment.service.config.KafkaTopicConfig.ENROLLMENT_EVENTS_TOPIC;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxPublisher {

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, EnrollmentCreatedEvent> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedDelayString = "${enrollments.outbox.poll-interval:2s}")
    @Transactional
    public void publishPending() {
        var pendingEvents = outboxEventRepository.findTop10ByPublishedAtIsNullOrderByCreatedAtAscIdAsc();

        for (var pending : pendingEvents) {
            try {
                var event = objectMapper.readValue(pending.getPayload(), EnrollmentCreatedEvent.class);

                kafkaTemplate.send(ENROLLMENT_EVENTS_TOPIC, event.enrollmentId().toString(), event).get();

                pending.setPublishedAt(Instant.now());

                log.info("event=outbox.published eventId={} enrollmentId={}", pending.getId(), pending.getEnrollmentId());

            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                log.warn("event=outbox.interrupted eventId={}", pending.getId());
                return;

            } catch (ExecutionException | RuntimeException ex) {
                log.warn("event=outbox.pending eventId={} error={}", pending.getId(), ex.getMessage());
                return;
            }
        }
    }
}
