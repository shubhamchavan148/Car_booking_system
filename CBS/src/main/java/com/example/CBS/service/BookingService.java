package com.example.CBS.service;

import com.example.CBS.event.RideEventProducer;
import com.example.CBS.exception.BookingConflictException;
import com.example.CBS.model.*;
import com.example.CBS.model.Booking.BookingStatus;
import com.example.CBS.repository.BookingRepository;
import com.example.CBS.repository.CabRepository;
import com.example.CBS.repository.DriverRepository;
import com.example.CBS.repository.RiderRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@Slf4j
public class BookingService {

    private final BookingRepository bookingRepository;
    private final RiderRepository riderRepository;
    private final DriverRepository driverRepository;
    private final CabRepository cabRepository;
    private final PaymentService paymentService;
    private final RedisGeoService redisGeoService;
    private final RedisLockService redisLockService;
    private final RideEventProducer rideEventProducer;

    public BookingService(BookingRepository bookingRepository,
                          RiderRepository riderRepository,
                          DriverRepository driverRepository,
                          CabRepository cabRepository,
                          PaymentService paymentService,
                          RedisGeoService redisGeoService,
                          RedisLockService redisLockService,
                          RideEventProducer rideEventProducer) {
        this.bookingRepository = bookingRepository;
        this.riderRepository = riderRepository;
        this.driverRepository = driverRepository;
        this.cabRepository = cabRepository;
        this.paymentService = paymentService;
        this.redisGeoService = redisGeoService;
        this.redisLockService = redisLockService;
        this.rideEventProducer = rideEventProducer;
    }

    @Transactional
    public Booking requestRide(Long riderId, Location pickup, Location dropoff, Cab.CabType preferredCabType) {
        String riderLockKey = "lock:rider:booking:" + riderId;
        String riderToken = redisLockService.tryLock(riderLockKey, Duration.ofSeconds(10));
        if (riderToken == null) {
            throw new BookingConflictException(
                    "A ride request is already being processed for your account. Please wait a few seconds."
            );
        }

        try {
            Rider rider = riderRepository.findById(riderId)
                    .orElseThrow(() -> new RuntimeException("Rider not found with ID: " + riderId));

            Booking booking = new Booking();
            booking.setRider(rider);
            booking.setPickupLocation(pickup);
            booking.setDropoffLocation(dropoff);
            booking.setStatus(BookingStatus.PENDING);
            booking.setEstimatedFare(calculateEstimatedFare(pickup, dropoff, preferredCabType));
            booking = bookingRepository.save(booking);

            // 1. Primary lookup: Candidate drivers within 5 km via Redis Geospatial, guarded by atomic driver lock
            Optional<Driver> availableDriver = Optional.empty();
            String lockedDriverKey = null;
            String lockedDriverToken = null;
            boolean matchedViaRedis = false;

            List<Map<String, Object>> nearbyDrivers = redisGeoService.findNearbyDrivers(
                    pickup.getLatitude(), pickup.getLongitude(), 5.0, preferredCabType
            );

            for (Map<String, Object> candidate : nearbyDrivers) {
                Long candidateId = (Long) candidate.get("driverId");
                String candidateLockKey = "lock:driver:" + candidateId;
                String candidateToken = redisLockService.tryLock(candidateLockKey, Duration.ofSeconds(10));
                if (candidateToken == null) {
                    continue; // Driver currently locked by another concurrent booking
                }

                Optional<Driver> verified = driverRepository.findById(candidateId)
                        .filter(d -> Boolean.TRUE.equals(d.getIsAvailable())
                                && d.getCab() != null
                                && Boolean.TRUE.equals(d.getCab().getIsActive()));
                if (verified.isPresent()) {
                    availableDriver = verified;
                    lockedDriverKey = candidateLockKey;
                    lockedDriverToken = candidateToken;
                    matchedViaRedis = true;
                    break;
                } else {
                    redisLockService.unlock(candidateLockKey, candidateToken);
                }
            }

            // 2. Fallback lookup: PostgreSQL scan if no unlocked driver within 5 km in Redis
            if (availableDriver.isEmpty()) {
                for (Driver d : driverRepository.findByIsAvailableTrue()) {
                    if (d.getCab() != null
                            && d.getCab().getCabType() == preferredCabType
                            && Boolean.TRUE.equals(d.getCab().getIsActive())) {
                        String candidateLockKey = "lock:driver:" + d.getId();
                        String candidateToken = redisLockService.tryLock(candidateLockKey, Duration.ofSeconds(10));
                        if (candidateToken != null) {
                            availableDriver = Optional.of(d);
                            lockedDriverKey = candidateLockKey;
                            lockedDriverToken = candidateToken;
                            break;
                        }
                    }
                }
            }

            try {
                if (availableDriver.isPresent()) {
                    Driver driver = availableDriver.get();
                    Cab cab = driver.getCab();

                    booking.setDriver(driver);
                    booking.setCab(cab);
                    booking.setStatus(BookingStatus.ACCEPTED);
                    bookingRepository.save(booking);

                    driver.setIsAvailable(false);
                    driverRepository.save(driver);
                    redisGeoService.removeDriverFromGeoIndex(driver.getId(), cab.getCabType());

                    log.info("Ride {} matched via {} (locked) to Driver {} for Rider {}",
                            booking.getId(),
                            matchedViaRedis ? "Redis-Geo (<5km)" : "DB-Fallback",
                            driver.getUsername(),
                            rider.getUsername());
                } else {
                    booking.setStatus(BookingStatus.NO_DRIVER_FOUND);
                    bookingRepository.save(booking);
                    throw new BookingConflictException(
                            "No available driver found for your request at the moment. Please try again shortly."
                    );
                }
            } finally {
                redisLockService.unlock(lockedDriverKey, lockedDriverToken);
            }

            return booking;
        } finally {
            redisLockService.unlock(riderLockKey, riderToken);
        }
    }

    @Transactional
    public Booking driverAcceptsBooking(Long bookingId, Long driverId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found with ID: " + bookingId));

        if (!booking.getDriver().getId().equals(driverId)) {
            throw new SecurityException("Driver is not authorized to accept this booking.");
        }
        if (booking.getStatus() != BookingStatus.PENDING) {
            throw new IllegalArgumentException("Booking is not in PENDING status.");
        }

        booking.setStatus(BookingStatus.ACCEPTED);
        return bookingRepository.save(booking);
    }

    @Transactional
    public Booking driverArrived(Long bookingId, Long driverId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found with ID: " + bookingId));
        if (!booking.getDriver().getId().equals(driverId)) {
            throw new SecurityException("Driver is not authorized for this booking.");
        }
        if (booking.getStatus() != BookingStatus.ACCEPTED) {
            throw new IllegalArgumentException("Booking is not in ACCEPTED status.");
        }
        booking.setStatus(BookingStatus.ARRIVED);
        return bookingRepository.save(booking);
    }

    @Transactional
    public Booking startRide(Long bookingId, Long driverId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found with ID: " + bookingId));

        if (!booking.getDriver().getId().equals(driverId)) {
            throw new SecurityException("Driver is not authorized for this booking.");
        }
        if (booking.getStatus() != BookingStatus.ARRIVED) {
            throw new IllegalArgumentException("Booking must be in ARRIVED status to start.");
        }

        booking.setStatus(BookingStatus.STARTED);
        booking.setStartTime(LocalDateTime.now());
        return bookingRepository.save(booking);
    }

    @Transactional
    public Booking completeRide(Long bookingId, Long driverId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found with ID: " + bookingId));

        if (!booking.getDriver().getId().equals(driverId)) {
            throw new SecurityException("Driver is not authorized to complete this booking.");
        }
        if (booking.getStatus() != BookingStatus.STARTED) {
            throw new IllegalArgumentException("Booking is not in STARTED status.");
        }

        booking.setEndTime(LocalDateTime.now());
        booking.setStatus(BookingStatus.COMPLETED);
        booking.setActualFare(calculateActualFare(booking));
        bookingRepository.save(booking);

        paymentService.createPaymentForBooking(booking);

        Driver driver = booking.getDriver();
        driver.setIsAvailable(true);
        driver.setCurrentLocation(booking.getDropoffLocation());
        driverRepository.save(driver);

        if (booking.getCab() != null && booking.getDropoffLocation() != null) {
            redisGeoService.updateDriverLocation(
                    driver.getId(),
                    booking.getCab().getCabType(),
                    booking.getDropoffLocation().getLatitude(),
                    booking.getDropoffLocation().getLongitude()
            );
        }

        rideEventProducer.publishRideCompleted(new com.example.CBS.event.RideCompletedEvent(
                booking.getId(),
                booking.getRider().getId(),
                booking.getRider().getEmail(),
                driver.getId(),
                driver.getUsername(),
                booking.getPickupLocation() != null ? booking.getPickupLocation().getAddress() : "N/A",
                booking.getDropoffLocation() != null ? booking.getDropoffLocation().getAddress() : "N/A",
                booking.getActualFare(),
                booking.getEndTime()
        ));

        return booking;
    }
    @Transactional
    public Booking cancelBooking(Long bookingId, Long userId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new RuntimeException("Booking not found with ID: " + bookingId));
        if (!booking.getRider().getId().equals(userId)
                && (booking.getDriver() == null || !booking.getDriver().getId().equals(userId))) {
            throw new SecurityException("You are not authorized to cancel this booking.");
        }
        if (booking.getStatus() == BookingStatus.STARTED || booking.getStatus() == BookingStatus.COMPLETED) {
            throw new IllegalArgumentException("Cannot cancel a ride that has already started or completed.");
        }
        booking.setStatus(BookingStatus.CANCELLED);
        Booking cancelledBooking = bookingRepository.save(booking);
        if (booking.getDriver() != null) {
            Driver driver = booking.getDriver();
            driver.setIsAvailable(true);
            driverRepository.save(driver);
            if (booking.getCab() != null && driver.getCurrentLocation() != null) {
                redisGeoService.updateDriverLocation(
                        driver.getId(),
                        booking.getCab().getCabType(),
                        driver.getCurrentLocation().getLatitude(),
                        driver.getCurrentLocation().getLongitude()
                );
            }
        }
        if (cancelledBooking.getPayment() != null
                && cancelledBooking.getPayment().getStatus() == Payment.PaymentStatus.COMPLETED) {
            log.info("Initiating refund for cancelled booking. Booking ID: {}", bookingId);
        }
        return cancelledBooking;
    }
    @Transactional(readOnly = true)
    public List getRiderBookings(Long riderId) {
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new RuntimeException("Rider not found with ID: " + riderId));
        return bookingRepository.findByRiderOrderByCreatedAtDesc(rider);
    }
    @Transactional(readOnly = true)
    public List<Booking> getDriverBookings(Long driverId) {
        Driver driver = driverRepository.findById(driverId)
                .orElseThrow(() -> new RuntimeException("Driver not found with ID: " + driverId));
        return bookingRepository.findByDriverOrderByCreatedAtDesc(driver);
    }
    @Transactional(readOnly = true)
    public Optional<Booking> getBookingById(Long bookingId) {
        return bookingRepository.findById(bookingId);
    }
    private BigDecimal calculateEstimatedFare(Location pickup, Location dropoff, Cab.CabType cabType) {
        double distance = calculateDistance(pickup, dropoff);
        BigDecimal baseFare = BigDecimal.valueOf(10.0);
        BigDecimal ratePerKm = BigDecimal.valueOf(2.0);
        switch (cabType) {
            case SEDAN:
                ratePerKm = BigDecimal.valueOf(2.5);
                break;
            case SUV:
                ratePerKm = BigDecimal.valueOf(3.5);
                break;
            case LUXURY:
                ratePerKm = BigDecimal.valueOf(5.0);
                break;
            default:
                break;
        }
        return baseFare.add(ratePerKm.multiply(BigDecimal.valueOf(distance)));
    }
    private BigDecimal calculateActualFare(Booking booking) {
        return booking.getEstimatedFare();
    }
    private double calculateDistance(Location loc1, Location loc2) {
        final int R = 6371;
        double latDistance = Math.toRadians(loc2.getLatitude() - loc1.getLatitude());
        double lonDistance = Math.toRadians(loc2.getLongitude() - loc1.getLongitude());
        double a = Math.sin(latDistance / 2) * Math.sin(latDistance / 2)
                + Math.cos(Math.toRadians(loc1.getLatitude())) * Math.cos(Math.toRadians(loc2.getLatitude()))
                * Math.sin(lonDistance / 2) * Math.sin(lonDistance / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return R * c;
    }
    public Page<Booking> getAllBookings(Pageable pageable) {
        return bookingRepository.findAll(pageable);
    }
}
