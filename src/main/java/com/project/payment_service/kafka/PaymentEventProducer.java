package com.project.payment_service.kafka;

import com.project.payment_service.kafka.event.PaymentEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentEventProducer {

    private final KafkaTemplate<String, PaymentEvent> kafkaTemplate;

    @Value("${app.kafka.topics.payment-events}")
    private String topic;

    public void send(PaymentEvent event) {
        kafkaTemplate.send(topic, event.orderId().toString(), event)
                .whenComplete((result, ex) -> {
                    if(ex != null) {
                        log.error("Producer failed with sending the payment event {}", event);
                    } else {
                        log.info("Payment event successfully sent to topic by producer");
                    }
                });
    }
}
