package app.fivemore.engine;

import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exhaustive reference for tiny, fully timed networks. Not intended for an entire city feed. */
public final class ReferenceRouter implements EarliestArrivalRouter {
  private static final Comparator<Connection> SEGMENT_ORDER =
      Comparator.comparing(Connection::tripId)
          .thenComparing(Connection::departure)
          .thenComparing(Connection::arrival)
          .thenComparing(c -> c.from().id())
          .thenComparing(c -> c.to().id());

  @Override
  public Result route(Timetable timetable, Request request) {
    return new Search(timetable, request).run();
  }

  private record Candidate(Journey journey, int boardings, Duration walking) {
    private static final Comparator<Candidate> ORDER =
        Comparator.comparing((Candidate c) -> c.journey.arrival())
            .thenComparingInt(Candidate::boardings)
            .thenComparing(Candidate::walking)
            .thenComparing(c ->
                c.journey.rides().isEmpty()
                    ? Instant.MIN
                    : c.journey.rides().getFirst().departure())
            .thenComparing((a, b) ->
                java.util.Arrays.compare(
                    a.journey.rides().toArray(Connection[]::new),
                    b.journey.rides().toArray(Connection[]::new),
                    SEGMENT_ORDER));
  }

  private static final class Search {
    private final Request request;
    private final Map<Stop, List<Connection>> departures = new HashMap<>();
    private final Map<Stop, List<Transfer>> walks = new HashMap<>();
    private final Map<Stop, Duration> changeTime = new HashMap<>();
    private final Map<Connection, Connection> continuation = new HashMap<>();
    private final List<Connection> rides = new ArrayList<>();
    private Candidate best;

    Search(Timetable timetable, Request request) {
      this.request = request;
      for (Transfer transfer : timetable.transfers()) {
        if (transfer.from().equals(transfer.to())) {
          changeTime.merge(
              transfer.from(), transfer.duration(), (a, b) -> a.compareTo(b) <= 0 ? a : b);
        } else {
          walks.computeIfAbsent(transfer.from(), ignored -> new ArrayList<>()).add(transfer);
        }
      }
      // One dated trip is one continuous chain. Reject ambiguous ordering instead of inventing it.
      Connection previous = null;
      for (Connection c : timetable.connections().stream().sorted(SEGMENT_ORDER).toList()) {
        departures.computeIfAbsent(c.from(), ignored -> new ArrayList<>()).add(c);
        if (previous != null && previous.tripId().equals(c.tripId())) {
          if (!previous.to().equals(c.from())
              || c.departure().isBefore(previous.arrival())
              || c.departure().equals(previous.departure())) {
            throw new IllegalArgumentException("Ambiguous trip sequence: " + c.tripId());
          }
          continuation.put(previous, c);
        }
        previous = c;
      }
    }

    Result run() {
      visit(
          request.origin(),
          request.departure().plus(request.access()),
          0,
          Duration.ZERO,
          new HashSet<>());
      return best == null ? Unavailable.NO_JOURNEY_BY_CUTOFF : best.journey();
    }

    private void visit(Stop stop, Instant time, int boardings, Duration walking, Set<Stop> walked) {
      if (time.isAfter(request.cutoff())
          || (best != null && time.isAfter(best.journey().arrival()))) return;
      if (stop.equals(request.destination())) {
        Instant arrival = time.plus(request.egress());
        if (!arrival.isAfter(request.cutoff())) {
          var candidate = new Candidate(new Journey(arrival, rides), boardings, walking);
          if (best == null || Candidate.ORDER.compare(candidate, best) < 0) best = candidate;
        }
        return;
      }
      // A same-platform minimum applies only when changing vehicles, not on initial access,
      // after a full inter-platform walk, or while staying on board.
      Duration change =
          boardings > 0 && walked.isEmpty()
              ? changeTime.getOrDefault(stop, Duration.ZERO)
              : Duration.ZERO;
      Instant ready = time.plus(change);
      for (Connection c : departures.getOrDefault(stop, List.of())) {
        // The on-board loop already covers this continuation without an extra boarding.
        if (!rides.isEmpty() && c.equals(continuation.get(rides.getLast()))) continue;
        if (c.pickupAllowed() && !c.departure().isBefore(ready) && !rides.contains(c)) {
          board(c, boardings + 1, walking.plus(change));
        }
      }
      // A nonnegative walking cycle never improves an itinerary. Reset this set after each ride.
      walked.add(stop);
      for (Transfer edge : walks.getOrDefault(stop, List.of())) {
        if (!walked.contains(edge.to())) {
          visit(
              edge.to(),
              time.plus(edge.duration()),
              boardings,
              walking.plus(edge.duration()),
              walked);
        }
      }
      walked.remove(stop);
    }

    private void board(Connection first, int boardings, Duration walking) {
      int initialSize = rides.size();
      for (Connection c = first; c != null; c = continuation.get(c)) {
        if (c.arrival().isAfter(request.cutoff()) || rides.contains(c)) break;
        rides.add(c);
        // No pickup or drop-off is needed at an intermediate stop when staying on board.
        if (c.dropOffAllowed()) visit(c.to(), c.arrival(), boardings, walking, new HashSet<>());
      }
      rides.subList(initialSize, rides.size()).clear();
    }
  }
}
