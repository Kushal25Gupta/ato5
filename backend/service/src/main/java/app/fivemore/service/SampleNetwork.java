package app.fivemore.service;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** F01 input only. Expected journeys live in the test suite, not the service. */
final class SampleNetwork {
  private SampleNetwork() {}

  private static final Stop A = new Stop("A"),
      X1 = new Stop("X1"),
      X2 = new Stop("X2"),
      D = new Stop("D");

  private static Instant at(String time) {
    return Instant.parse("2030-01-15T" + time + ":00Z");
  }

  private static Connection leg(String id, Stop a, Stop b, String start, String end) {
    return new Connection(id, a, b, at(start), at(end), true, true);
  }

  private static final List<Connection> RIDES =
      List.of(
          leg("F1", A, X1, "08:05", "08:19"),
          leg("F2", A, X1, "08:10", "08:22"),
          leg("F3", A, X1, "08:16", "08:29"),
          leg("G1", X2, D, "08:25", "08:50"),
          leg("G2", X2, D, "08:46", "09:11"));

  static Timetable timetable(int transfer) {
    return new Timetable(RIDES, List.of(new Transfer(X1, X2, Duration.ofSeconds(transfer))));
  }

  static DepartureProfile simulate(Instant start, int count, int access, int egress, int transfer) {
    return DepartureProfile.simulate(
        timetable(transfer),
        new Request(
            A, D, start, at("12:12"), Duration.ofSeconds(access), Duration.ofSeconds(egress)),
        count);
  }

  static String name(Stop stop) {
    return switch (stop.id()) {
      case "A" -> "Maple Street";
      case "D" -> "Harbor Point";
      default -> "Central Exchange";
    };
  }
}
