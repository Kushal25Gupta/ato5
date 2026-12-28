package app.fivemore.engine;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.EarliestArrivalRouter.Result;
import app.fivemore.engine.EarliestArrivalRouter.Unavailable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Isolated single-trip delay overlay. Holds all other trips, transfers, access/egress and cutoff
 * fixed; never mutates the baseline timetable or causes external side effects.
 */
public final class DelayScenario {
  private DelayScenario() {}

  public enum Outcome {
    EARLIER,
    LATER,
    EQUAL,
    GAINED_SERVICE,
    LOST_SERVICE,
    UNKNOWN
  }

  public record ShiftedSegment(Connection before, Connection after) {}

  public record StopCall(Stop stop, Instant departure) {}

  public record Overlay(
      Timetable timetable,
      String tripId,
      Stop fromStop,
      Duration delay,
      List<StopCall> tripStops,
      List<ShiftedSegment> shifted) {}

  public record TransferChange(String baselineTrip, String delayedTrip, Stop atStop) {}

  public record Comparison(
      Instant departure,
      Outcome outcome,
      Result baseline,
      Result delayed,
      Long changeSeconds,
      TransferChange changedTransfer) {}

  public record Summary(
      int possible,
      int matchedFinite,
      int earlier,
      int later,
      int equal,
      int gainedService,
      int lostService,
      int unknown,
      long gainedSeconds,
      long lostSeconds,
      long netSavedSeconds) {}

  public record ResultPair(
      Overlay overlay,
      DepartureProfile baseline,
      DepartureProfile delayed,
      Summary summary,
      List<Comparison> comparisons) {}

  private static final Comparator<IndexedConnection> CHRONO =
      Comparator.comparing((IndexedConnection ic) -> ic.connection.departure())
          .thenComparing(ic -> ic.connection.arrival())
          .thenComparing(ic -> ic.connection.from().id())
          .thenComparing(ic -> ic.connection.to().id())
          .thenComparingInt(ic -> ic.index);

  private record IndexedConnection(int index, Connection connection) {}

  /**
   * Logically clone one pinned timetable and shift one trip from {@code fromStop} onward (or from
   * its first chronological segment when {@code fromStop} is null).
   */
  public static Overlay overlay(
      Timetable baseline, String tripId, Stop fromStop, Duration delay) {
    Objects.requireNonNull(baseline, "Baseline timetable required");
    Objects.requireNonNull(delay, "Delay required");
    if (tripId == null || tripId.isBlank()) {
      throw new IllegalArgumentException("Trip ID is blank");
    }
    if (delay.isNegative()) {
      throw new IllegalArgumentException("Delay must be nonnegative");
    }
    var rides = baseline.connections();
    var matching = new ArrayList<IndexedConnection>();
    for (int i = 0; i < rides.size(); i++) {
      var c = rides.get(i);
      if (c.tripId().equals(tripId)) {
        matching.add(new IndexedConnection(i, c));
      }
    }
    if (matching.isEmpty()) {
      throw new IllegalArgumentException("Unknown trip in snapshot: " + tripId);
    }
    matching.sort(CHRONO);
    var tripStops =
        matching.stream()
            .map(ic -> new StopCall(ic.connection.from(), ic.connection.departure()))
            .toList();
    int startIndex = 0;
    Stop resolvedFrom;
    if (fromStop == null) {
      resolvedFrom = matching.getFirst().connection.from();
    } else {
      startIndex = -1;
      for (int i = 0; i < matching.size(); i++) {
        if (matching.get(i).connection.from().equals(fromStop)) {
          startIndex = i;
          break;
        }
      }
      if (startIndex < 0) {
        throw new IllegalArgumentException(
            "Trip " + tripId + " does not depart from stop " + fromStop.id());
      }
      resolvedFrom = fromStop;
    }

    Map<Integer, Connection> replacements = new HashMap<>();
    var shifted = new ArrayList<ShiftedSegment>();
    for (int i = startIndex; i < matching.size(); i++) {
      var ic = matching.get(i);
      var before = ic.connection;
      var after =
          new Connection(
              before.tripId(),
              before.from(),
              before.to(),
              before.departure().plus(delay),
              before.arrival().plus(delay),
              before.pickupAllowed(),
              before.dropOffAllowed());
      replacements.put(ic.index, after);
      shifted.add(new ShiftedSegment(before, after));
    }

    var cloned = new ArrayList<Connection>(rides.size());
    for (int i = 0; i < rides.size(); i++) {
      cloned.add(replacements.getOrDefault(i, rides.get(i)));
    }
    return new Overlay(
        new Timetable(cloned, baseline.transfers()),
        tripId,
        resolvedFrom,
        delay,
        List.copyOf(tripStops),
        List.copyOf(shifted));
  }

  /** Recompute paired profiles under identical departure window, walks, transfers and cutoff. */
  public static ResultPair compare(
      Timetable baseline,
      Request first,
      int minutes,
      String tripId,
      Stop fromStop,
      Duration delay) {
    var baseProfile = DepartureProfile.simulate(baseline, first, minutes);
    return compare(baseProfile, baseline, first, minutes, tripId, fromStop, delay);
  }

  /** Reuse an already-computed baseline profile for the exact same timetable and request. */
  public static ResultPair compare(
      DepartureProfile baseProfile,
      Timetable baseline,
      Request first,
      int minutes,
      String tripId,
      Stop fromStop,
      Duration delay) {
    var ov = overlay(baseline, tripId, fromStop, delay);
    var delayedProfile = DepartureProfile.simulate(ov.timetable(), first, minutes);
    var baseSamples = baseProfile.samples();
    var delayedSamples = delayedProfile.samples();
    if (baseSamples.size() != delayedSamples.size()) {
      throw new IllegalStateException("Baseline and delayed profiles must align");
    }

    int earlier = 0, later = 0, equal = 0, gainedService = 0, lostService = 0, unknown = 0;
    long gainedSeconds = 0, lostSeconds = 0;
    var comparisons = new ArrayList<Comparison>(baseSamples.size());
    for (int i = 0; i < baseSamples.size(); i++) {
      var b = baseSamples.get(i);
      var d = delayedSamples.get(i);
      if (!b.departure().equals(d.departure())) {
        throw new IllegalStateException("Mismatched departure instant at index " + i);
      }
      Outcome outcome;
      Long changeSeconds = null;
      TransferChange change = null;
      if (b.result() instanceof Journey bj && d.result() instanceof Journey dj) {
        long diff = Duration.between(bj.arrival(), dj.arrival()).toSeconds();
        changeSeconds = diff;
        if (diff < 0) {
          outcome = Outcome.EARLIER;
          earlier++;
          gainedSeconds += -diff;
        } else if (diff > 0) {
          outcome = Outcome.LATER;
          later++;
          lostSeconds += diff;
        } else {
          outcome = Outcome.EQUAL;
          equal++;
        }
        change = detectChange(bj, dj);
      } else if (b.result() == Unavailable.NO_JOURNEY_BY_CUTOFF
          && d.result() instanceof Journey) {
        outcome = Outcome.GAINED_SERVICE;
        gainedService++;
      } else if (b.result() instanceof Journey
          && d.result() == Unavailable.NO_JOURNEY_BY_CUTOFF) {
        outcome = Outcome.LOST_SERVICE;
        lostService++;
      } else {
        outcome = Outcome.UNKNOWN;
        unknown++;
      }
      comparisons.add(
          new Comparison(b.departure(), outcome, b.result(), d.result(), changeSeconds, change));
    }

    var summary =
        new Summary(
            baseSamples.size(),
            earlier + later + equal,
            earlier,
            later,
            equal,
            gainedService,
            lostService,
            unknown,
            gainedSeconds,
            lostSeconds,
            gainedSeconds - lostSeconds);
    return new ResultPair(ov, baseProfile, delayedProfile, summary, List.copyOf(comparisons));
  }

  private record RideLeg(String tripId, Stop from, Stop to) {}

  private static List<RideLeg> collapse(Journey journey) {
    var rides = journey.rides();
    var legs = new ArrayList<RideLeg>();
    for (int i = 0; i < rides.size(); ) {
      var first = rides.get(i++);
      while (i < rides.size() && rides.get(i).tripId().equals(first.tripId())) i++;
      legs.add(new RideLeg(first.tripId(), first.from(), rides.get(i - 1).to()));
    }
    return legs;
  }

  private static TransferChange detectChange(Journey baseline, Journey delayed) {
    var a = collapse(baseline);
    var b = collapse(delayed);
    int limit = Math.min(a.size(), b.size());
    for (int i = 0; i < limit; i++) {
      if (!a.get(i).tripId.equals(b.get(i).tripId)) {
        return new TransferChange(a.get(i).tripId, b.get(i).tripId, b.get(i).from);
      }
    }
    if (a.size() != b.size()) {
      String bt = a.size() > limit ? a.get(limit).tripId : "none";
      String dt = b.size() > limit ? b.get(limit).tripId : "none";
      Stop stop = b.size() > limit ? b.get(limit).from : a.get(limit).from;
      return new TransferChange(bt, dt, stop);
    }
    return null;
  }
}
