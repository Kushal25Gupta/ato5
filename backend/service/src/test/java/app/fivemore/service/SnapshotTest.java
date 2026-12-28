package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.service.SnapshotStore.Bundle;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;

class SnapshotTest {
  private static Bundle fixture(int arrival) {
    String json =
        """
        {"city":"tokyo","zone":"Asia/Tokyo","date":"2027-01-06","sha256":"%s","version":"test",
        "origin":"A","destination":"D","labels":{"A":"船堀","B":"B","C":"C","D":"両国"},
        "note":"fictional fixture","walks":[["B","C",300]],
        "rides":[["one","A","B",33600,34200],["two","C","D",34500,%d]]}
        """
            .formatted("a".repeat(64), arrival);
    return new Bundle(json.getBytes(StandardCharsets.UTF_8), new byte[0]);
  }

  @Test
  void cityIsolation(@TempDir Path dir) throws Exception {
    Files.write(dir.resolve("tokyo.json"), fixture(35000).primary());
    Files.writeString(dir.resolve("zurich.json"), "invalid");
    var api = new SimulationApi(dir.toString());
    assertEquals("船堀", api.stops("tokyo", "").getFirst().name());
    assertEquals(2, api.cities().size());
    assertTrue(api.coverage().stream().noneMatch(SimulationApi.Coverage::replay));
    assertThrows(
        IllegalArgumentException.class, () -> Pilot.read("tokyo", fixture(34000).primary()));
  }

  @Test
  void swissGtfsEpochUsesNoonMinusTwelveElapsedHours() {
    var zone = ZoneId.of("Europe/Zurich");
    assertEquals(
        Instant.parse("2027-03-27T22:00:00Z"), Pilot.epoch(LocalDate.of(2027, 3, 28), zone));
    assertEquals(
        Instant.parse("2027-10-30T23:00:00Z"), Pilot.epoch(LocalDate.of(2027, 10, 31), zone));
  }

  @Test
  @EnabledIfSystemProperty(named = "ato5.postgres", matches = "true")
  void postgresRecovery() throws Exception {
    try (var db = new PostgreSQLContainer("postgres:17-alpine")) {
      db.start();
      var store = new SnapshotStore(db.getJdbcUrl(), db.getUsername(), db.getPassword());
      var evidence =
          ReplayStudyTest.data(
              new ReplayStudy.Ride("J", 25800, 26800, 25805, 26810, ReplayStudy.Status.OBSERVED));
      var archive = store.archive();
      var revision = archive.stage(evidence);
      assertEquals(revision, archive.stage(evidence));
      assertNull(archive.selected());
      archive.select(revision);
      assertThrows(IllegalArgumentException.class, () -> archive.select("unknown"));
      assertEquals(ReplayStudy.parse(evidence), archive.selected());
      var a = store.stage("tokyo", fixture(35000));
      assertEquals(a, store.stage("tokyo", fixture(35000)));
      assertNull(store.active("tokyo"));
      store.activate("tokyo", a);
      var b = store.stage("tokyo", fixture(35100));
      assertThrows(IllegalArgumentException.class, () -> store.stage("tokyo", fixture(34000)));
      assertThrows(IllegalArgumentException.class, () -> store.activate("tokyo", "0".repeat(64)));
      assertThrows(IllegalArgumentException.class, () -> store.activate("zurich", a));
      assertEquals(a, store.active("tokyo").revision());
      store.activate("tokyo", b);
      assertEquals(b, store.active("tokyo").revision());
      store.activate("tokyo", a);
      var backup =
          db.execInContainer(
              "sh",
              "-ec",
              "pg_dump -U \"$POSTGRES_USER\" -Fc -f /tmp/snap.dump \"$POSTGRES_DB\"; createdb -U"
                  + " \"$POSTGRES_USER\" restored; pg_restore -e -U \"$POSTGRES_USER\" -d restored"
                  + " /tmp/snap.dump");
      assertEquals(0, backup.getExitCode(), backup.getStderr());
      var restored =
          new SnapshotStore(
              db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/restored"),
              db.getUsername(),
              db.getPassword());
      assertEquals(archive.selected(), restored.archive().selected());
      assertArrayEquals(fixture(35000).primary(), restored.active("tokyo").primary());
      restored.activate("tokyo", b);
      assertEquals(b, restored.active("tokyo").revision());
    }
  }
}
