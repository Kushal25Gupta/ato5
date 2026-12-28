package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.service.LongIslandStudy.Cliff;
import app.fivemore.service.LongIslandStudy.Minute;
import app.fivemore.service.LongIslandStudy.Station;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

class LongIslandStudyTest {
  private static final Stop FROM = new Stop("from");
  private static final Stop TO = new Stop("to");
  private static final Instant START = Instant.parse("2027-01-04T12:00:00Z"); // 07:00 EST

  private static Connection ride(String id, int start, int end) {
    return new Connection(
        id, FROM, TO, START.plusSeconds(start), START.plusSeconds(end), true, true);
  }

  private static DepartureProfile morning(Connection... rides) {
    var first = new Request(FROM, TO, START, START.plusSeconds(3600), Duration.ZERO, Duration.ZERO);
    return DepartureProfile.simulate(new Timetable(List.of(rides), List.of()), first, 8);
  }

  @Test
  void handlesTiesAcrossMinutesAndStationsWithoutRoundingOrCountingMissingArrivals() {
    // Arrivals: 07:10, 07:10, 07:11:30, 07:11:30, 07:13, 07:13, unavailable, unavailable.
    var profile = morning(ride("a", 60, 600), ride("b", 180, 690), ride("c", 300, 780));
    var minutes = new HashMap<String, Minute>();
    var first = LongIslandStudy.measure("A", profile, minutes);
    assertEquals(6, first.solved());
    assertEquals(2, first.unresolved());
    assertEquals(5, first.comparable1());
    assertEquals(3, first.free1());
    assertEquals(1, first.comparable5());
    assertEquals(0, first.free5());
    assertEquals(5, minutes.size());
    assertEquals(new Minute("07:02", 1, 1, 90), minutes.get("07:02"));
    assertEquals(
        List.of(
            new Cliff("A", "07:01", "07:02", "07:10:00", "07:11:30", 90),
            new Cliff("A", "07:03", "07:04", "07:11:30", "07:13:00", 90)),
        first.worst());
    var second = LongIslandStudy.measure("B", profile, minutes);
    var both =
        LongIslandStudy.aggregate(
            List.of(new Station("B", "Beta", second), new Station("A", "Alpha", first)));
    assertEquals(4, both.worst().size());
    assertEquals(first.worst().getFirst(), both.worst().getFirst());
    assertEquals(10, both.comparable1());
    assertEquals(4, both.unresolved());
    assertEquals(new Minute("07:02", 2, 2, 180), minutes.get("07:02"));
  }

  @Test
  void distinguishesAllFreeFromNoComparison() {
    var flat = LongIslandStudy.measure("A", morning(ride("a", 420, 600)), new HashMap<>());
    var missing = LongIslandStudy.measure("B", morning(), new HashMap<>());
    assertTrue(flat.worst().isEmpty());
    assertTrue(missing.worst().isEmpty());
    assertEquals(3, flat.free5());
    assertEquals(3, flat.comparable5());
    assertEquals(0, missing.comparable5());
    assertEquals(8, missing.unresolved());
  }
}
