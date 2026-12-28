package app.fivemore.engine;

import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Run after test compilation; no provider, account or real commute needed. */
public final class ReceiptDemo {
  private ReceiptDemo() {}

  public static void main(String[] args) {
    var time = DateTimeFormatter.ISO_LOCAL_TIME.withZone(ZoneOffset.UTC);
    var fixture = SixthMinute.TIMETABLE;
    var walk = fixture.transfers().getFirst();
    System.out.println("ato5 | Fictional morning, 08:00 UTC | 12 departure times");
    for (int minutes : new int[] {3, 4}) {
      var transfer = new Transfer(walk.from(), walk.to(), Duration.ofMinutes(minutes));
      var p =
          DepartureProfile.simulate(
              new Timetable(fixture.connections(), java.util.List.of(transfer)),
              SixthMinute.request("08:00"),
              12);
      var cliff = p.worstCliff().orElseThrow();
      System.out.printf(
          "%nTransfer: %d min | free window: %d min | +5 tax: %d min | cliff: %s (+%d min)%n",
          minutes,
          p.freeWindow(0).orElseThrow().freeMinutes(),
          p.tax(0, 5).orElseThrow().toMinutes(),
          time.format(cliff.after().departure()),
          cliff.penalty().toMinutes());
      System.out.println(cliff.explain());
    }
  }
}
