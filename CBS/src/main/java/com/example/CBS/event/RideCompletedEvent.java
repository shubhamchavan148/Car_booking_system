package com.example.CBS.event;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class RideCompletedEvent {
    private Long bookingId;
    private Long riderId;
    private String riderEmail;
    private Long driverId;
    private String driverUsername;
    private String pickupAddress;
    private String dropoffAddress;
    private BigDecimal actualFare;
    private LocalDateTime completedAt;
}
