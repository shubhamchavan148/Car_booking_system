package com.example.CBS.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class RideEventConsumer {

    @KafkaListener(topics = RideEventProducer.TOPIC, groupId = "cbs-receipt-group")
    public void handleRideCompleted(RideCompletedEvent event) {
        log.info("==========================================================");
        log.info("[KAFKA CONSUMER] Digital Ride Receipt & Driver Settlement");
        log.info("Booking #{} | Rider: {} | Driver: {}", event.getBookingId(), event.getRiderEmail(), event.getDriverUsername());
        log.info("Route: {} -> {}", event.getPickupAddress(), event.getDropoffAddress());
        log.info("Final Fare Settled: INR {} | Completed At: {}", event.getActualFare(), event.getCompletedAt());
        log.info("==========================================================");
    }
}
