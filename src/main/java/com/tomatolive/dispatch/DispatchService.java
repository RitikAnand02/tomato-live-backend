package com.tomatolive.dispatch;

import com.tomatolive.common.ConflictException;
import com.tomatolive.location.LocationService;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Every transaction here locks in the same order: order row first, then rider row. */
@Service
public class DispatchService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final LocationService locations;
    private final double radiusKm;
    private final int offerSeconds;

    public DispatchService(JdbcTemplate db, TransactionTemplate tx, LocationService locations,
                           @Value("${dispatch.radius-km}") double radiusKm,
                           @Value("${dispatch.offer-seconds}") int offerSeconds) {
        this.db = db;
        this.tx = tx;
        this.locations = locations;
        this.radiusKm = radiusKm;
        this.offerSeconds = offerSeconds;
    }

    /** Idempotent: safe to call repeatedly and from several workers. */
    public void dispatch(UUID orderId) {
        var pickup = db.queryForList("SELECT pickup_lat, pickup_lng FROM orders WHERE id = ?", orderId);
        if (pickup.isEmpty()) return;
        // Redis is queried before the transaction, so no row lock is held during the call.
        List<UUID> candidates = locations.nearby((Double) pickup.get(0).get("pickup_lat"),
            (Double) pickup.get(0).get("pickup_lng"), radiusKm);

        tx.executeWithoutResult(s -> {
            if (!lockOrderAwaitingRider(orderId)) return;
            db.update("UPDATE orders SET last_dispatch_at = clock_timestamp() WHERE id = ?", orderId);
            if (count("SELECT count(*) FROM rider_offers WHERE order_id = ? AND status = 'PENDING'", orderId) > 0) return;
            for (UUID rider : candidates) {
                if (count("SELECT count(*) FROM rider_offers WHERE order_id = ? AND rider_id = ?", orderId, rider) > 0) continue;
                // Conditional update: check and reservation happen atomically under the rider's row lock.
                if (db.update("UPDATE riders SET reserved = reserved + 1 WHERE id = ? AND reserved < capacity", rider) == 0) continue;
                db.update("INSERT INTO rider_offers (id, order_id, rider_id, status, expires_at) " +
                    "VALUES (?, ?, ?, 'PENDING', clock_timestamp() + make_interval(secs => ?))",
                    UUID.randomUUID(), orderId, rider, offerSeconds);
                return;
            }
        });
    }

    public void accept(UUID riderId, UUID offerId) {
        tx.executeWithoutResult(s -> {
            var found = db.queryForList("SELECT order_id FROM rider_offers WHERE id = ? AND rider_id = ?",
                UUID.class, offerId, riderId);
            if (found.isEmpty()) throw new ConflictException("Offer not available");
            UUID orderId = found.get(0);
            boolean awaiting = lockOrderAwaitingRider(orderId);
            String status = db.queryForObject("SELECT status FROM rider_offers WHERE id = ?", String.class, offerId);
            if ("ACCEPTED".equals(status)) return; // retry by the winning rider
            // clock_timestamp(), not now(): now() is frozen at transaction start, before any lock wait.
            if (!awaiting || db.update("UPDATE rider_offers SET status = 'ACCEPTED' " +
                    "WHERE id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()", offerId) == 0) {
                throw new ConflictException("Offer expired or no longer available");
            }
            // The reservation becomes the delivery, so 'reserved' is unchanged.
            db.update("UPDATE orders SET rider_id = ? WHERE id = ?", riderId, orderId);
        });
    }

    /** Returns true if this call expired the offer and released its reservation. */
    public boolean expire(UUID offerId, UUID orderId) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            db.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", orderId);
            var riders = db.queryForList("UPDATE rider_offers SET status = 'EXPIRED' " +
                "WHERE id = ? AND status = 'PENDING' AND expires_at <= clock_timestamp() RETURNING rider_id",
                UUID.class, offerId);
            if (riders.isEmpty()) return false;
            db.update("UPDATE riders SET reserved = reserved - 1 WHERE id = ?", riders.get(0));
            return true;
        }));
    }

    private boolean lockOrderAwaitingRider(UUID orderId) {
        return !db.queryForList("SELECT id FROM orders WHERE id = ? AND status = 'READY' " +
            "AND rider_id IS NULL FOR UPDATE", orderId).isEmpty();
    }

    private int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }
}
