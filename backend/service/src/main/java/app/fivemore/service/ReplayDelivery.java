package app.fivemore.service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/** Offline replay only. No publication of evidence bytes or changes to the active pointer. */
final class ReplayDelivery {
  private static final String TOPIC = "fmm.feed-snapshot.v1";
  private static final String SOURCE = "swiss:daily-replay";
  private static final JsonMapper JSON = JsonMapper.shared();
  private final JdbcTemplate sql;
  private final String bootstrap;

  enum Role {
    PROJECTION,
    AUDIT
  }

  record Event(
      int version,
      String source,
      String revision,
      String receivedAt,
      String serviceDay,
      String scheduleHash) {}

  ReplayDelivery(JdbcTemplate sql, String bootstrap) {
    this.sql = sql;
    this.bootstrap = bootstrap;
  }

  static void command(String[] args) throws Exception {
    if (args.length != 2 || !List.of("relay", "projection", "audit").contains(args[1]))
      throw new IllegalArgumentException("delivery relay | projection | audit");
    var bootstrap =
        Objects.requireNonNull(System.getenv("ATO5_KAFKA_BOOTSTRAP"), "Set ATO5_KAFKA_BOOTSTRAP");
    if (!bootstrap.matches("(localhost|127\\.0\\.0\\.1):[0-9]{1,5}"))
      throw new IllegalArgumentException("Expected loopback Kafka host:port");
    var db =
        new DriverManagerDataSource(
            Objects.requireNonNull(System.getenv("ATO5_DB_URL"), "Set ATO5_DB_URL"),
            System.getenv("ATO5_DB_USER"),
            System.getenv("ATO5_DB_PASSWORD"));
    Flyway.configure().dataSource(db).load().migrate();
    var worker = new ReplayDelivery(new JdbcTemplate(db), bootstrap);
    int records =
        switch (args[1]) {
          case "relay" -> worker.relay();
          case "projection" -> worker.consume(Role.PROJECTION);
          default -> worker.consume(Role.AUDIT);
        };
    System.out.println(args[1] + " records: " + records);
  }

  int relay() throws Exception {
    var events =
        sql.query(
            """
            SELECT revision, received_at, service_day, schedule_hash
            FROM replay_outbox JOIN replay_evidence USING (revision)
            WHERE published_at IS NULL ORDER BY received_at, revision LIMIT 100
            """,
            (r, i) ->
                new Event(
                    1,
                    SOURCE,
                    r.getString(1),
                    r.getTimestamp(2).toInstant().toString(),
                    r.getString(3),
                    r.getString(4)));
    if (events.isEmpty()) return 0;
    try (var producer =
        new KafkaProducer<>(
            Map.<String, Object>of(
                "bootstrap.servers",
                bootstrap,
                "acks",
                "all",
                "enable.idempotence",
                true,
                "max.block.ms",
                15000,
                "delivery.timeout.ms",
                30000,
                "request.timeout.ms",
                10000),
            new StringSerializer(),
            new StringSerializer())) {
      for (var event : events) {
        producer.send(new ProducerRecord<>(TOPIC, SOURCE, JSON.writeValueAsString(event))).get();
        // A crash here permits a duplicate; never mark an unacknowledged event published.
        sql.update(
            "UPDATE replay_outbox SET published_at=clock_timestamp() WHERE revision=? AND"
                + " published_at IS NULL",
            event.revision());
      }
    }
    return events.size();
  }

  KafkaConsumer<String, String> open(Role role) {
    var consumer =
        new KafkaConsumer<>(
            Map.<String, Object>of(
                "bootstrap.servers",
                bootstrap,
                "group.id",
                "fmm.replay.v1." + role.name(),
                "enable.auto.commit",
                false,
                "auto.offset.reset",
                "earliest",
                "max.poll.records",
                1),
            new StringDeserializer(),
            new StringDeserializer());
    consumer.subscribe(List.of(TOPIC));
    return consumer;
  }

  int consume(Role role) {
    try (var consumer = open(role)) {
      int n = 0;
      long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
      while (n < 100) {
        var records = consumer.poll(Duration.ofMillis(500));
        for (var record : records) {
          apply(role, record.key(), record.value());
          consumer
              .commitSync(); // max.poll.records=1; failure closes without committing later offsets
          n++;
        }
        if (records.isEmpty() && !consumer.assignment().isEmpty()) {
          var ends = consumer.endOffsets(consumer.assignment());
          if (ends.entrySet().stream().allMatch(e -> consumer.position(e.getKey()) >= e.getValue()))
            break;
        }
        if (System.nanoTime() >= deadline)
          throw new IllegalStateException("Consumer timed out; retry delivery");
      }
      return n;
    }
  }

  void apply(Role role, String key, String value) {
    var event = JSON.readValue(value, Event.class);
    if (!SOURCE.equals(key)
        || !SOURCE.equals(event.source())
        || event.version() != 1
        || !event.revision().matches("[a-f0-9]{64}"))
      throw new IllegalArgumentException("Unexpected replay event");
    var payload =
        sql.queryForObject(
            "SELECT payload FROM replay_evidence WHERE revision=?", byte[].class, event.revision());
    var digest = ReplayArchive.digest(payload);
    if (role == Role.AUDIT) {
      sql.update(
          "INSERT INTO replay_audit(revision,computed_digest) VALUES(?,?) ON CONFLICT DO NOTHING",
          event.revision(),
          digest);
    } else {
      if (!digest.equals(event.revision())) throw new IllegalStateException("Corrupt evidence");
      var report = ReplayStudy.parse(payload);
      sql.update(
          "INSERT INTO replay_projection(revision,counts,samples) VALUES(?,?::jsonb,?::jsonb) ON"
              + " CONFLICT DO NOTHING",
          event.revision(),
          JSON.writeValueAsString(report.counts()),
          JSON.writeValueAsString(report.samples()));
    }
  }
}
