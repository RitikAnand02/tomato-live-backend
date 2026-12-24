package com.tomatolive.api;

import com.tomatolive.location.LocationService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/riders")
public class RiderController {
    private final JdbcTemplate db;
    private final LocationService locations;

    public RiderController(JdbcTemplate db, LocationService locations) {
        this.db = db;
        this.locations = locations;
    }

    public record CreateRiderRequest(Integer capacity) {}
    public record LocationRequest(double lat, double lng) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody(required = false) CreateRiderRequest body) {
        int cap = (body != null && body.capacity() != null) ? body.capacity() : 1;
        if (cap <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "capacity must be > 0");
        }
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO riders (id, capacity) VALUES (?, ?)", id, cap);
        return Map.of("id", id, "capacity", cap, "reserved", 0);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        var rows = db.queryForList("SELECT id, capacity, reserved FROM riders WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found");
        }
        return rows.get(0);
    }

    @PutMapping("/{id}/location")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateLocation(@PathVariable UUID id, @RequestBody LocationRequest req) {
        Integer exists = db.queryForObject("SELECT count(*) FROM riders WHERE id = ?", Integer.class, id);
        if (exists == null || exists == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider not found");
        }
        try {
            locations.update(id, req.lat(), req.lng());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/{id}/offers")
    public List<Map<String, Object>> listOffers(@PathVariable UUID id) {
        return db.queryForList(
            "SELECT id, order_id, rider_id, status, created_at, expires_at " +
            "FROM rider_offers WHERE rider_id = ? ORDER BY created_at DESC", id);
    }
}
