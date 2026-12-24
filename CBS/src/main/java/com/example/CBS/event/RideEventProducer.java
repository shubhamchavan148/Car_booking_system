package com.example.CBS.event;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class RideEventProducer {

    public static final String TOPIC = "ride-completed-events";
    private final KafkaTemplate<String, RideCompletedEvent> kafkaTemplate;

    public void publishRideCompleted(RideCompletedEvent event) {
        log.info("Publishing RideCompletedEvent to Kafka topic '{}' for Booking ID: {}", TOPIC, event.getBookingId());
        kafkaTemplate.send(TOPIC, event.getBookingId().toString(), event);
    }
}
