package com.tomatolive.api;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StatusController {
    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";
    private static final String STREAM = "dispatch:events";
    private static final long STALE_MS = 60_000;

    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final double radiusKm;
    private final int offerSeconds;

    public StatusController(
            JdbcTemplate db,
            StringRedisTemplate redis,
            @Value("${dispatch.radius-km}") double radiusKm,
            @Value("${dispatch.offer-seconds}") int offerSeconds) {
        this.db = db;
        this.redis = redis;
        this.radiusKm = radiusKm;
        this.offerSeconds = offerSeconds;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();

        boolean dbOk = false;
        long dbLatencyMs = -1;
        String dbError = null;
        long t0 = System.currentTimeMillis();
        try {
            db.queryForObject("SELECT 1", Integer.class);
            dbOk = true;
            dbLatencyMs = System.currentTimeMillis() - t0;
        } catch (Exception e) {
            dbError = e.getMessage();
        }

        boolean redisOk = false;
        long redisLatencyMs = -1;
        String redisError = null;
        Long streamLength = 0L;
        Long streamPending = 0L;
        Long streamLag = 0L;
        Long onlineRiders = 0L;
        long t1 = System.currentTimeMillis();
        try {
            var conn = redis.getConnectionFactory().getConnection();
            try {
                redisOk = "PONG".equalsIgnoreCase(conn.ping());
            } finally {
                conn.close();
            }
            redisLatencyMs = System.currentTimeMillis() - t1;

            long cutoff = System.currentTimeMillis() - STALE_MS;
            Long cnt = redis.opsForZSet().count(SEEN, cutoff, Double.POSITIVE_INFINITY);
            onlineRiders = cnt != null ? cnt : 0L;

            Long len = redis.opsForStream().size(STREAM);
            streamLength = len != null ? len : 0L;
            try {
                StreamInfo.XInfoGroups groups = redis.opsForStream().groups(STREAM);
                for (StreamInfo.XInfoGroup g : groups) {
                    if ("dispatchers".equals(g.groupName())) {
                        streamPending = g.pendingCount();
                        Object rawLag = g.getRaw().get("lag");
                        streamLag = rawLag instanceof Number n ? n.longValue() : 0L;
                    }
                }
            } catch (Exception ignored) {
                // Stream group may not exist yet
            }
        } catch (Exception e) {
            redisError = e.getMessage();
        }

        Map<String, Object> services = new LinkedHashMap<>();
        services.put("api", Map.of("ok", true));
        Map<String, Object> pg = new LinkedHashMap<>();
        pg.put("ok", dbOk);
        pg.put("latencyMs", dbLatencyMs);
        if (dbError != null) pg.put("error", dbError);
        services.put("postgres", pg);
        Map<String, Object> rd = new LinkedHashMap<>();
        rd.put("ok", redisOk);
        rd.put("latencyMs", redisLatencyMs);
        if (redisError != null) rd.put("error", redisError);
        services.put("redis", rd);

        Map<String, Object> counts = new LinkedHashMap<>();
        if (dbOk) {
            counts.put("ridersTotal", nvl(db.queryForObject("SELECT count(*) FROM riders", Integer.class)));
            counts.put("ridersOnline", onlineRiders);
            counts.put("capacityTotal", nvl(db.queryForObject("SELECT COALESCE(sum(capacity), 0) FROM riders", Integer.class)));
            counts.put("capacityReserved", nvl(db.queryForObject("SELECT COALESCE(sum(reserved), 0) FROM riders", Integer.class)));

            Map<String, Integer> ordersByStatus = new HashMap<>();
            db.queryForList("SELECT status, count(*)::int AS cnt FROM orders GROUP BY status")
                .forEach(r -> ordersByStatus.put((String) r.get("status"), ((Number) r.get("cnt")).intValue()));
            counts.put("ordersTotal", nvl(db.queryForObject("SELECT count(*) FROM orders", Integer.class)));
            counts.put("ordersPlaced", ordersByStatus.getOrDefault("PLACED", 0));
            counts.put("ordersReady", ordersByStatus.getOrDefault("READY", 0));
            counts.put("ordersWaiting", nvl(db.queryForObject(
                "SELECT count(*) FROM orders WHERE status = 'READY' AND rider_id IS NULL", Integer.class)));
            counts.put("ordersAssigned", nvl(db.queryForObject(
                "SELECT count(*) FROM orders WHERE rider_id IS NOT NULL", Integer.class)));

            Map<String, Integer> offersByStatus = new HashMap<>();
            db.queryForList("SELECT status, count(*)::int AS cnt FROM rider_offers GROUP BY status")
                .forEach(r -> offersByStatus.put((String) r.get("status"), ((Number) r.get("cnt")).intValue()));
            counts.put("offersPending", offersByStatus.getOrDefault("PENDING", 0));
            counts.put("offersAccepted", offersByStatus.getOrDefault("ACCEPTED", 0));
            counts.put("offersExpired", offersByStatus.getOrDefault("EXPIRED", 0));
            counts.put("offersRejected", offersByStatus.getOrDefault("REJECTED", 0));
            counts.put("offersCancelled", offersByStatus.getOrDefault("CANCELLED", 0));

            counts.put("outboxUnpublished", nvl(db.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class)));
            counts.put("outboxTotal", nvl(db.queryForObject("SELECT count(*) FROM outbox_events", Integer.class)));
        }

        Map<String, Object> stream = new LinkedHashMap<>();
        stream.put("name", STREAM);
        stream.put("length", streamLength);
        stream.put("pending", streamPending);
        stream.put("lag", streamLag);

        out.put("status", (dbOk && redisOk) ? "ok" : "degraded");
        out.put("timestamp", System.currentTimeMillis());
        out.put("config", Map.of("radiusKm", radiusKm, "offerSeconds", offerSeconds, "staleSeconds", STALE_MS / 1000));
        out.put("services", services);
        out.put("counts", counts);
        out.put("stream", stream);
        return out;
    }

    @GetMapping("/riders")
    public List<Map<String, Object>> listRiders() {
        long now = System.currentTimeMillis();
        long cutoff = now - STALE_MS;
        return db.queryForList("SELECT id, capacity, reserved FROM riders ORDER BY id").stream().map(row -> {
            Map<String, Object> m = new LinkedHashMap<>(row);
            String id = row.get("id").toString();
            try {
                Double seen = redis.opsForZSet().score(SEEN, id);
                boolean online = seen != null && seen > cutoff;
                m.put("online", online);
                m.put("lastSeenAgoMs", seen != null ? Math.max(0L, now - seen.longValue()) : null);
                var points = redis.opsForGeo().position(GEO, id);
                if (points != null && !points.isEmpty() && points.get(0) != null) {
                    m.put("lat", points.get(0).getY());
                    m.put("lng", points.get(0).getX());
                } else {
                    m.put("lat", null);
                    m.put("lng", null);
                }
            } catch (Exception e) {
                m.put("online", false);
                m.put("lastSeenAgoMs", null);
                m.put("lat", null);
                m.put("lng", null);
            }
            return m;
        }).toList();
    }

    @GetMapping("/orders")
    public List<Map<String, Object>> listOrders() {
        return db.queryForList(
            "SELECT o.id, o.status, o.rider_id, o.pickup_lat, o.pickup_lng, o.last_dispatch_at, " +
            "(SELECT f.status FROM rider_offers f WHERE f.order_id = o.id ORDER BY f.created_at DESC LIMIT 1) AS latest_offer_status, " +
            "(SELECT f.id FROM rider_offers f WHERE f.order_id = o.id AND f.status = 'PENDING' LIMIT 1) AS pending_offer_id " +
            "FROM orders o ORDER BY o.last_dispatch_at DESC NULLS LAST, o.id DESC LIMIT 100");
    }

    @GetMapping("/offers")
    public List<Map<String, Object>> listOffers() {
        return db.queryForList(
            "SELECT id, order_id, rider_id, status, created_at, expires_at, " +
            "GREATEST(0, EXTRACT(EPOCH FROM (expires_at - clock_timestamp())))::double precision AS seconds_remaining, " +
            "EXTRACT(EPOCH FROM (expires_at - created_at))::double precision AS total_seconds " +
            "FROM rider_offers ORDER BY created_at DESC LIMIT 100");
    }

    private static int nvl(Integer v) {
        return v != null ? v : 0;
    }
}
