package com.example.CBS.service;

import com.example.CBS.model.Cab;
import com.example.CBS.model.Driver;
import com.example.CBS.repository.CabRepository;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class RedisGeoService {

    private final StringRedisTemplate redisTemplate;
    private final CabRepository cabRepository;

    private static final String GEO_KEY_PREFIX = "drivers:geo:";

    private String geoKey(Cab.CabType cabType) {
        return GEO_KEY_PREFIX + cabType.name();
    }

    /**
     * Warm up Redis Geospatial indexes from PostgreSQL on startup so all seeded drivers are immediately searchable.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional(readOnly = true)
    public void syncAvailableDriversToRedis() {
        List<Cab> activeCabs = cabRepository.findAll();
        int indexed = 0;
        for (Cab cab : activeCabs) {
            Driver driver = cab.getDriver();
            if (Boolean.TRUE.equals(cab.getIsActive())
                    && driver != null
                    && Boolean.TRUE.equals(driver.getIsAvailable())
                    && driver.getCurrentLocation() != null
                    && driver.getCurrentLocation().getLatitude() != null
                    && driver.getCurrentLocation().getLongitude() != null) {
                updateDriverLocation(
                        driver.getId(),
                        cab.getCabType(),
                        driver.getCurrentLocation().getLatitude(),
                        driver.getCurrentLocation().getLongitude()
                );
                indexed++;
            }
        }
        log.info("Redis Geo Warmup Complete: Indexed {} available drivers into Redis Geospatial sets.", indexed);
    }

    /**
     * GEOADD driver coordinates into the cabType-specific geospatial set (Note: Redis uses Longitude, Latitude order).
     */
    public void updateDriverLocation(Long driverId, Cab.CabType cabType, double latitude, double longitude) {
        if (driverId == null || cabType == null) {
            return;
        }
        redisTemplate.opsForGeo().add(
                geoKey(cabType),
                new Point(longitude, latitude),
                driverId.toString()
        );
    }

    /**
     * Remove driver from Redis Geo index when offline or currently on an active trip.
     */
    public void removeDriverFromGeoIndex(Long driverId, Cab.CabType cabType) {
        if (driverId == null || cabType == null) {
            return;
        }
        redisTemplate.opsForGeo().remove(geoKey(cabType), driverId.toString());
    }

    /**
     * Query Redis for nearest available drivers within radiusKm, ordered closest-first (ASC).
     */
    public List<Map<String, Object>> findNearbyDrivers(double latitude, double longitude, double radiusKm, Cab.CabType cabType) {
        Circle searchArea = new Circle(new Point(longitude, latitude), new Distance(radiusKm, Metrics.KILOMETERS));
        RedisGeoCommands.GeoRadiusCommandArgs args = RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                .includeDistance()
                .includeCoordinates()
                .sort(Sort.Direction.ASC)
                .limit(10);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redisTemplate.opsForGeo().radius(geoKey(cabType), searchArea, args);

        if (results == null) {
            return Collections.emptyList();
        }

        return results.getContent().stream()
                .map((GeoResult<RedisGeoCommands.GeoLocation<String>> r) -> Map.<String, Object>of(
                        "driverId", Long.parseLong(r.getContent().getName()),
                        "cabType", cabType.name(),
                        "distanceKm", Math.round(r.getDistance().getValue() * 100.0) / 100.0,
                        "longitude", r.getContent().getPoint().getX(),
                        "latitude", r.getContent().getPoint().getY()
                ))
                .toList();
    }

    /**
     * Returns the single closest available driver ID within radiusKm, or null if none found.
     */
    public Long findNearestDriverId(double latitude, double longitude, double radiusKm, Cab.CabType cabType) {
        List<Map<String, Object>> nearby = findNearbyDrivers(latitude, longitude, radiusKm, cabType);
        return nearby.isEmpty() ? null : (Long) nearby.get(0).get("driverId");
    }
}
