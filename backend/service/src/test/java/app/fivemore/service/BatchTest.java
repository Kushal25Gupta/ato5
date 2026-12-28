package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "ato5.batch", matches = "true")
class BatchTest {
  private static final class InterruptedWorker extends RuntimeException {}

  private static final class ConnectionGate extends DelegatingDataSource {
    boolean offline;

    ConnectionGate(PostgreSQLContainer db) {
      super(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
    }

    @Override
    public Connection getConnection() throws SQLException {
      if (offline) throw new SQLException("Injected unavailable connection");
      return super.getConnection();
    }
  }

  @Test
  void leasesAndRetries() throws Exception {
    try (var db = new PostgreSQLContainer("postgres:17-alpine")) {
      db.start();
      new SnapshotStore(db.getJdbcUrl(), db.getUsername(), db.getPassword());
      var gate = new ConnectionGate(db);
      var sql = new JdbcTemplate(gate);
      var store = new BatchStore(sql);
      var keys = List.of("first", "second");
      assertThrows(
          org.springframework.dao.DataAccessException.class,
          () -> store.submit("local", "bad", "rev", List.of("x", "x")));
      assertTrue(store.pending().isEmpty());
      UUID run = store.submit("local", "key", "rev", keys);
      assertEquals(run, store.submit("local", "key", "rev", keys));
      assertThrows(BatchStore.Conflict.class, () -> store.submit("local", "key", "changed", keys));
      assertNull(store.progress("another", run));
      assertEquals(2, store.pending().size());
      var task = store.pending().getFirst();
      var next = store.pending().getLast();
      var result = new BatchWork.Result("test", 120, 0, 60, 115);
      long old = store.claim(task);
      assertEquals(-1, store.claim(task));
      gate.offline = true;
      assertThrows(
          org.springframework.dao.DataAccessException.class,
          () -> store.complete(task, old, result));
      gate.offline = false;
      assertEquals(0, store.progress("local", run).completed());
      sql.update(
          "UPDATE batch_chunk SET lease_until=now()-interval '1 second' WHERE run_id=? AND part=?",
          run,
          task.key());
      long fresh = store.claim(task);
      assertEquals(old + 1, fresh);
      assertFalse(store.complete(task, old, result));
      assertTrue(store.complete(task, fresh, result));
      assertFalse(store.complete(task, fresh, result));
      assertEquals(0, store.claim(task));
      for (int i = 1; i <= 3; i++) {
        assertEquals(i, store.claim(next));
        store.fail(next, i);
      }
      assertEquals(0, store.claim(next));
      var p = store.progress("local", run);
      assertEquals("INCOMPLETE", p.state());
      assertEquals(4, p.errors());
      assertEquals(120, p.solved());
      assertEquals(1, p.failed());
      System.out.println("BATCH injected JDBC outage, stale generation and retry exhaustion: " + p);
    }
  }

  @Test
  void kafkaRecoveryAndTiming() throws Exception {
    var work = new BatchWork(Path.of(System.getProperty("ato5.input", "../../.local-data")));
    var expected = work.keys().stream().collect(Collectors.toMap(k -> k, work::compute));
    System.out.println("BATCH digest=" + work.digest() + " results=" + expected);
    try (var db = new PostgreSQLContainer("postgres:17-alpine");
        var kafka = new ConfluentKafkaContainer("confluentinc/cp-kafka:7.5.0")) {
      db.start();
      kafka.start();
      var store = new SnapshotStore(db.getJdbcUrl(), db.getUsername(), db.getPassword()).batches();
      try (var broker = new BatchBroker(store, kafka.getBootstrapServers())) {
        broker.ensureTopic();
        var run = store.submit("local", "crash", work.digest(), work.keys());
        assertEquals(expected.size(), broker.publish());
        long before = broker.lag();
        assertEquals(expected.size(), before);
        try (var worker = broker.worker(work)) {
          assertThrows(
              InterruptedWorker.class,
              () ->
                  worker.step(
                      Duration.ofSeconds(30),
                      () -> {
                        throw new InterruptedWorker();
                      }));
        }
        assertEquals(1, store.progress("local", run).completed());
        assertEquals(before, broker.lag());
        long restart = System.nanoTime();
        try (var worker = broker.worker(work)) {
          int remaining = expected.size();
          while (remaining > 0) {
            remaining -= worker.step(Duration.ofSeconds(2), () -> {});
            if (elapsed(restart) > 120000) fail("Restart timed out");
          }
        }
        long recovery = elapsed(restart);
        long after = broker.lag();
        assertEquals(0, after);
        verify(store.progress("local", run), expected);
        System.out.println(
            "BATCH lag="
                + before
                + "->"
                + after
                + " recoveryMs="
                + recovery
                + " committed="
                + expected.size());
        var times = new ArrayList<Long>();
        try (var pool = Executors.newFixedThreadPool(2);
            var left = broker.worker(work);
            var right = broker.worker(work)) {
          for (int trial = 0; trial < 6; trial++) {
            long start = System.nanoTime();
            var id = store.submit("local", "bench-" + trial, work.digest(), work.keys());
            assertEquals(expected.size(), broker.publish());
            var count = new AtomicInteger();
            var stop = new AtomicBoolean();
            var workers =
                List.of(left, right).stream()
                    .map(w ->
                        pool.submit(() -> {
                          while (!stop.get()
                              && count.get() < expected.size()
                              && elapsed(start) < 120000) {
                            count.addAndGet(w.step(Duration.ofMillis(50), () -> {}));
                          }
                          return null;
                        }))
                    .toList();
            try {
              for (var f : workers) f.get(130, TimeUnit.SECONDS);
            } finally {
              stop.set(true);
            }
            var stats = store.progress("local", id);
            long duration = elapsed(start);
            verify(stats, expected);
            assertEquals(0, broker.lag());
            System.out.println(
                "BATCH trial="
                    + trial
                    + " ms="
                    + duration
                    + " solved="
                    + stats.solved()
                    + " free="
                    + stats.free()
                    + " comparable="
                    + stats.comparable()
                    + " peakMiB="
                    + stats.peakMiB());
            if (trial > 0) times.add(duration);
          }
        }
        System.out.println(
            "BATCH brokerMs="
                + times
                + " lagBefore="
                + before
                + " lagAfter="
                + after
                + " recoveryMs="
                + recovery
                + " peakMiB="
                + BatchStore.peakMiB());
      }
    }
  }

  static long elapsed(long start) {
    return (System.nanoTime() - start) / 1_000_000;
  }

  static void verify(BatchStore.Progress p, Map<String, BatchWork.Result> expected) {
    assertEquals("SUCCEEDED", p.state());
    assertEquals(expected.size(), p.completed());
    assertEquals(0, p.errors());
    assertEquals(expected.values().stream().mapToInt(BatchWork.Result::solved).sum(), p.solved());
    assertEquals(
        expected.values().stream().mapToInt(BatchWork.Result::unresolved).sum(), p.unresolved());
    assertEquals(expected.values().stream().mapToInt(BatchWork.Result::free).sum(), p.free());
    assertEquals(
        expected.values().stream().mapToInt(BatchWork.Result::comparable).sum(), p.comparable());
    for (var c : p.chunks()) {
      assertEquals(1, c.attempt());
      assertEquals(expected.get(c.key()).digest(), c.digest());
    }
  }
}
