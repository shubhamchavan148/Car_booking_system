package com.example.CBS.service;

import com.example.CBS.model.Cab;
import com.example.CBS.model.Driver;
import com.example.CBS.model.Location;
import com.example.CBS.repository.CabRepository;
import com.example.CBS.repository.DriverRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
public class CabService {

    private final CabRepository cabRepository;
    private final DriverRepository driverRepository;
    private final RedisGeoService redisGeoService;

    public CabService(CabRepository cabRepository, DriverRepository driverRepository, RedisGeoService redisGeoService) {
        this.cabRepository = cabRepository;
        this.driverRepository = driverRepository;
        this.redisGeoService = redisGeoService;
    }

    @Transactional
    public Cab registerCab(Long driverId, Cab cabDetails) {
        Driver driver = driverRepository.findById(driverId)
                .orElseThrow(() -> new RuntimeException("Driver not found with ID: " + driverId));

        if (cabRepository.findByDriver(driver).isPresent()) {
            throw new IllegalArgumentException("Driver already has a registered cab.");
        }
        if (cabRepository.findByLicensePlate(cabDetails.getLicensePlate()).isPresent()) {
            throw new IllegalArgumentException("Cab with this license plate already exists.");
        }

        cabDetails.setDriver(driver);
        cabDetails.setIsActive(true);
        Cab savedCab = cabRepository.save(cabDetails);
        driver.setCab(savedCab);
        driverRepository.save(driver);

        if (Boolean.TRUE.equals(driver.getIsAvailable()) && driver.getCurrentLocation() != null) {
            redisGeoService.updateDriverLocation(
                    driverId,
                    savedCab.getCabType(),
                    driver.getCurrentLocation().getLatitude(),
                    driver.getCurrentLocation().getLongitude()
            );
        }
        return savedCab;
    }

    @Transactional(readOnly = true)
    public Optional<Cab> getCabById(Long cabId) {
        return cabRepository.findById(cabId);
    }

    @Transactional(readOnly = true)
    public List<Cab> getAllActiveCabs() {
        return cabRepository.findByIsActiveTrue();
    }

    @Transactional(readOnly = true)
    public Optional<Cab> getCabByDriverId(Long driverId) {
        return driverRepository.findById(driverId)
                .map(cabRepository::findByDriver)
                .orElse(Optional.empty());
    }

    @Transactional
    public Cab updateCabDetails(Long cabId, Cab cabDetails) {
        Cab existingCab = cabRepository.findById(cabId)
                .orElseThrow(() -> new RuntimeException("Cab not found with ID: " + cabId));

        Cab.CabType previousType = existingCab.getCabType();
        existingCab.setMake(cabDetails.getMake());
        existingCab.setModel(cabDetails.getModel());
        existingCab.setCabType(cabDetails.getCabType());
        existingCab.setCapacity(cabDetails.getCapacity());
        existingCab.setIsActive(cabDetails.getIsActive());

        if (!existingCab.getLicensePlate().equals(cabDetails.getLicensePlate())) {
            if (cabRepository.findByLicensePlate(cabDetails.getLicensePlate()).isPresent()) {
                throw new IllegalArgumentException("New license plate is already in use.");
            }
            existingCab.setLicensePlate(cabDetails.getLicensePlate());
        }

        Cab updated = cabRepository.save(existingCab);
        if (previousType != updated.getCabType() && updated.getDriver() != null) {
            redisGeoService.removeDriverFromGeoIndex(updated.getDriver().getId(), previousType);
        }
        return updated;
    }

    @Transactional
    public void deactivateCab(Long cabId) {
        Cab cab = cabRepository.findById(cabId)
                .orElseThrow(() -> new RuntimeException("Cab not found with ID: " + cabId));
        cab.setIsActive(false);
        cabRepository.save(cab);
        if (cab.getDriver() != null) {
            redisGeoService.removeDriverFromGeoIndex(cab.getDriver().getId(), cab.getCabType());
        }
    }

    @Transactional
    public void updateDriverLocation(Long driverId, Location newLocation) {
        Driver driver = driverRepository.findById(driverId)
                .orElseThrow(() -> new RuntimeException("Driver not found with ID: " + driverId));
        driver.setCurrentLocation(newLocation);
        driverRepository.save(driver);

        cabRepository.findByDriver(driver).ifPresent(cab -> {
            cab.setCurrentCabLocation(newLocation);
            cabRepository.save(cab);
            if (Boolean.TRUE.equals(driver.getIsAvailable()) && Boolean.TRUE.equals(cab.getIsActive())) {
                redisGeoService.updateDriverLocation(
                        driverId,
                        cab.getCabType(),
                        newLocation.getLatitude(),
                        newLocation.getLongitude()
                );
            }
        });
    }

    @Transactional
    public void updateDriverAvailability(Long driverId, boolean isAvailable) {
        Driver driver = driverRepository.findById(driverId)
                .orElseThrow(() -> new RuntimeException("Driver not found with ID: " + driverId));
        driver.setIsAvailable(isAvailable);
        driverRepository.save(driver);

        cabRepository.findByDriver(driver).ifPresent(cab -> {
            if (isAvailable && Boolean.TRUE.equals(cab.getIsActive()) && driver.getCurrentLocation() != null) {
                redisGeoService.updateDriverLocation(
                        driverId,
                        cab.getCabType(),
                        driver.getCurrentLocation().getLatitude(),
                        driver.getCurrentLocation().getLongitude()
                );
            } else {
                redisGeoService.removeDriverFromGeoIndex(driverId, cab.getCabType());
            }
        });
    }
}
