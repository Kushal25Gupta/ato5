package app.fivemore.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/** Administrative actions run offline. Readers pin a complete generation at boot. */
final class SnapshotStore {
  private final JdbcTemplate sql;

  SnapshotStore(String url, String user, String password) {
    var db = new DriverManagerDataSource(url, user, password);
    Flyway.configure().connectRetries(4).dataSource(db).load().migrate();
    sql = new JdbcTemplate(db);
  }

  BatchStore batches() {
    return new BatchStore(sql);
  }

  ReplayArchive archive() {
    return new ReplayArchive(sql);
  }

  static SnapshotStore configured() {
    String url = System.getenv("ATO5_DB_URL");
    return url == null
        ? null
        : new SnapshotStore(url, System.getenv("ATO5_DB_USER"), System.getenv("ATO5_DB_PASSWORD"));
  }

  record Bundle(byte[] primary, byte[] subway) {
    static Bundle read(Path dir, String city) throws IOException {
      boolean nyc = city.equals("nyc");
      Path extra = dir.resolve("subway.zip");
      return new Bundle(
          bytes(dir.resolve(nyc ? "lirr.zip" : city + ".json")),
          nyc && Files.exists(extra) ? bytes(extra) : new byte[0]);
    }

    private static byte[] bytes(Path file) throws IOException {
      if (Files.size(file) > 100_000_000) throw new IOException("Feed too large");
      return Files.readAllBytes(file);
    }

    String revision() {
      try {
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(ByteBuffer.allocate(4).putInt(primary.length).array());
        hash.update(primary);
        return HexFormat.of().formatHex(hash.digest(subway));
      } catch (NoSuchAlgorithmException impossible) {
        throw new AssertionError(impossible);
      }
    }
  }

  String stage(String city, Bundle data) throws IOException {
    var manifest = SimulationApi.validate(city, data);
    String id = data.revision();
    sql.update(
        "INSERT INTO snapshot(city,revision,manifest,payload,subway) VALUES (?,?,?::jsonb,?,?) ON"
            + " CONFLICT DO NOTHING",
        city,
        id,
        JsonMapper.shared().writeValueAsString(manifest),
        data.primary,
        data.subway);
    return id;
  }

  void activate(String city, String id) {
    // Single statement: either the complete validated revision exists or nothing changes.
    int changed =
        sql.update(
            "INSERT INTO active_snapshot SELECT city,revision FROM snapshot WHERE city=? AND"
                + " revision=? ON CONFLICT(city) DO UPDATE SET revision=excluded.revision",
            city,
            id);
    if (changed != 1) throw new IllegalArgumentException("No staged revision for this city");
  }

  Bundle active(String city) {
    var rows =
        sql.query(
            "SELECT revision,payload,subway FROM active_snapshot JOIN snapshot USING(city,revision)"
                + " WHERE city=?",
            (r, i) -> {
              var bundle = new Bundle(r.getBytes(2), r.getBytes(3));
              if (!bundle.revision().equals(r.getString(1)))
                throw new IllegalStateException("Digest mismatch");
              return bundle;
            },
            city);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  static void command(String[] args) throws IOException {
    if (args.length != 4 || !SimulationApi.NAMES.containsKey(args[2]))
      throw new IllegalArgumentException(
          "snapshot stage CITY DIRECTORY | snapshot activate CITY REVISION");
    var store = java.util.Objects.requireNonNull(configured(), "Set ATO5_DB_URL");
    switch (args[1]) {
      case "stage" ->
          System.out.println(store.stage(args[2], Bundle.read(Path.of(args[3]), args[2])));
      case "activate" -> store.activate(args[2], args[3]);
      default -> throw new IllegalArgumentException("Expected stage or activate");
    }
  }
}
