package app.fivemore.service;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class Health {
  private final SimulationApi api;

  Health(SimulationApi api) {
    this.api = api;
  }

  @GetMapping("/health/live")
  Map<String, String> live() {
    return Map.of("status", "UP");
  }

  // The serving path only needs in-memory snapshots, never a database connection.
  @GetMapping("/health/ready")
  ResponseEntity<Map<String, String>> ready() {
    if (System.getenv("ATO5_DB_URL") != null && api.cities().size() == 1)
      return ResponseEntity.status(503).body(Map.of("status", "NO_TIMETABLE"));
    return ResponseEntity.ok(Map.of("status", "READY"));
  }
}
