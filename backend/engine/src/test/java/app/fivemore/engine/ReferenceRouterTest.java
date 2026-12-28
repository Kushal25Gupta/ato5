package app.fivemore.engine;

import static app.fivemore.engine.SixthMinute.at;
import static org.junit.jupiter.api.Assertions.assertEquals;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.EarliestArrivalRouter.Unavailable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReferenceRouterTest extends RouterContract {
  private static final Stop A = new Stop("A"),
      B = new Stop("B"),
      C = new Stop("C"),
      D = new Stop("D");

  @Override
  EarliestArrivalRouter router() {
    return new ReferenceRouter();
  }

  private static Request request(String start) {
    return new Request(A, D, at(start), at("12:00"), Duration.ZERO, Duration.ZERO);
  }

  private static Connection ride(String id, Stop from, Stop to, String start, String end) {
    return new Connection(id, from, to, at(start), at(end), true, true);
  }

  @Test
  void f18WaitsForFasterTrainAndRespectsBoardingBoundary() {
    var first = ride("A", A, D, "07:10", "07:50");
    var slower = ride("B", A, D, "07:40", "08:20");
    var faster = ride("C", A, D, "07:45", "08:10");
    var t = new Timetable(List.of(slower, faster, first), List.of());
    assertEquals(new Journey(at("07:50"), List.of(first)), router().route(t, request("07:10")));
    for (String start : List.of("07:11", "07:40", "07:45")) {
      assertEquals(new Journey(at("08:10"), List.of(faster)), router().route(t, request(start)));
    }
    assertEquals(Unavailable.NO_JOURNEY_BY_CUTOFF, router().route(t, request("07:46")));
  }

  @Test
  void f17TransferPreventsExaggeratedDirectOnlyCliff() {
    var feeder = ride("F", A, B, "10:03", "10:08");
    var onward = ride("G", C, D, "10:11", "10:22");
    var t =
        new Timetable(
            List.of(
                ride("1", A, D, "10:00", "10:20"),
                ride("2", A, D, "10:30", "10:50"),
                feeder,
                onward),
            List.of(new Transfer(B, C, Duration.ofMinutes(3))));
    var cliff = DepartureProfile.simulate(t, request("10:00"), 2).worstCliff().orElseThrow();
    assertEquals(Duration.ofMinutes(2), cliff.penalty());
    assertEquals(new Journey(at("10:22"), List.of(feeder, onward)), cliff.after().result());
  }

  @Test
  void permitsStayingAboardAtRestrictedPlatformButNotBoardingThere() {
    var leg1 = new Connection("X", A, B, at("09:00"), at("09:05"), true, false);
    var leg2 = new Connection("X", B, D, at("09:06"), at("09:10"), false, true);
    var t = new Timetable(List.of(leg2, leg1), List.of(new Transfer(B, B, Duration.ofMinutes(3))));
    assertEquals(
        new Journey(at("09:10"), List.of(leg1, leg2)), router().route(t, request("09:00")));
    assertEquals(
        Unavailable.NO_JOURNEY_BY_CUTOFF,
        router()
            .route(t, new Request(B, D, at("09:00"), at("10:00"), Duration.ZERO, Duration.ZERO)));
  }

  @Test
  void sameStopChangeMinimumPreventsShortConnection() {
    var t =
        new Timetable(
            List.of(ride("1", A, B, "09:00", "09:05"), ride("2", B, D, "09:06", "09:10")),
            List.of(new Transfer(B, B, Duration.ofMinutes(2))));
    assertEquals(Unavailable.NO_JOURNEY_BY_CUTOFF, router().route(t, request("09:00")));
  }

  @Test
  void multipleChangesAndZeroDurationWalkingCycle() {
    var trips =
        List.of(
            ride("1", A, B, "09:00", "09:10"),
            ride("2", C, new Stop("X"), "09:10", "09:20"),
            ride("3", new Stop("X"), D, "09:20", "09:25"));
    var t =
        new Timetable(
            trips.reversed(),
            List.of(new Transfer(B, C, Duration.ZERO), new Transfer(C, B, Duration.ZERO)));
    assertEquals(new Journey(at("09:25"), trips), router().route(t, request("09:00")));
  }

  @Test
  void finalWalkCountsTowardsInclusiveCutoff() {
    var train = ride("1", A, D, "11:00", "11:58");
    var t = new Timetable(List.of(train), List.of());
    var r = new Request(A, D, at("11:00"), at("12:00"), Duration.ZERO, Duration.ofMinutes(2));
    assertEquals(new Journey(at("12:00"), List.of(train)), router().route(t, r));
    assertEquals(
        Unavailable.NO_JOURNEY_BY_CUTOFF,
        router()
            .route(
                t,
                new Request(
                    A, D, r.departure(), r.cutoff().minusSeconds(1), r.access(), r.egress())));
  }

  @Test
  void prefersFewerChangesThenLessWalkingThenEarlierBoardingThenStableIds() {
    var chosen = ride("a", A, D, "09:00", "10:00");
    var rides =
        List.of(
            ride("b", A, D, "09:00", "10:00"),
            ride("0", A, D, "09:05", "10:00"),
            ride("walk", B, D, "08:55", "10:00"),
            ride("via", A, C, "08:50", "09:30"),
            ride("end", C, D, "09:35", "10:00"),
            chosen);
    for (var order : List.of(rides, rides.reversed())) {
      var t = new Timetable(order, List.of(new Transfer(A, B, Duration.ofMinutes(1))));
      assertEquals(new Journey(at("10:00"), List.of(chosen)), router().route(t, request("08:40")));
    }
  }
}
