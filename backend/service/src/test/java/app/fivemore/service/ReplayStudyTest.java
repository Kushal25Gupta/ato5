package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.service.ReplayStudy.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

final class ReplayStudyTest {
  private static final Ride G1 = new Ride("G1", 25800, 27000, 25860, 27200, Status.OBSERVED);
  private static final Ride G2 = new Ride("G2", 26000, 27100, 26100, 27180, Status.OBSERVED);

  private static Ride absent(Status status) {
    return new Ride("G1", 25800, 27000, null, null, status);
  }

  static byte[] data(Ride... rides) {
    return JsonMapper.shared()
        .writeValueAsBytes(new Input("2026-12-23", "a".repeat(64), "b".repeat(64), List.of(rides)));
  }

  @Test
  void f09DuplicateAndOrderHaveNoEffect() {
    var report = ReplayStudy.parse(data(G1, G2));
    assertEquals(report, ReplayStudy.parse(data(G2, G1, G1)));
    assertEquals(2, report.counts().get("OBSERVED"));
    assertEquals(120, report.samples().size());
    assertEquals(new Point("07:00:00", "07:35:00", "07:38:00", "G2"), report.samples().getFirst());
    assertEquals("G2", report.samples().get(5).trip());
    assertNull(report.samples().get(6).observed());
  }

  @Test
  void boardingEqualityAndInclusiveCutoff() {
    var r = ReplayStudy.parse(data(new Ride("X", 25800, 26400, 25800, 46500, Status.OBSERVED)));
    assertEquals("13:00:00", r.samples().getFirst().observed());
    assertNull(r.samples().get(1).observed());
  }

  @Test
  void noImputation() {
    for (var status : Status.values())
      if (status != Status.OBSERVED) {
        var ride = absent(status);
        var r = ReplayStudy.parse(data(ride));
        assertEquals("UNAVAILABLE", r.mode());
        assertTrue(r.samples().isEmpty());
        var partial = ReplayStudy.parse(data(ride, G2));
        assertEquals("EXPERIMENTAL", partial.mode());
        assertEquals("G2", partial.samples().getFirst().trip());
      }
    assertThrows(IllegalArgumentException.class, () -> absent(Status.OBSERVED));
    assertThrows(
        IllegalArgumentException.class,
        () -> ReplayStudy.parse(data(G1, absent(Status.CANCELLED))));
  }

  @Test
  void receiptCutReactivationAndLateCorrections() {
    var t = Instant.parse("2026-12-23T06:00:00Z");
    var cancelled = new Revision(2, t, t.plusSeconds(2), List.of(absent(Status.CANCELLED)));
    var restored = new Revision(3, t, t.plusSeconds(6), List.of(G1));
    var stale = new Revision(1, t, t.plusSeconds(7), List.of(absent(Status.SKIPPED)));
    var history = List.of(restored, cancelled, restored, stale);
    assertTrue(ReplayStudy.resolve(history, t).isEmpty());
    assertEquals(cancelled.rides(), ReplayStudy.resolve(history, t.plusSeconds(5)));
    assertEquals(restored.rides(), ReplayStudy.resolve(history, t.plusSeconds(8)));
    assertEquals(
        List.of(), ReplayStudy.resolve(List.of(restored, new Revision(4, t, t, List.of())), null));
    assertEquals(
        List.of(), ReplayStudy.resolve(List.of(new Revision(4, null, null, List.of(G1))), t));
    assertThrows(
        IllegalArgumentException.class,
        () -> ReplayStudy.resolve(List.of(restored, new Revision(3, t, t, List.of(G2))), null));
  }

  @Test
  void pinnedAtBootAndCorruptFileIsolated(@TempDir Path dir) throws Exception {
    var file = dir.resolve("swiss-replay.json");
    Files.write(file, data(G1));
    var original = new SimulationApi(dir.toString());
    Files.writeString(file, "{");
    assertEquals("G1", original.replay().samples().getFirst().trip());
    assertEquals("demo", new SimulationApi(dir.toString()).cities().getFirst().id());
  }
}
