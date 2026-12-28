package app.fivemore.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ConnectionScanRouterTest extends RouterContract {
  @Override
  EarliestArrivalRouter router() {
    return (table, request) -> new ConnectionScanRouter(table).route(request);
  }

  @Test
  void matchesReferenceOnGeneratedNetworks() {
    var oracle = new ReferenceRouter();
    var stops = List.of(new Stop("A"), new Stop("B"), new Stop("C"), new Stop("D"));
    for (int seed = 0; seed < 250; seed++) {
      var random = new Random(seed);
      var connections = new ArrayList<Connection>();
      for (int i = 0; i < 10; i++) {
        int from = random.nextInt(4), to = (from + 1 + random.nextInt(3)) % 4;
        var start = Instant.EPOCH.plusSeconds(random.nextInt(12) * 60L);
        connections.add(
            new Connection(
                "T" + i,
                stops.get(from),
                stops.get(to),
                start,
                start.plusSeconds(random.nextInt(4) * 60L),
                random.nextInt(6) != 0,
                random.nextInt(6) != 0));
      }
      Collections.shuffle(connections, random);
      var table =
          new Timetable(
              connections,
              List.of(
                  new Transfer(
                      stops.get(1), stops.get(2), Duration.ofSeconds(random.nextInt(3) * 60)),
                  new Transfer(stops.get(2), stops.get(1), Duration.ZERO),
                  new Transfer(stops.get(1), stops.get(1), Duration.ofMinutes(2))));
      var scan = new ConnectionScanRouter(table);
      for (int i = 0; i < 8; i++) {
        var r =
            new Request(
                stops.get(0),
                stops.get(3),
                Instant.EPOCH.plusSeconds(i * 60L),
                Instant.EPOCH.plusSeconds(720),
                Duration.ZERO,
                Duration.ofMinutes(1));
        assertEquals(oracle.route(table, r), scan.route(r), "seed=" + seed + " start=" + i);
      }
    }
  }

  @Test
  void invalidSameTripContinuationCannotTeleport() {
    var a = new Stop("A");
    var b = new Stop("B");
    var one =
        new Connection("same", a, b, Instant.EPOCH, Instant.EPOCH.plusSeconds(60), true, true);
    var two =
        new Connection(
            "same",
            a,
            b,
            Instant.EPOCH.plusSeconds(120),
            Instant.EPOCH.plusSeconds(180),
            true,
            true);
    assertThrows(
        IllegalArgumentException.class,
        () -> new ConnectionScanRouter(new Timetable(List.of(one, two), List.of())));
  }

  @Test
  void throughRideAndRestrictedStopsMatchOracle() {
    var a = new Stop("A");
    var b = new Stop("B");
    var c = new Stop("C");
    var d = new Stop("D");
    var table =
        new Timetable(
            List.of(
                new Connection(
                    "Z", a, b, Instant.EPOCH, Instant.EPOCH.plusSeconds(40), true, false),
                new Connection(
                    "Z",
                    b,
                    c,
                    Instant.EPOCH.plusSeconds(50),
                    Instant.EPOCH.plusSeconds(60),
                    false,
                    true),
                new Connection(
                    "A",
                    c,
                    d,
                    Instant.EPOCH.plusSeconds(60),
                    Instant.EPOCH.plusSeconds(61),
                    true,
                    true)),
            List.of(new Transfer(b, b, Duration.ofMinutes(5))));
    var scan = new ConnectionScanRouter(table);
    for (var origin : List.of(a, b, c))
      for (var destination : List.of(b, c, d)) {
        var r =
            new Request(
                origin,
                destination,
                Instant.EPOCH,
                Instant.EPOCH.plusSeconds(61),
                Duration.ZERO,
                Duration.ZERO);
        assertEquals(new ReferenceRouter().route(table, r), scan.route(r));
      }
  }
}
