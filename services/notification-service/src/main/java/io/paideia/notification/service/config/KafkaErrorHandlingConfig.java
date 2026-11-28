package io.paideia.notification.service.config;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import io.paideia.notification.service.exception.custom.InvalidEnrollmentEventException;
import io.paideia.notification.service.exception.custom.InvalidNotificationException;

@Configuration
public class KafkaErrorHandlingConfig {

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {

        // 1. A dónde va un mensaje que no se pudo procesar
        var recoverer = new DeadLetterPublishingRecoverer(template, (record, ex) -> new TopicPartition(KafkaTopicConfig.ENROLLMENT_NOTIFICATION_DLT, record.partition()));
        recoverer.setFailIfSendResultIsError(true);

        // 2. Cuántas veces y cada cuánto: 2 s de espera, 2 reintentos (3 intentos en
        // total)
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(2000L, 2L));

        // 3. Errores sin arreglo: directo al DLT, sin reintentar
        handler.addNotRetryableExceptions(InvalidEnrollmentEventException.class, InvalidNotificationException.class);

        return handler;
    }
}
