package com.tomatolive.api;

import com.tomatolive.common.ConflictException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/orders")
public class OrderController {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public OrderController(JdbcTemplate db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    public record CreateOrderRequest(double pickupLat, double pickupLng) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody CreateOrderRequest req) {
        if (!(Math.abs(req.pickupLat()) <= 85.05112878 && Math.abs(req.pickupLng()) <= 180)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid coordinates");
        }
        UUID id = UUID.randomUUID();
        db.update(
            "INSERT INTO orders (id, status, pickup_lat, pickup_lng) VALUES (?, 'PLACED', ?, ?)",
            id, req.pickupLat(), req.pickupLng());
        return Map.of(
            "id", id,
            "status", "PLACED",
            "pickupLat", req.pickupLat(),
            "pickupLng", req.pickupLng());
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        var rows = db.queryForList(
            "SELECT id, status, rider_id, pickup_lat, pickup_lng, last_dispatch_at FROM orders WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
        return rows.get(0);
    }

    @PostMapping("/{id}/ready")
    public Map<String, Object> markReady(@PathVariable UUID id) {
        return tx.execute(s -> {
            var rows = db.queryForList("SELECT status FROM orders WHERE id = ? FOR UPDATE", String.class, id);
            if (rows.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
            }
            String current = rows.get(0);
            if ("READY".equals(current)) {
                return Map.of("id", id, "status", "READY");
            }
            if (!"PLACED".equals(current) && !"ACCEPTED".equals(current)) {
                throw new ConflictException("Order cannot transition from " + current + " to READY");
            }
            db.update("UPDATE orders SET status = 'READY' WHERE id = ?", id);
            db.update("INSERT INTO outbox_events (order_id) VALUES (?)", id);
            return Map.of("id", id, "status", "READY");
        });
    }
}
