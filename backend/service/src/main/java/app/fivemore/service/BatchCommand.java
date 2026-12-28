package app.fivemore.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Operator commands for a dedicated local development topic and database. */
final class BatchCommand {
  static void run(String[] args) throws Exception {
    if (args.length < 2 || args.length > 3)
      throw new IllegalArgumentException(
          "batch benchmark|long-island|submit|submit-week|status|relay|worker|worker-week|lag"
              + " [argument]");
    Path directory = Path.of(System.getenv().getOrDefault("ATO5_DATA", ".local-data"));
    if (args[1].equals("benchmark")) {
      BatchWork.benchmark(directory);
      return;
    }
    if (args[1].equals("long-island")) {
      BatchWork.longIslandDiscovery(directory);
      return;
    }
    var store = Objects.requireNonNull(SnapshotStore.configured(), "Set ATO5_DB_URL").batches();
    if (args[1].equals("submit") || args[1].equals("submit-week")) {
      if (args.length != 3 || !args[2].matches("[A-Za-z0-9._-]{1,80}"))
        throw new IllegalArgumentException("Provide request key");
      var work =
          args[1].equals("submit-week")
              ? BatchWork.longIslandWeek(directory)
              : new BatchWork(directory);
      System.out.println(store.submit("local", args[2], work.digest(), work.keys()));
      return;
    }
    if (args[1].equals("status") && args.length == 3) {
      System.out.println(
          JsonMapper.shared()
              .writeValueAsString(store.progress("local", UUID.fromString(args[2]))));
      return;
    }
    var bootstrap =
        Objects.requireNonNull(System.getenv("ATO5_KAFKA_BOOTSTRAP"), "Set ATO5_KAFKA_BOOTSTRAP");
    if (!bootstrap.matches("(localhost|127\\.0\\.0\\.1):[0-9]{1,5}"))
      throw new IllegalArgumentException("Use a dedicated loopback Kafka broker");
    try (var broker = new BatchBroker(store, bootstrap)) {
      broker.ensureTopic();
      switch (args[1]) {
        case "relay" -> {
          int total = 0, n;
          while ((n = broker.publish()) > 0) total += n;
          System.out.println("Published: " + total);
        }
        case "lag" -> System.out.println("Lag: " + broker.lag());
        case "worker", "worker-week" -> {
          var work =
              args[1].equals("worker-week")
                  ? BatchWork.longIslandWeek(directory)
                  : new BatchWork(directory);
          try (var worker = broker.worker(work)) {
            while (!Thread.currentThread().isInterrupted())
              worker.step(Duration.ofSeconds(1), () -> {});
          }
        }
        default -> throw new IllegalArgumentException("Unknown batch operation");
      }
    }
  }
}
