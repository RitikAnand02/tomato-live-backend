package com.tomatolive.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import com.tomatolive.common.ConflictException;
import com.tomatolive.location.LocationService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Needs a real PostgreSQL and Redis. Point DATABASE_URL at a throwaway test database. */
@SpringBootTest
class DispatchConcurrencyTest {
    @Autowired DispatchService service;
    @Autowired LocationService locations;
    @Autowired JdbcTemplate db;

    double lat, lng;
    UUID rider;

    @BeforeEach
    void setUp() {
        db.execute("TRUNCATE outbox_events, rider_offers, orders, riders");
        lat = ThreadLocalRandom.current().nextDouble(-60, 60);
        lng = ThreadLocalRandom.current().nextDouble(-170, 170);
        rider = UUID.randomUUID();
        db.update("INSERT INTO riders (id, capacity) VALUES (?, 2)", rider);
        locations.update(rider, lat, lng);
    }

    private UUID readyOrder() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO orders (id, status, pickup_lat, pickup_lng) VALUES (?, 'READY', ?, ?)", id, lat, lng);
        return id;
    }

    @Test
    void capacityHoldsUnderConcurrentDispatch() throws Exception {
        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < 20; i++) orders.add(readyOrder());
        try (var pool = Executors.newFixedThreadPool(10)) {
            var futures = orders.stream().map(o -> pool.submit(() -> service.dispatch(o))).toList();
            for (var f : futures) f.get();
        }
        assertEquals(2, db.queryForObject("SELECT reserved FROM riders WHERE id = ?", Integer.class, rider));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM rider_offers WHERE status = 'PENDING'", Integer.class));
    }

    @Test
    void expiredOfferCannotBeAccepted() {
        UUID order = readyOrder();
        service.dispatch(order);
        UUID offer = db.queryForObject("SELECT id FROM rider_offers WHERE order_id = ?", UUID.class, order);
        db.update("UPDATE rider_offers SET expires_at = clock_timestamp() - interval '1 second' WHERE id = ?", offer);
        assertThrows(ConflictException.class, () -> service.accept(rider, offer));
        assertNull(db.queryForObject("SELECT rider_id FROM orders WHERE id = ?", UUID.class, order));
    }

    @Test
    void onlyTheOfferedRiderCanAccept() {
        UUID order = readyOrder();
        service.dispatch(order);
        UUID offer = db.queryForObject("SELECT id FROM rider_offers WHERE order_id = ?", UUID.class, order);
        assertThrows(ConflictException.class, () -> service.accept(UUID.randomUUID(), offer));
        service.accept(rider, offer);
        assertEquals(rider, db.queryForObject("SELECT rider_id FROM orders WHERE id = ?", UUID.class, order));
    }
}
