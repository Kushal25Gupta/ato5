package app.fivemore.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;

/** Stores complete, immutable evidence. Promotion is explicit, not arrival-order based. */
final class ReplayArchive {
  private final JdbcTemplate sql;

  ReplayArchive(JdbcTemplate sql) {
    this.sql = sql;
  }

  static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  static byte[] read(Path file) throws IOException {
    try (var input = Files.newInputStream(file)) {
      return input.readNBytes(2_000_001);
    }
  }

  String stage(byte[] data) {
    var report = ReplayStudy.parse(data);
    String revision = digest(data);
    sql.update(
        """
        WITH inserted AS (
          INSERT INTO replay_evidence(revision,payload,service_day,schedule_hash,evidence_hash)
          VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING revision
        ) INSERT INTO replay_outbox(revision) SELECT revision FROM inserted
        """,
        revision,
        data,
        Date.valueOf(report.date()),
        report.scheduleHash(),
        report.evidenceHash());
    return revision;
  }

  void select(String revision) {
    if (sql.update(
            """
            INSERT INTO replay_selection(revision) SELECT revision FROM replay_evidence WHERE revision=?
            ON CONFLICT(singleton) DO UPDATE SET revision=excluded.revision
            """,
            revision)
        != 1) throw new IllegalArgumentException("Unknown evidence revision");
  }

  ReplayStudy.Report selected() {
    var rows =
        sql.query(
            "SELECT revision,payload FROM replay_selection JOIN replay_evidence USING(revision)",
            (r, i) -> {
              byte[] data = r.getBytes(2);
              if (!digest(data).equals(r.getString(1)))
                throw new IllegalStateException("Corrupt evidence");
              return ReplayStudy.parse(data);
            });
    return rows.isEmpty() ? null : rows.getFirst();
  }

  static void command(String[] args) throws IOException {
    if (args.length != 3)
      throw new IllegalArgumentException("replay stage FILE | activate REVISION | verify FILE");
    if (args[1].equals("verify")) {
      var bytes = read(Path.of(args[2]));
      var report = ReplayStudy.parse(bytes);
      if (!report.equals(ReplayStudy.parse(bytes)))
        throw new IllegalStateException("Non-repeatable replay");
      System.out.println(
          tools.jackson.databind.json.JsonMapper.shared().writeValueAsString(report));
      return;
    }
    var db =
        java.util.Objects.requireNonNull(SnapshotStore.configured(), "Set ATO5_DB_URL").archive();
    switch (args[1]) {
      case "stage" -> System.out.println(db.stage(read(Path.of(args[2]))));
      case "activate" -> db.select(args[2]);
      default -> throw new IllegalArgumentException("Expected stage, activate or verify");
    }
  }
}
