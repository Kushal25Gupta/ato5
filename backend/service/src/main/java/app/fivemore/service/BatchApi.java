package app.fivemore.service;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Single local operator. No user-supplied feeds, routes, dates or workload sizes. */
@RestController
@RequestMapping("/v1/runs")
final class BatchApi {
  private final String token;
  private final BatchStore store;
  private final BatchWork work;

  record Input(String workload) {}

  @org.springframework.beans.factory.annotation.Autowired
  BatchApi(
      @Value("${ato5.batch.token:}") String token,
      @Value("${ato5.data:.local-data}") String directory)
      throws Exception {
    this.token = token;
    if (token.length() < 32) {
      store = null;
      work = null;
      return;
    }
    store =
        java.util.Objects.requireNonNull(SnapshotStore.configured(), "Batch mode needs ATO5_DB_URL")
            .batches();
    work = new BatchWork(java.nio.file.Path.of(directory));
  }

  BatchApi(String token, BatchStore store, BatchWork work) {
    this.token = token;
    this.store = store;
    this.work = work;
  }

  private boolean authorized(HttpServletRequest request) {
    var remote = request.getRemoteAddr();
    var header = request.getHeader("Authorization");
    return store != null
        && ("127.0.0.1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote) || "::1".equals(remote))
        && header != null
        && MessageDigest.isEqual(
            ("Bearer " + token).getBytes(StandardCharsets.UTF_8),
            header.getBytes(StandardCharsets.UTF_8));
  }

  private ResponseEntity<?> error(int code, String reason, String message) {
    return ResponseEntity.status(code)
        .body(Map.of("reason", reason, "message", message, "requestId", UUID.randomUUID()));
  }

  @PostMapping
  ResponseEntity<?> submit(HttpServletRequest req, @RequestBody Input input) {
    if (!authorized(req)) return error(403, "LOCAL_ONLY", "Use an enabled local batch operator.");
    String key = req.getHeader("Idempotency-Key");
    if (key == null || !key.matches("[A-Za-z0-9._-]{1,80}"))
      return error(400, "KEY", "Provide a short Idempotency-Key.");
    if (!"nyc-week-v1".equals(input.workload)) return error(422, "WORKLOAD", "Choose nyc-week-v1.");
    try {
      var id = store.submit("local", key, work.digest(), work.keys());
      return ResponseEntity.accepted()
          .location(URI.create("/v1/runs/" + id))
          .body(Map.of("id", id, "digest", work.digest()));
    } catch (BatchStore.Conflict e) {
      return error(409, "CONFLICT", "Use a new key for a changed snapshot.");
    } catch (BatchStore.Full e) {
      return error(429, "FULL", "Finish pending runs before submitting more.");
    }
  }

  @GetMapping("/{id}")
  ResponseEntity<?> get(HttpServletRequest req, @PathVariable("id") UUID id) {
    if (!authorized(req)) return error(403, "LOCAL_ONLY", "Use an enabled local batch operator.");
    var progress = store.progress("local", id);
    return progress == null ? error(404, "RUN", "Unknown run.") : ResponseEntity.ok(progress);
  }

  @ExceptionHandler({
    DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  ResponseEntity<?> unavailable() {
    return error(503, "DATABASE", "Retry with the same key after database recovery.");
  }
}
