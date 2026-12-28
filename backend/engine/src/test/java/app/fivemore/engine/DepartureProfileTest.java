package app.fivemore.engine;

import static app.fivemore.engine.SixthMinute.EXPECTED;
import static app.fivemore.engine.SixthMinute.TIMETABLE;
import static app.fivemore.engine.SixthMinute.at;
import static app.fivemore.engine.SixthMinute.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.fivemore.engine.DepartureProfile.Counts;
import app.fivemore.engine.DepartureProfile.Window;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class DepartureProfileTest {
  private static DepartureProfile run(Timetable timetable) {
    return DepartureProfile.simulate(timetable, request("08:00"), 12);
  }

  private static Timetable change(String id, UnaryOperator<Connection> update) {
    var rides =
        TIMETABLE.connections().stream()
            .map(c -> c.tripId().equals(id) ? update.apply(c) : c)
            .toList();
    return new Timetable(rides, TIMETABLE.transfers());
  }

  private static Timetable without(String id) {
    return new Timetable(
        TIMETABLE.connections().stream().filter(c -> !c.tripId().equals(id)).toList(),
        TIMETABLE.transfers());
  }

  @Test
  void f01ProfileAndF06OutOfWindow() {
    var p = run(TIMETABLE);
    assertEquals(new Counts(11, 11, 10, 0), p.counts(1));
    assertEquals(new Counts(7, 7, 2, 0), p.counts(5));
    assertEquals(new Window(5, false), p.freeWindow(0).orElseThrow());
    assertEquals(new Window(5, true), p.freeWindow(6).orElseThrow());
    assertEquals(Duration.ZERO, p.tax(0, 5).orElseThrow());
    assertEquals(Duration.ofMinutes(21), p.tax(0, 6).orElseThrow());
    assertTrue(p.tax(9, 5).isEmpty());
    var cliff = p.worstCliff().orElseThrow();
    assertEquals(at("08:06"), cliff.after().departure());
    assertEquals(Duration.ofMinutes(21), cliff.penalty());
    assertTrue(cliff.explain().contains("F2"));
    assertTrue(cliff.explain().contains("G2"));
  }

  @Test
  void f02LongerTransferMovesCliff() {
    var edge = TIMETABLE.transfers().getFirst();
    var p =
        run(
            new Timetable(
                TIMETABLE.connections(),
                List.of(new Transfer(edge.from(), edge.to(), Duration.ofMinutes(4)))));
    assertEquals(at("08:01"), p.worstCliff().orElseThrow().after().departure());
  }

  @Test
  void f03MissingServiceIsNotFree() {
    var p = run(without("G2"));
    assertEquals(new Counts(11, 5, 5, 1), p.counts(1));
    assertTrue(p.tax(5, 1).isEmpty());
    assertTrue(p.worstCliff().isEmpty());
    assertTrue(p.freeWindow(6).isEmpty());
    assertTrue(p.samples().getLast().margin(at("09:00")).isEmpty());
  }

  @Test
  void f04EarlierDepartureWaitsForNextFeeder() {
    assertEquals(EXPECTED.get("08:05"), run(without("F1")).samples().getFirst().result());
  }

  @Test
  void f05DeadlineMarginIsIndependentOfPenalty() {
    var p = run(TIMETABLE);
    assertEquals(
        6,
        p.samples().stream()
            .filter(s -> !s.margin(at("09:00")).orElseThrow().isNegative())
            .count());
    assertTrue(
        p.samples().stream().allMatch(s -> !s.margin(at("09:15")).orElseThrow().isNegative()));
    assertEquals(Duration.ZERO, p.samples().getFirst().margin(at("08:52")).orElseThrow());
    assertEquals(Duration.ofMinutes(21), p.worstCliff().orElseThrow().penalty());
  }

  @Test
  void f07DelayEliminatesCliffAndF15NetSavings() {
    var shifted =
        run(
            change(
                "G1",
                c ->
                    new Connection(
                        c.tripId(),
                        c.from(),
                        c.to(),
                        c.departure().plusSeconds(420),
                        c.arrival().plusSeconds(420),
                        true,
                        true)));
    var original = run(TIMETABLE);
    assertTrue(shifted.worstCliff().isEmpty());
    long saved = 0;
    for (int i = 0; i < 12; i++) {
      var before = (Journey) original.samples().get(i).result();
      var after = (Journey) shifted.samples().get(i).result();
      assertEquals(at("08:59"), after.arrival());
      saved += Duration.between(after.arrival(), before.arrival()).toMinutes();
    }
    assertEquals(42, saved);
  }

  @Test
  void f10CannotExitAtRestrictedDestination() {
    var p =
        run(
            change(
                "G1",
                c ->
                    new Connection(
                        c.tripId(), c.from(), c.to(), c.departure(), c.arrival(), true, false)));
    for (var s : p.samples()) assertEquals(at("09:13"), ((Journey) s.result()).arrival());
  }

  @Test
  void equalCliffsSelectFirstAndCountBoth() {
    var r = request("08:00");
    var rides =
        List.of("08:05", "08:06", "08:07").stream()
            .map(time ->
                new Connection(
                    time,
                    r.origin(),
                    r.destination(),
                    at(time),
                    at(time).plusSeconds(120),
                    true,
                    true))
            .toList();
    var p = DepartureProfile.simulate(new Timetable(rides, List.of()), r, 3);
    assertEquals(2, p.worstCliff().orElseThrow().ties());
    assertEquals(at("08:01"), p.worstCliff().orElseThrow().after().departure());
  }

  @Test
  void rejectsInvalidWindowAndSnooze() {
    assertThrows(
        IllegalArgumentException.class,
        () -> DepartureProfile.simulate(TIMETABLE, request("08:00"), 181));
    assertThrows(IllegalArgumentException.class, () -> run(TIMETABLE).tax(0, 0));
  }
}
