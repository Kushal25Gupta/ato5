package app.fivemore.engine;

import static app.fivemore.engine.SixthMinute.TIMETABLE;
import static app.fivemore.engine.SixthMinute.at;
import static app.fivemore.engine.SixthMinute.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.fivemore.engine.DelayScenario.Outcome;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class DelayScenarioTest {

  @Test
  void f15DelayingG1BySevenMinutesSaves42PersonMinutesNet() {
    var pair =
        DelayScenario.compare(
            TIMETABLE, request("08:00"), 12, "G1", new Stop("X2"), Duration.ofMinutes(7));

    // Baseline timetable must remain untouched.
    assertEquals(at("08:25"), TIMETABLE.connections().get(3).departure());
    assertEquals(at("08:32"), pair.overlay().shifted().getFirst().after().departure());
    assertEquals(at("08:57"), pair.overlay().shifted().getFirst().after().arrival());

    // Baseline had a +21 min cliff at 08:06; delayed has no positive cliff.
    assertEquals(Duration.ofMinutes(21), pair.baseline().worstCliff().orElseThrow().penalty());
    assertTrue(pair.delayed().worstCliff().isEmpty());

    // F15 exact acceptance counts and sums: 6 lose 7 min (42), 6 gain 14 min (84), net +42 min.
    var s = pair.summary();
    assertEquals(12, s.possible());
    assertEquals(12, s.matchedFinite());
    assertEquals(6, s.earlier());
    assertEquals(6, s.later());
    assertEquals(0, s.equal());
    assertEquals(0, s.gainedService());
    assertEquals(0, s.lostService());
    assertEquals(0, s.unknown());
    assertEquals(84 * 60L, s.gainedSeconds());
    assertEquals(42 * 60L, s.lostSeconds());
    assertEquals(42 * 60L, s.netSavedSeconds());

    // First 6 departures (08:00..08:05) stay on G1 and arrive 7 min later; no transfer change.
    for (int i = 0; i < 6; i++) {
      var c = pair.comparisons().get(i);
      assertEquals(Outcome.LATER, c.outcome());
      assertEquals(420L, c.changeSeconds());
      assertNull(c.changedTransfer());
      assertEquals(at("08:59"), ((Journey) c.delayed()).arrival());
    }
    // Last 6 departures (08:06..08:11) switch from G2 to delayed G1 at X2 and arrive 14 min earlier.
    for (int i = 6; i < 12; i++) {
      var c = pair.comparisons().get(i);
      assertEquals(Outcome.EARLIER, c.outcome());
      assertEquals(-840L, c.changeSeconds());
      assertNotNull(c.changedTransfer());
      assertEquals("G2", c.changedTransfer().baselineTrip());
      assertEquals("G1", c.changedTransfer().delayedTrip());
      assertEquals(new Stop("X2"), c.changedTransfer().atStop());
      assertEquals(at("08:59"), ((Journey) c.delayed()).arrival());
    }
  }

  @Test
  void shiftsOnlySelectedStopAndDownstreamSegments() {
    Stop s1 = new Stop("S1"), s2 = new Stop("S2"), s3 = new Stop("S3"), s4 = new Stop("S4");
    var t =
        new Timetable(
            List.of(
                new Connection("T1", s1, s2, at("08:00"), at("08:10"), true, true),
                new Connection("T1", s2, s3, at("08:12"), at("08:22"), true, true),
                new Connection("T1", s3, s4, at("08:24"), at("08:34"), true, true),
                new Connection("T2", s1, s4, at("08:05"), at("08:40"), true, true)),
            List.of());
    var ov = DelayScenario.overlay(t, "T1", s2, Duration.ofMinutes(5));
    assertEquals(3, ov.tripStops().size());
    assertEquals(2, ov.shifted().size());
    // Upstream segment S1->S2 unchanged.
    assertEquals(at("08:00"), ov.timetable().connections().get(0).departure());
    assertEquals(at("08:10"), ov.timetable().connections().get(0).arrival());
    // Selected S2->S3 and downstream S3->S4 shifted by +5 min.
    assertEquals(at("08:17"), ov.timetable().connections().get(1).departure());
    assertEquals(at("08:27"), ov.timetable().connections().get(1).arrival());
    assertEquals(at("08:29"), ov.timetable().connections().get(2).departure());
    assertEquals(at("08:39"), ov.timetable().connections().get(2).arrival());
    // Unrelated trip T2 unchanged.
    assertEquals(at("08:05"), ov.timetable().connections().get(3).departure());
  }

  @Test
  void separatesLostAndGainedServiceFromMatchedFiniteTotals() {
    Stop a = new Stop("A"), x = new Stop("X"), d = new Stop("D");
    // Baseline: T1 catches C1 before cutoff 09:00; pushing C1 past cutoff causes LOST_SERVICE.
    var lostTable =
        new Timetable(
            List.of(
                new Connection("T1", a, x, at("08:05"), at("08:15"), true, true),
                new Connection("C1", x, d, at("08:20"), at("08:55"), true, true)),
            List.of(new Transfer(x, x, Duration.ZERO)));
    var req =
        new EarliestArrivalRouter.Request(
            a, d, at("08:00"), at("09:00"), Duration.ZERO, Duration.ZERO);
    var lost = DelayScenario.compare(lostTable, req, 2, "C1", null, Duration.ofMinutes(10));
    assertEquals(2, lost.summary().possible());
    assertEquals(0, lost.summary().matchedFinite());
    assertEquals(2, lost.summary().lostService());
    assertEquals(0, lost.summary().netSavedSeconds());
    assertEquals(Outcome.LOST_SERVICE, lost.comparisons().getFirst().outcome());

    // Gained service: delaying C2 by 5 min lets a later feeder catch it before cutoff!
    var gainTable =
        new Timetable(
            List.of(
                new Connection("F1", a, x, at("08:10"), at("08:20"), true, true),
                new Connection("C2", x, d, at("08:18"), at("08:40"), true, true)),
            List.of(new Transfer(x, x, Duration.ZERO)));
    var gained = DelayScenario.compare(gainTable, req, 2, "C2", x, Duration.ofMinutes(5));
    assertEquals(2, gained.summary().gainedService());
    assertEquals(0, gained.summary().matchedFinite());
    assertEquals(0, gained.summary().netSavedSeconds());
    assertEquals(Outcome.GAINED_SERVICE, gained.comparisons().getFirst().outcome());
  }

  @Test
  void zeroDelayProducesAllEqualAndRejectsInvalidInputs() {
    var zero =
        DelayScenario.compare(
            TIMETABLE, request("08:00"), 12, "G1", null, Duration.ZERO);
    assertEquals(12, zero.summary().equal());
    assertEquals(0, zero.summary().netSavedSeconds());

    assertThrows(
        IllegalArgumentException.class,
        () -> DelayScenario.overlay(TIMETABLE, "NOPE", null, Duration.ofMinutes(5)));
    assertThrows(
        IllegalArgumentException.class,
        () -> DelayScenario.overlay(TIMETABLE, "G1", new Stop("A"), Duration.ofMinutes(5)));
    assertThrows(
        IllegalArgumentException.class,
        () -> DelayScenario.overlay(TIMETABLE, "G1", null, Duration.ofSeconds(-1)));
  }
}
