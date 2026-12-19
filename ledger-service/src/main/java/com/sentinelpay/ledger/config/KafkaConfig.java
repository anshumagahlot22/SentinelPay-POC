package com.sentinelpay.ledger.config;

import com.sentinelpay.ledger.service.InvalidPaymentEventException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.time.Duration;

/**
 * Kafka error handling for the ledger consumer.
 *
 * <ul>
 *   <li>A transient failure (database down, timeout) is retried {@code max-retries} times with a
 *       fixed pause between tries, on the same consumer, so ordering within the partition holds.</li>
 *   <li>After the last retry, or at once for an {@link InvalidPaymentEventException} (a poison
 *       message that will never succeed), the record is published to {@code <topic>.DLT} and the
 *       consumer moves on. Nothing is lost: the DLT keeps the original value, key and headers plus
 *       the exception details.</li>
 * </ul>
 */
@Configuration
public class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);

    @Bean
    public NewTopic paymentEventsTopic(@Value("${ledger.kafka.topic}") String topic,
                                       @Value("${ledger.kafka.partitions:3}") int partitions) {
        return TopicBuilder.name(topic).partitions(partitions).replicas(1).build();
    }

    @Bean
    public NewTopic paymentEventsDeadLetterTopic(@Value("${ledger.kafka.topic}") String topic) {
        return TopicBuilder.name(topic + ".DLT").partitions(1).replicas(1).build();
    }

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<Object, Object> kafkaTemplate,
                                                 @Value("${ledger.kafka.retry-interval:1s}") Duration retryInterval,
                                                 @Value("${ledger.kafka.max-retries:3}") long maxRetries) {
        // Partition -1 lets Kafka pick the DLT partition, so the DLT may have fewer partitions than the source.
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, ex) -> {
                    log.error("Sending record from {}-{} offset {} to the dead-letter topic: {}",
                            record.topic(), record.partition(), record.offset(), ex.getMessage());
                    return new TopicPartition(record.topic() + ".DLT", -1);
                });
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer,
                new FixedBackOff(retryInterval.toMillis(), maxRetries));
        handler.addNotRetryableExceptions(InvalidPaymentEventException.class);
        return handler;
    }
}
