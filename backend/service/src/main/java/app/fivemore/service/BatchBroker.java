package app.fivemore.service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import tools.jackson.databind.json.JsonMapper;

/** Local batch delivery. Kafka may redeliver; PostgreSQL owns the result and lease generation. */
final class BatchBroker implements AutoCloseable {
  static final String TOPIC = "fmm.run-chunk.v1";
  static final String GROUP = "fmm.batch.v1";
  private static final JsonMapper JSON = JsonMapper.shared();
  private final BatchStore store;
  private final String bootstrap;
  private final KafkaConsumer<String, String> observer;

  BatchBroker(BatchStore store, String bootstrap) {
    this.store = store;
    this.bootstrap = bootstrap;
    observer = consumer(); // Never subscribe: lag reads must not rebalance workers.
  }

  void ensureTopic() throws InterruptedException, ExecutionException {
    try (var admin = Admin.create(Map.of("bootstrap.servers", bootstrap))) {
      try {
        admin.createTopics(List.of(new NewTopic(TOPIC, 2, (short) 1))).all().get();
      } catch (ExecutionException e) {
        if (!(e.getCause() instanceof TopicExistsException)) throw e;
      }
    }
    if (observer.partitionsFor(TOPIC).size() != 2)
      throw new IllegalStateException(TOPIC + " requires exactly two partitions");
  }

  int publish() throws InterruptedException, ExecutionException {
    var tasks = store.pending();
    if (tasks.isEmpty()) return 0;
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
      for (var task : tasks) {
        int partition =
            task.key().endsWith(":171")
                ? 1
                : task.key().endsWith(":102")
                    ? 0
                    : Math.floorMod(task.key().hashCode(), 2);
        String key = task.run() + ":" + task.key();
        producer
            .send(new ProducerRecord<>(TOPIC, partition, key, JSON.writeValueAsString(task)))
            .get();
        store.published(task);
      }
    }
    return tasks.size();
  }

  private KafkaConsumer<String, String> consumer() {
    return new KafkaConsumer<>(
        Map.<String, Object>of(
            "bootstrap.servers",
            bootstrap,
            "group.id",
            GROUP,
            "enable.auto.commit",
            false,
            "auto.offset.reset",
            "earliest",
            "allow.auto.create.topics",
            false,
            "max.poll.records",
            1),
        new StringDeserializer(),
        new StringDeserializer());
  }

  /** Group-wide offset lag, including duplicate deliveries and previously published runs. */
  long lag() {
    var partitions = Set.of(new TopicPartition(TOPIC, 0), new TopicPartition(TOPIC, 1));
    var offsets = observer.committed(partitions);
    var starts = observer.beginningOffsets(partitions);
    var ends = observer.endOffsets(partitions);
    long lag = 0;
    for (var p : partitions) {
      var offset = offsets.get(p);
      long position = offset == null ? starts.get(p) : offset.offset();
      if (position < starts.get(p) || position > ends.get(p)) position = starts.get(p);
      lag += ends.get(p) - position;
    }
    return lag;
  }

  @Override
  public void close() {
    observer.close();
  }

  Worker worker(BatchWork work) {
    return new Worker(work);
  }

  final class Worker implements AutoCloseable {
    private final KafkaConsumer<String, String> reader = consumer();
    private final BatchWork work;

    private Worker(BatchWork work) {
      this.work = work;
      reader.subscribe(List.of(TOPIC));
    }

    /** Returns offsets acknowledged (0 or 1). Reopen after any exception, never skip ahead. */
    int step(Duration timeout, Runnable afterCommit) {
      try {
        var records = reader.poll(timeout);
        if (records.isEmpty()) return 0;
        var record = records.iterator().next();
        var task = JSON.readValue(record.value(), BatchStore.Task.class);
        if (!process(task, afterCommit)) {
          reader.seek(new TopicPartition(TOPIC, record.partition()), record.offset());
          return 0;
        }
        reader.commitSync(records.nextOffsets());
        return 1;
      } catch (RuntimeException | Error e) {
        try {
          close();
        } catch (RuntimeException closeFailure) {
          e.addSuppressed(closeFailure);
        }
        throw e;
      }
    }

    private boolean process(BatchStore.Task task, Runnable afterCommit) {
      long generation = store.claim(task);
      if (generation == 0) return true;
      if (generation < 0) return false;
      BatchWork.Result result;
      try {
        if (!work.digest().equals(task.digest()))
          throw new IllegalStateException("Batch input digest mismatch");
        result = work.compute(task.key());
      } catch (RuntimeException e) {
        store.fail(task, generation);
        return false;
      }
      if (!store.complete(task, generation, result)) return false;
      afterCommit.run();
      return true;
    }

    @Override
    public void close() {
      reader.close();
    }
  }
}
