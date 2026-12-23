package com.example.CBS.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.datafaker.Faker;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class CbsDataSeeder implements CommandLineRunner {

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;

    private static final String[][] MUMBAI_HUBS = {
            {"19.0096", "72.8375", "Parel, Mumbai"},
            {"18.9977", "72.8376", "Lower Parel, Mumbai"},
            {"19.0653", "72.8687", "Bandra Kurla Complex (BKC), Mumbai"},
            {"19.0178", "72.8478", "Dadar TT, Mumbai"},
            {"19.0596", "72.8295", "Bandra West, Mumbai"},
            {"19.1136", "72.8697", "Andheri East, Mumbai"},
            {"19.1197", "72.9051", "Powai Lake, Mumbai"},
            {"18.9220", "72.8347", "Colaba Causeway, Mumbai"}
    };

    private static final String[][] CAB_MODELS = {
            {"Maruti Suzuki", "Swift Dzire", "SEDAN", "4"},
            {"Hyundai", "Aura", "SEDAN", "4"},
            {"Maruti Suzuki", "WagonR", "HATCHBACK", "4"},
            {"Tata", "Tiago", "HATCHBACK", "4"},
            {"Toyota", "Innova Crysta", "SUV", "6"},
            {"Mahindra", "XUV700", "SUV", "6"},
            {"Honda", "City", "LUXURY", "4"}
    };

    @Override
    @Transactional
    public void run(String... args) {
        Integer existingUsers = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        if (existingUsers != null && existingUsers >= 100) {
            log.info("Database already contains {} users. Skipping bulk seed.", existingUsers);
            return;
        }

        long start = System.currentTimeMillis();
        log.info("Seeding realistic Mumbai Cab Booking dataset (2,000 users, 1,000 cabs, 10,000 rides)...");

        // 1. Ensure Roles Exist
        jdbcTemplate.update("INSERT INTO roles (name) VALUES ('ROLE_RIDER'), ('ROLE_DRIVER'), ('ROLE_ADMIN') ON CONFLICT (name) DO NOTHING");
        Long riderRoleId = jdbcTemplate.queryForObject("SELECT id FROM roles WHERE name = 'ROLE_RIDER'", Long.class);
        Long driverRoleId = jdbcTemplate.queryForObject("SELECT id FROM roles WHERE name = 'ROLE_DRIVER'", Long.class);

        Faker faker = new Faker(new Locale("en-IND"));
        Random random = new Random(42);
        String encodedPassword = passwordEncoder.encode("Password123!");
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());

        // 2. Seed 1,000 Riders + 1,000 Drivers (2,000 Users total)
        List<Object[]> userBatch = new ArrayList<>();
        for (int i = 1; i <= 2000; i++) {
            boolean isRider = i <= 1000;
            String username = (isRider ? "rider_" : "driver_") + i;
            String email = username + "@mumbai-cabs.in";
            userBatch.add(new Object[]{username, encodedPassword, email, faker.name().firstName(), faker.name().lastName(), now, now});
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO users (username, password, email, first_name, last_name, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                userBatch
        );

        List<Long> riderIds = jdbcTemplate.queryForList("SELECT id FROM users WHERE username LIKE 'rider_%' ORDER BY id", Long.class);
        List<Long> driverIds = jdbcTemplate.queryForList("SELECT id FROM users WHERE username LIKE 'driver_%' ORDER BY id", Long.class);

        // 3. Populate user_roles, riders, drivers, and cabs
        List<Object[]> roleBatch = new ArrayList<>();
        List<Object[]> riderBatch = new ArrayList<>();
        for (Long rId : riderIds) {
            roleBatch.add(new Object[]{rId, riderRoleId});
            riderBatch.add(new Object[]{rId});
        }
        jdbcTemplate.batchUpdate("INSERT INTO riders (user_id) VALUES (?) ON CONFLICT DO NOTHING", riderBatch);

        List<Object[]> driverBatch = new ArrayList<>();
        List<Object[]> cabBatch = new ArrayList<>();
        for (int i = 0; i < driverIds.size(); i++) {
            Long dId = driverIds.get(i);
            roleBatch.add(new Object[]{dId, driverRoleId});

            String[] hub = MUMBAI_HUBS[i % MUMBAI_HUBS.length];
            double lat = Double.parseDouble(hub[0]) + (random.nextDouble() - 0.5) * 0.02;
            double lon = Double.parseDouble(hub[1]) + (random.nextDouble() - 0.5) * 0.02;
            double rating = Math.round((3.8 + random.nextDouble() * 1.2) * 10.0) / 10.0;

            driverBatch.add(new Object[]{dId, "MH01-2024" + String.format("%06d", i + 1), rating, 15 + random.nextInt(200), lat, lon, hub[2], true});

            String[] car = CAB_MODELS[i % CAB_MODELS.length];
            String plate = String.format("MH-0%d-AB-%04d", (i % 4) + 1, 1000 + i);
            cabBatch.add(new Object[]{dId, plate, car[0], car[1], car[2], Integer.parseInt(car[3]), lat, lon, hub[2], true, now, now});
        }

        jdbcTemplate.batchUpdate("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?) ON CONFLICT DO NOTHING", roleBatch);
        jdbcTemplate.batchUpdate(
                "INSERT INTO drivers (user_id, license_number, rating, number_of_ratings, current_latitude, current_longitude, current_address, is_available) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                driverBatch
        );
        jdbcTemplate.batchUpdate(
                "INSERT INTO cabs (driver_id, license_plate, make, model, cab_type, capacity, cab_latitude, cab_longitude, cab_address, is_active, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                cabBatch
        );

        List<Long> cabIds = jdbcTemplate.queryForList("SELECT id FROM cabs ORDER BY id", Long.class);

        // 4. Seed 10,000 Historical Bookings
        List<Object[]> bookingBatch = new ArrayList<>();
        for (int i = 0; i < 10000; i++) {
            Long rId = riderIds.get(random.nextInt(riderIds.size()));
            int driverIdx = random.nextInt(driverIds.size());
            Long dId = driverIds.get(driverIdx);
            Long cId = cabIds.get(driverIdx);

            String[] pickup = MUMBAI_HUBS[random.nextInt(MUMBAI_HUBS.length)];
            String[] dropoff = MUMBAI_HUBS[(random.nextInt(MUMBAI_HUBS.length - 1) + 1) % MUMBAI_HUBS.length];
            boolean completed = random.nextInt(10) < 8; // 80% completed, 20% cancelled
            String status = completed ? "COMPLETED" : "CANCELLED";
            BigDecimal fare = BigDecimal.valueOf(120 + random.nextInt(950));
            Timestamp rideTime = Timestamp.valueOf(LocalDateTime.now().minusDays(random.nextInt(90)));

            bookingBatch.add(new Object[]{
                    rId, dId, cId,
                    Double.parseDouble(pickup[0]), Double.parseDouble(pickup[1]), pickup[2],
                    Double.parseDouble(dropoff[0]), Double.parseDouble(dropoff[1]), dropoff[2],
                    status, rideTime, Timestamp.valueOf(rideTime.toLocalDateTime().plusMinutes(25)),
                    fare, completed ? fare : null, rideTime, rideTime
            });
        }

        jdbcTemplate.batchUpdate(
                "INSERT INTO bookings (rider_id, driver_id, cab_id, pickup_latitude, pickup_longitude, pickup_address, dropoff_latitude, dropoff_longitude, dropoff_address, status, start_time, end_time, estimated_fare, actual_fare, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                bookingBatch
        );

        // 5. Seed Payments for all COMPLETED Bookings
        List<Object[]> completedRows = jdbcTemplate.query(
                "SELECT id, actual_fare, updated_at FROM bookings WHERE status = 'COMPLETED'",
                (rs, rowNum) -> new Object[]{
                        rs.getLong("id"),
                        rs.getBigDecimal("actual_fare"),
                        "INR",
                        "COMPLETED",
                        random.nextBoolean() ? "UPI" : "CARD",
                        "rider" + rs.getLong("id") + "@okicici",
                        UUID.randomUUID().toString(),
                        rs.getTimestamp("updated_at"),
                        rs.getTimestamp("updated_at"),
                        rs.getTimestamp("updated_at")
                }
        );

        jdbcTemplate.batchUpdate(
                "INSERT INTO payments (booking_id, amount, currency, status, payment_method, payer_id, transaction_id, payment_date, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                completedRows
        );

        long elapsed = System.currentTimeMillis() - start;
        log.info("Bulk seed complete in {} ms! Seeded 2,000 users, 1,000 cabs, 10,000 bookings, and {} payments.", elapsed, completedRows.size());
    }
}
