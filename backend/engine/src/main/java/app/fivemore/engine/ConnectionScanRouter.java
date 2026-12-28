package app.fivemore.engine;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.EarliestArrivalRouter.Result;
import app.fivemore.engine.EarliestArrivalRouter.Unavailable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reusable departure-ordered index. Mutable query state lives in one Scan per start. */
public final class ConnectionScanRouter {
  private static final Comparator<Connection> ORDER =
      Comparator.comparing(Connection::departure)
          .thenComparing(Connection::tripId)
          .thenComparing(Connection::arrival);
  private final List<Connection> connections;
  private final Map<Stop, Duration> changes = new HashMap<>();
  private final Map<Stop, List<Transfer>> walks = new HashMap<>();
  private final Map<Connection, Connection> previous = new HashMap<>();

  public ConnectionScanRouter(Timetable timetable) {
    connections = timetable.connections().stream().sorted(ORDER).toList();
    var last = new HashMap<String, Connection>();
    for (var c : connections) {
      var prev = last.put(c.tripId(), c);
      if (prev == null) continue;
      if (!prev.to().equals(c.from())
          || prev.arrival().isAfter(c.departure())
          || prev.departure().equals(c.departure()))
        throw new IllegalArgumentException("Ambiguous trip sequence: " + c.tripId());
      previous.put(c, prev);
    }
    for (var t : timetable.transfers()) {
      if (t.from().equals(t.to()))
        changes.merge(t.from(), t.duration(), (a, b) -> a.compareTo(b) < 0 ? a : b);
      else walks.computeIfAbsent(t.from(), k -> new ArrayList<>()).add(t);
    }
  }

  public Result route(Request request) {
    return new Scan(request).run();
  }

  // A later arrival with fewer changes can still win a tie after boarding the same train.
  private record Label(Instant time, int boardings, Duration walking, List<Connection> rides) {
    Label walk(Duration d) {
      return new Label(time.plus(d), boardings, walking.plus(d), rides);
    }

    Label ride(Connection c, boolean staying) {
      var path = new ArrayList<>(rides);
      path.add(c);
      return new Label(c.arrival(), boardings + (staying ? 0 : 1), walking, path);
    }

    int preference(Label b) {
      int d = Integer.compare(boardings, b.boardings);
      if (d == 0) d = walking.compareTo(b.walking);
      if (d == 0 && !rides.isEmpty())
        d = rides.getFirst().departure().compareTo(b.rides.getFirst().departure());
      for (int i = 0; d == 0 && i < Math.min(rides.size(), b.rides.size()); i++) {
        var x = rides.get(i);
        var y = b.rides.get(i);
        d = x.tripId().compareTo(y.tripId());
        if (d == 0) d = x.departure().compareTo(y.departure());
      }
      return d == 0 ? Integer.compare(rides.size(), b.rides.size()) : d;
    }

    boolean dominates(Label b) {
      return !time.isAfter(b.time) && preference(b) <= 0;
    }
  }

  private final class Scan {
    private final Request request;
    private final Map<Stop, List<Label>> ready = new HashMap<>();
    private final Map<Connection, Label> onboard = new HashMap<>();
    private Label best;

    Scan(Request request) {
      this.request = request;
    }

    Result run() {
      arrive(
          request.origin(),
          new Label(request.departure().plus(request.access()), 0, Duration.ZERO, List.of()));
      for (int i = 0; i < connections.size(); ) {
        Instant time = connections.get(i).departure();
        if (time.isAfter(request.cutoff()) || (best != null && time.isAfter(best.time))) break;
        int end = i + 1;
        while (end < connections.size() && connections.get(end).departure().equals(time)) end++;
        // Zero-duration rides may make other connections at this timestamp reachable.
        boolean repeat;
        do {
          repeat = false;
          for (int j = i; j < end; j++) {
            var c = connections.get(j);
            if (relax(c) && c.arrival().equals(time)) repeat = true;
          }
        } while (repeat);
        i = end;
      }
      return best == null
          ? Unavailable.NO_JOURNEY_BY_CUTOFF
          : new Journey(best.time.plus(request.egress()), best.rides);
    }

    boolean relax(Connection c) {
      if (c.arrival().isAfter(request.cutoff())) return false;
      Label through = onboard.get(previous.get(c));
      Label choice = through == null ? null : through.ride(c, true);
      if (c.pickupAllowed()) {
        Label earliest = null;
        for (Label l : ready.getOrDefault(c.from(), List.of())) {
          if (!l.time.isAfter(c.departure()) && (earliest == null || l.preference(earliest) < 0))
            earliest = l;
        }
        if (earliest != null) {
          Label boarded = earliest.ride(c, false);
          if (choice == null || boarded.preference(choice) < 0) choice = boarded;
        }
      }
      if (choice == null) return false;
      var old = onboard.get(c);
      if (old != null && old.dominates(choice)) return false;
      onboard.put(c, choice);
      if (c.dropOffAllowed()) arrive(c.to(), choice);
      return true;
    }

    void arrive(Stop stop, Label l) {
      finish(stop, l);
      offer(stop, l.boardings == 0 ? l : l.walk(changes.getOrDefault(stop, Duration.ZERO)));
      if (!walks.containsKey(stop)) return;
      // Cross-platform edges already include the interchange; do not add a self-transfer too.
      var distances = new HashMap<Stop, Duration>();
      distances.put(stop, Duration.ZERO);
      var pending = new ArrayDeque<Stop>();
      pending.add(stop);
      while (!pending.isEmpty()) {
        var from = pending.remove();
        for (var edge : walks.getOrDefault(from, List.of())) {
          var distance = distances.get(from).plus(edge.duration());
          var old = distances.get(edge.to());
          if (old != null && distance.compareTo(old) >= 0) continue;
          distances.put(edge.to(), distance);
          pending.add(edge.to());
          var reached = l.walk(distance);
          finish(edge.to(), reached);
          offer(edge.to(), reached);
        }
      }
    }

    void finish(Stop stop, Label l) {
      if (stop.equals(request.destination())
          && !l.time.plus(request.egress()).isAfter(request.cutoff())
          && (best == null || l.time.isBefore(best.time) || l.dominates(best))) best = l;
    }

    void offer(Stop stop, Label l) {
      var frontier = ready.computeIfAbsent(stop, k -> new ArrayList<>());
      for (var old : frontier) if (old.dominates(l)) return;
      frontier.removeIf(l::dominates);
      frontier.add(l);
    }
  }
}
