package app.fivemore.engine;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Fictional Sample town fixture. Expected journeys are hand-written, not computed. */
final class SixthMinute {
  private SixthMinute() {}

  private static final Stop A = new Stop("A");
  private static final Stop X1 = new Stop("X1");
  private static final Stop X2 = new Stop("X2");
  private static final Stop D = new Stop("D");
  private static final Connection F1 = ride("F1", A, "08:05", X1, "08:19");
  private static final Connection F2 = ride("F2", A, "08:10", X1, "08:22");
  private static final Connection F3 = ride("F3", A, "08:16", X1, "08:29");
  private static final Connection G1 = ride("G1", X2, "08:25", D, "08:50");
  private static final Connection G2 = ride("G2", X2, "08:46", D, "09:11");

  static final Timetable TIMETABLE = new Timetable(
      List.of(F1, F2, F3, G1, G2), List.of(new Transfer(X1, X2, Duration.ofMinutes(3))));

  private static final Journey FIRST = new Journey(at("08:52"), List.of(F1, G1));
  private static final Journey SECOND = new Journey(at("08:52"), List.of(F2, G1));
  private static final Journey THIRD = new Journey(at("09:13"), List.of(F3, G2));
  static final Map<String, Journey> EXPECTED = Map.ofEntries(
      Map.entry("08:00", FIRST), Map.entry("08:01", SECOND), Map.entry("08:02", SECOND),
      Map.entry("08:03", SECOND), Map.entry("08:04", SECOND), Map.entry("08:05", SECOND),
      Map.entry("08:06", THIRD), Map.entry("08:07", THIRD), Map.entry("08:08", THIRD),
      Map.entry("08:09", THIRD), Map.entry("08:10", THIRD), Map.entry("08:11", THIRD));

  static Request request(String start) {
    return new Request(A, D, at(start), at("12:12"), Duration.ofMinutes(5), Duration.ofMinutes(2));
  }

  private static Connection ride(String id, Stop from, String departure, Stop to, String arrival) {
    return new Connection(id, from, to, at(departure), at(arrival), true, true);
  }

  static Instant at(String time) {
    return Instant.parse("2030-01-15T" + time + ":00Z");
  }
}
