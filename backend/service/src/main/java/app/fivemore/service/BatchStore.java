package app.fivemore.service;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL is authoritative. Kafka carries replaceable work references, never the result. */
final class BatchStore {
  record Task(UUID run, String key, String digest) {}

  record Chunk(String key, String digest, int attempt) {}

  record Progress(
      UUID id,
      String digest,
      String state,
      int expected,
      int completed,
      int failed,
      int errors,
      long ageSeconds,
      int unpublished,
      int peakMiB,
      int solved,
      int unresolved,
      int free,
      int comparable,
      List<Chunk> chunks) {}

  static final class Conflict extends RuntimeException {}

  static final class Full extends RuntimeException {}

  private final JdbcTemplate sql;
  private final TransactionTemplate tx;

  BatchStore(JdbcTemplate sql) {
    this.sql = sql;
    tx =
        new TransactionTemplate(
            new DataSourceTransactionManager(Objects.requireNonNull(sql.getDataSource())));
  }

  UUID submit(String owner, String key, String digest, List<String> parts) {
    return tx.execute(status -> {
      // Serialize admission in this small, single-tenant lab, not the routing work.
      sql.execute("LOCK TABLE batch_run IN SHARE ROW EXCLUSIVE MODE");
      var found =
          sql.query(
              "SELECT id,digest FROM batch_run WHERE owner_id=? AND request_key=?",
              (r, i) -> {
                if (!r.getString(2).equals(digest)) throw new Conflict();
                return r.getObject(1, UUID.class);
              },
              owner,
              key);
      if (!found.isEmpty()) return found.getFirst();
      if (sql.queryForObject(
              "SELECT count(distinct run_id) FROM batch_chunk WHERE finished_at IS NULL",
              Integer.class)
          >= 8) throw new Full();
      UUID id = UUID.randomUUID();
      sql.update(
          "INSERT INTO batch_run(id,owner_id,request_key,digest,expected) VALUES(?,?,?,?,?)",
          id,
          owner,
          key,
          digest,
          parts.size());
      sql.batchUpdate(
          "INSERT INTO batch_chunk(run_id,part) VALUES(?,?)",
          parts.stream().map(p -> new Object[] {id, p}).toList());
      sql.update(
          "INSERT INTO batch_outbox(run_id,part) SELECT run_id,part FROM batch_chunk WHERE"
              + " run_id=?",
          id);
      return id;
    });
  }

  List<Task> pending() {
    return sql.query(
        """
        SELECT r.id,o.part,r.digest FROM batch_outbox o JOIN batch_run r ON r.id=o.run_id
        WHERE published_at IS NULL ORDER BY r.created_at,o.part LIMIT 100
        """,
        (r, i) -> new Task(r.getObject(1, UUID.class), r.getString(2), r.getString(3)));
  }

  void published(Task task) {
    sql.update(
        "UPDATE batch_outbox SET published_at=clock_timestamp() WHERE run_id=? AND part=? AND"
            + " published_at IS NULL",
        task.run(),
        task.key());
  }

  long claim(Task task) {
    return tx.execute(status -> {
      var state =
          sql.queryForObject(
              """
              SELECT generation,finished_at IS NOT NULL,lease_until>clock_timestamp()
              FROM batch_chunk c JOIN batch_run r ON c.run_id=r.id
              WHERE run_id=? AND part=? AND r.digest=? FOR UPDATE OF c
              """,
              (r, i) -> r.getBoolean(2) ? 0 : r.getBoolean(3) ? -1 : r.getInt(1) + 1,
              task.run(),
              task.key(),
              task.digest());
      if (state <= 0) return state.longValue();
      if (state > 3) {
        sql.update(
            "UPDATE batch_chunk SET failed=true, finished_at=clock_timestamp(),lease_until=NULL"
                + " WHERE run_id=? AND part=?",
            task.run(),
            task.key());
        return 0L;
      }
      sql.update(
          "UPDATE batch_chunk SET generation=?,lease_until=clock_timestamp()+interval '60 seconds'"
              + " WHERE run_id=? AND part=?",
          state,
          task.run(),
          task.key());
      return state.longValue();
    });
  }

  private static final AtomicInteger PEAK = new AtomicInteger();

  // High-water sample of total heap, not the sum of unrelated pool maxima.
  static int peakMiB() {
    int used = (int) (ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >> 20);
    return PEAK.accumulateAndGet(used, Math::max);
  }

  boolean complete(Task task, long generation, BatchWork.Result result) {
    int changed =
        sql.update(
            """
            UPDATE batch_chunk SET result_hash=?,solved=?,unresolved=?,free=?,comparable=?,peak_mib=?,
              lease_until=NULL,finished_at=clock_timestamp()
            WHERE run_id=? AND part=? AND generation=? AND finished_at IS NULL AND lease_until>clock_timestamp()
            """,
            result.digest(),
            result.solved(),
            result.unresolved(),
            result.free(),
            result.comparable(),
            peakMiB(),
            task.run(),
            task.key(),
            generation);
    LoggerFactory.getLogger(BatchStore.class)
        .info(
            "run={} chunk={} generation={} committed={}",
            task.run(),
            task.key(),
            generation,
            changed);
    return changed == 1;
  }

  void fail(Task task, long generation) {
    sql.update(
        """
        UPDATE batch_chunk SET lease_until=NULL,failed=generation=3,
          finished_at=CASE WHEN generation=3 THEN clock_timestamp() END
        WHERE run_id=? AND part=? AND generation=? AND finished_at IS NULL AND lease_until>clock_timestamp()
        """,
        task.run(),
        task.key(),
        generation);
  }

  Progress progress(String owner, UUID id) {
    // One statement: status, counts and hashes reflect the same committed snapshot.
    record Row(
        String digest,
        int expected,
        long age,
        boolean published,
        boolean failed,
        boolean leased,
        int peak,
        int solved,
        int missing,
        int free,
        int pairs,
        Chunk chunk) {}
    var rows =
        sql.query(
            """
            SELECT r.digest,r.expected,extract(epoch FROM (coalesce(c.finished_at,statement_timestamp())-r.created_at))::bigint,
              o.published_at IS NOT NULL,c.failed,c.lease_until>statement_timestamp(),c.peak_mib,
              c.solved,c.unresolved,c.free,c.comparable,c.part,c.result_hash,c.generation
            FROM batch_run r JOIN batch_chunk c ON c.run_id=r.id JOIN batch_outbox o USING(run_id,part)
            WHERE r.owner_id=? AND r.id=? ORDER BY c.part
            """,
            (r, i) ->
                new Row(
                    r.getString(1),
                    r.getInt(2),
                    r.getLong(3),
                    r.getBoolean(4),
                    r.getBoolean(5),
                    r.getBoolean(6),
                    r.getInt(7),
                    r.getInt(8),
                    r.getInt(9),
                    r.getInt(10),
                    r.getInt(11),
                    new Chunk(r.getString(12), r.getString(13), r.getInt(14))),
            owner,
            id);
    if (rows.isEmpty()) return null;
    var first = rows.getFirst();
    int done = 0,
        failed = 0,
        errors = 0,
        unpublished = 0,
        peak = 0,
        solved = 0,
        missing = 0,
        free = 0,
        pairs = 0;
    long age = 0;
    for (var row : rows) {
      age = Math.max(age, row.age);
      peak = Math.max(peak, row.peak);
      if (!row.published) unpublished++;
      if (row.failed) failed++;
      boolean complete = row.chunk.digest() != null;
      errors += row.chunk.attempt() - ((complete || row.leased) ? 1 : 0);
      if (complete) {
        done++;
        solved += row.solved;
        missing += row.missing;
        free += row.free;
        pairs += row.pairs;
      }
    }
    String state =
        done == first.expected
            ? "SUCCEEDED"
            : done + failed == first.expected
                ? "INCOMPLETE"
                : rows.stream().anyMatch(r -> r.chunk.attempt() > 0) ? "RUNNING" : "QUEUED";
    return new Progress(
        id,
        first.digest,
        state,
        first.expected,
        done,
        failed,
        errors,
        age,
        unpublished,
        peak,
        solved,
        missing,
        free,
        pairs,
        rows.stream().map(Row::chunk).toList());
  }
}
