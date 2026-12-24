package com.tomatolive.dispatch;

import jakarta.annotation.PostConstruct;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DispatchWorker {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final String STREAM = "dispatch:events";
    private static final String GROUP = "dispatchers";

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final StringRedisTemplate redis;
    private final DispatchService service;
    private final String consumer = UUID.randomUUID().toString();

    public DispatchWorker(JdbcTemplate db, TransactionTemplate tx, StringRedisTemplate redis, DispatchService service) {
        this.db = db;
        this.tx = tx;
        this.redis = redis;
        this.service = service;
    }

    @PostConstruct
    void createGroup() {
        try {
            redis.opsForStream().createGroup(STREAM, ReadOffset.from("0"), GROUP);
        } catch (Exception e) {
            if (!String.valueOf(e.getCause()).contains("BUSYGROUP")) throw e;
        }
    }

    /** Outbox relay. At-least-once delivery; dispatch() tolerates duplicates. */
    @Scheduled(fixedDelay = 200)
    void publish() {
        tx.executeWithoutResult(s -> db.queryForList(
            "SELECT id, order_id FROM outbox_events WHERE published_at IS NULL ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED")
            .forEach(row -> {
                redis.opsForStream().add(STREAM, Map.of("orderId", row.get("order_id").toString()));
                db.update("UPDATE outbox_events SET published_at = clock_timestamp() WHERE id = ?", row.get("id"));
            }));
    }

    @Scheduled(fixedDelay = 100)
    void consume() {
        var records = redis.opsForStream().read(Consumer.from(GROUP, consumer),
            StreamReadOptions.empty().count(50), StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
        if (records == null) return;
        for (var record : records) {
            try {
                service.dispatch(UUID.fromString((String) record.getValue().get("orderId")));
                redis.opsForStream().acknowledge(STREAM, GROUP, record.getId());
            } catch (Exception e) {
                log.warn("Dispatch failed, the database sweep will retry", e);
            }
        }
    }

    @Scheduled(fixedDelay = 500)
    void expireOffers() {
        db.queryForList("SELECT id, order_id FROM rider_offers WHERE status = 'PENDING' " +
            "AND expires_at <= clock_timestamp() LIMIT 200").forEach(row -> {
                UUID orderId = (UUID) row.get("order_id");
                if (service.expire((UUID) row.get("id"), orderId)) service.dispatch(orderId);
            });
    }

    /** Recovery: lost events, crashed workers, and orders that had no eligible rider. */
    @Scheduled(fixedDelay = 2000)
    void sweepWaitingOrders() {
        db.queryForList("SELECT id FROM orders o WHERE status = 'READY' AND rider_id IS NULL AND NOT EXISTS " +
            "(SELECT 1 FROM rider_offers f WHERE f.order_id = o.id AND f.status = 'PENDING') " +
            "ORDER BY last_dispatch_at NULLS FIRST LIMIT 200", UUID.class).forEach(service::dispatch);
    }
}
