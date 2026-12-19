package com.sentinelpay.payment.config;

import com.sentinelpay.common.event.PaymentEvent;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declares {@code payment-events}. The ledger declares the same topic with the same settings,
 * so whichever service starts first creates it.
 */
@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic paymentEventsTopic(@Value("${payment.outbox.partitions:3}") int partitions) {
        return TopicBuilder.name(PaymentEvent.TOPIC).partitions(partitions).replicas(1).build();
    }
}
