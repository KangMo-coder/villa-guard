package com.villaguard.smoke;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    private final JdbcTemplate jdbc;

    public HealthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("time", OffsetDateTime.now().toString());
        try {
            Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
            body.put("db", Integer.valueOf(1).equals(one) ? "UP" : "DOWN");
            body.put("db_version", jdbc.queryForObject("SELECT VERSION()", String.class));
            body.put("db_time", jdbc.queryForObject("SELECT NOW()", String.class));
            body.put("db_time_zone", jdbc.queryForObject("SELECT @@session.time_zone", String.class));
            return ResponseEntity.ok(body);
        } catch (Exception e) {
            body.put("status", "DOWN");
            body.put("db", "DOWN");
            body.put("db_error", e.getClass().getSimpleName());
            return ResponseEntity.status(503).body(body);
        }
    }
}
