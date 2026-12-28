package app.fivemore.service;

import static app.fivemore.service.ReplayDelivery.Role.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

class ReplayDeliveryTest {
  @Test
  @EnabledIfSystemProperty(named = "ato5.kafka", matches = "true")
  void duplicatePublicationAndRestartBeforeOffsetCommit() throws Exception {
    try (var db = new PostgreSQLContainer("postgres:17-alpine");
        var kafka = new ConfluentKafkaContainer("confluentinc/cp-kafka:7.5.0")) {
      db.start();
      kafka.start();
      var archive =
          new SnapshotStore(db.getJdbcUrl(), db.getUsername(), db.getPassword()).archive();
      var sql =
          new JdbcTemplate(
              new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
      var worker = new ReplayDelivery(sql, kafka.getBootstrapServers());
      byte[] bytes =
          """
          {"date":"2026-12-23","scheduleHash":"%s","evidenceHash":"%s","rides":[
           {"trip":"T","dep":25800,"arr":27000,"actualDep":25810,"actualArr":27001,"status":"OBSERVED"}]}
          """
              .formatted("a".repeat(64), "b".repeat(64))
              .getBytes(StandardCharsets.UTF_8);
      String revision = archive.stage(bytes);
      assertEquals(revision, archive.stage(bytes));
      assertEquals(1, worker.relay());
      // Simulate the DB state left by a crash after the broker ACK but before publication marking.
      sql.update("UPDATE replay_outbox SET published_at=NULL WHERE revision=?", revision);
      assertEquals(1, worker.relay());
      assertEquals(0, worker.relay());
      try (var first = worker.open(PROJECTION)) {
        var record = first.poll(Duration.ofSeconds(30)).iterator().next();
        worker.apply(PROJECTION, record.key(), record.value());
        // Exit after a durable effect, without Kafka offset commit.
      }
      assertEquals(0, sql.queryForObject("SELECT count(*) FROM replay_audit", Integer.class));
      assertEquals(2, worker.consume(AUDIT));
      assertEquals(2, worker.consume(PROJECTION));
      assertEquals(0, worker.consume(PROJECTION));
      assertEquals(
          revision,
          sql.queryForObject("SELECT revision FROM replay_audit WHERE verified", String.class));
      assertEquals(
          revision,
          sql.queryForObject(
              "SELECT revision FROM replay_projection WHERE counts->>'OBSERVED'='1' AND"
                  + " jsonb_array_length(samples)=120",
              String.class));
      assertNull(archive.selected());
    }
  }
}
