package com.tomatolive.location;

import java.util.List;
import java.util.UUID;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class LocationService {
    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";
    private static final long STALE_MS = 60_000;

    // Lua keeps position and last-seen consistent with each other and with the eviction below.
    private static final DefaultRedisScript<Long> PING = new DefaultRedisScript<>(
        "redis.call('GEOADD', KEYS[1], ARGV[1], ARGV[2], ARGV[3]) " +
        "redis.call('ZADD', KEYS[2], ARGV[4], ARGV[3]) return 1", Long.class);
    private static final DefaultRedisScript<Long> EVICT = new DefaultRedisScript<>(
        "local s = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1], 'LIMIT', 0, 500) " +
        "for _, id in ipairs(s) do redis.call('ZREM', KEYS[1], id) redis.call('ZREM', KEYS[2], id) end " +
        "return #s", Long.class);

    private final StringRedisTemplate redis;

    public LocationService(StringRedisTemplate redis) { this.redis = redis; }

    public void update(UUID riderId, double lat, double lng) {
        // Redis GEO only accepts latitudes within +/-85.05112878.
        if (!(Math.abs(lat) <= 85.05112878 && Math.abs(lng) <= 180)) {
            throw new IllegalArgumentException("Invalid coordinates");
        }
        redis.execute(PING, List.of(GEO, SEEN), String.valueOf(lng), String.valueOf(lat),
            riderId.toString(), String.valueOf(System.currentTimeMillis()));
    }

    /** Online riders within the radius, nearest first. */
    public List<UUID> nearby(double lat, double lng, double radiusKm) {
        var results = redis.opsForGeo().search(GEO, GeoReference.fromCoordinate(lng, lat),
            new Distance(radiusKm, Metrics.KILOMETERS),
            GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(200));
        if (results == null) return List.of();
        long cutoff = System.currentTimeMillis() - STALE_MS;
        return results.getContent().stream()
            .map(r -> r.getContent().getName())
            .filter(id -> {
                Double seen = redis.opsForZSet().score(SEEN, id);
                return seen != null && seen > cutoff;
            })
            .map(UUID::fromString)
            .toList();
    }

    @Scheduled(fixedDelay = 5000)
    void evictStale() {
        redis.execute(EVICT, List.of(GEO, SEEN), String.valueOf(System.currentTimeMillis() - STALE_MS));
    }
}
