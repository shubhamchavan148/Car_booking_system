package com.example.CBS.controller;

import com.example.CBS.model.Cab;
import com.example.CBS.model.Location;
import com.example.CBS.payload.request.CabRegistrationRequest;
import com.example.CBS.payload.request.DriverLocationUpdateRequest;
import com.example.CBS.security.services.UserDetailsImpl;
import com.example.CBS.service.CabService;
import com.example.CBS.service.RedisGeoService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/drivers/cabs")
public class CabController {

    private final CabService cabService;
    private final RedisGeoService redisGeoService;

    public CabController(CabService cabService, RedisGeoService redisGeoService) {
        this.cabService = cabService;
        this.redisGeoService = redisGeoService;
    }

    private Long getCurrentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl) {
            return ((UserDetailsImpl) authentication.getPrincipal()).getId();
        }
        throw new IllegalStateException("User not authenticated.");
    }

    @PostMapping("/register")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<Cab> registerCab(@Valid @RequestBody CabRegistrationRequest request) {
        Long driverId = getCurrentUserId();
        Cab cab = new Cab(
                null,
                request.getLicensePlate(),
                request.getMake(),
                request.getModel(),
                request.getCabType(),
                request.getCapacity(),
                null,
                null,
                true
        );
        Cab registeredCab = cabService.registerCab(driverId, cab);
        return new ResponseEntity<>(registeredCab, HttpStatus.CREATED);
    }

    @PutMapping("/location")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<String> updateDriverLocation(@Valid @RequestBody DriverLocationUpdateRequest request) {
        Long driverId = getCurrentUserId();
        Location location = new Location();
        location.setLatitude(request.getCurrentLocation().getLatitude());
        location.setLongitude(request.getCurrentLocation().getLongitude());
        location.setAddress(request.getCurrentLocation().getAddress());
        cabService.updateDriverLocation(driverId, location);
        return ResponseEntity.ok("Driver location updated successfully.");
    }

    @PutMapping("/availability")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<String> updateDriverAvailability(@RequestParam boolean available) {
        Long driverId = getCurrentUserId();
        cabService.updateDriverAvailability(driverId, available);
        return ResponseEntity.ok("Driver availability updated to " + available + ".");
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<Cab> getMyCabDetails() {
        Long driverId = getCurrentUserId();
        return cabService.getCabByDriverId(driverId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/active")
    @PreAuthorize("hasAnyRole('RIDER', 'ADMIN')")
    public ResponseEntity<List<Cab>> getAllActiveCabs() {
        return ResponseEntity.ok(cabService.getAllActiveCabs());
    }

    @GetMapping("/nearby")
    @PreAuthorize("hasAnyRole('RIDER', 'DRIVER', 'ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> getNearbyCabs(
            @RequestParam double lat,
            @RequestParam double lon,
            @RequestParam(defaultValue = "5.0") double radiusKm,
            @RequestParam(defaultValue = "SEDAN") Cab.CabType cabType) {
        return ResponseEntity.ok(redisGeoService.findNearbyDrivers(lat, lon, radiusKm, cabType));
    }
}
