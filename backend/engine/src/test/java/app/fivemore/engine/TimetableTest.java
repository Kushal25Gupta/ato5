package app.fivemore.engine;

import static app.fivemore.engine.SixthMinute.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimetableTest {
  private final Stop a = new Stop("A");
  private final Stop b = new Stop("B");

  @Test
  void snapshotIsIndependentOfCallerEdits() {
    var rides = new ArrayList<>(SixthMinute.TIMETABLE.connections());
    var snapshot = new Timetable(rides, List.of());
    rides.clear();
    assertEquals(5, snapshot.connections().size());
    assertThrows(UnsupportedOperationException.class, () -> snapshot.connections().clear());
  }

  @Test
  void rejectsReversedRide() {
    assertThrows(IllegalArgumentException.class,
        () -> new Connection("T", a, b, at("08:15"), at("08:14"), true, true));
  }

  @Test
  void rejectsNegativeWalks() {
    assertThrows(IllegalArgumentException.class, () -> new Transfer(a, b, Duration.ofMinutes(-1)));
    assertThrows(IllegalArgumentException.class,
        () -> new Request(a, b, at("08:00"), at("10:00"), Duration.ZERO, Duration.ofMinutes(-1)));
  }

  @Test
  void rejectsReversedWindow() {
    assertThrows(IllegalArgumentException.class,
        () -> new Request(a, b, at("08:00"), at("07:59"), Duration.ZERO, Duration.ZERO));
  }

  @Test
  void rejectsArrivalBeforeFinalRide() {
    assertThrows(IllegalArgumentException.class,
        () -> new Journey(at("08:00"), SixthMinute.TIMETABLE.connections()));
  }

  @Test
  void handCheckedFixtureHasExactTransferAndCliff() {
    var before = SixthMinute.EXPECTED.get("08:05");
    var after = SixthMinute.EXPECTED.get("08:06");
    assertEquals(12, SixthMinute.EXPECTED.size());
    assertEquals(before.rides().getLast().departure(), before.rides().getFirst().arrival()
        .plus(SixthMinute.TIMETABLE.transfers().getFirst().duration()));
    assertEquals(Duration.ofMinutes(21), Duration.between(before.arrival(), after.arrival()));
  }
}
