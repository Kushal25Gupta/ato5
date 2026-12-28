package app.fivemore.service;

import app.fivemore.engine.Timetable.Connection;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeEvent;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** Applies one trip atomically: empty means unsupported or inconsistent, not on time. */
final class LirrOverlay {
  private LirrOverlay() {}

  static List<Connection> revise(List<Connection> trip, TripUpdate update) {
    trip.sort(Comparator.comparing(Connection::departure));
    int n = trip.size();
    // The importer clips to a time window and does not retain GTFS stop_sequence. Never
    // interpret a sequence as an array index or guess which occurrence of a stop is meant.
    var positions = new HashMap<String, Integer>();
    positions.put(trip.getFirst().from().id(), 0);
    for (int i = 0; i < n; i++) {
      if (positions.put(trip.get(i).to().id(), i + 1) != null) return List.of();
    }
    var calls = new StopTimeUpdate[n + 1];
    int previous = -1, sequence = -1;
    for (var stop : update.getStopTimeUpdateList()) {
      Integer at = positions.get("LI:" + stop.getStopId());
      if (at == null
          || at <= previous
          || stop.hasStopTimeProperties()
          || stop.getUnknownFields().hasField(StopTimeUpdate.SCHEDULE_RELATIONSHIP_FIELD_NUMBER))
        return List.of();
      if (stop.hasStopSequence()) {
        if (stop.getStopSequence() <= sequence) return List.of();
        sequence = stop.getStopSequence();
      }
      calls[at] = stop;
      previous = at;
    }

    long delay = update.getDelay();
    boolean evidence = update.hasDelay();
    boolean pickup = false;
    Instant departure = null;
    var revised = new ArrayList<Connection>();
    for (int i = 0; i <= n; i++) {
      Connection in = i == 0 ? null : trip.get(i - 1);
      Connection out = i == n ? null : trip.get(i);
      StopTimeUpdate call = calls[i];
      boolean skip = false;
      long arrivalDelay = delay;
      if (call != null) {
        switch (call.getScheduleRelationship()) {
          case NO_DATA -> {
            if (call.hasArrival() || call.hasDeparture()) return List.of();
            delay = arrivalDelay = 0; // No upstream prediction propagates past this stop.
          }
          case SKIPPED -> {
            skip = true;
            evidence = true;
          }
          case SCHEDULED -> {
            if (!call.hasArrival() && !call.hasDeparture()) return List.of();
            if (call.hasArrival()) {
              arrivalDelay = delay(call.getArrival(), in != null ? in.arrival() : out.departure());
              evidence = true;
            }
            delay = arrivalDelay;
            if (call.hasDeparture()) {
              delay = delay(call.getDeparture(), out != null ? out.departure() : in.arrival());
              if (!call.hasArrival()) arrivalDelay = delay;
              evidence = true;
            }
          }
          default -> {
            return List.of();
          }
        }
      }
      // Reject corrupt or cross-day estimates rather than clamping them into usable trips.
      if (!reasonable(delay) || !reasonable(arrivalDelay)) return List.of();
      Instant next = out == null ? null : out.departure().plusSeconds(delay);
      if (in != null) {
        Instant arrival = in.arrival().plusSeconds(arrivalDelay);
        if (arrival.isBefore(departure)
            || (next != null && (arrival.isAfter(next) || !next.isAfter(departure))))
          return List.of();
        revised.add(
            new Connection(
                in.tripId(),
                in.from(),
                in.to(),
                departure,
                arrival,
                pickup,
                in.dropOffAllowed() && !skip));
      }
      departure = next;
      pickup = out != null && out.pickupAllowed() && !skip;
    }
    return evidence ? revised : List.of();
  }

  private static long delay(StopTimeEvent event, Instant scheduled) {
    // The GTFS-RT absolute time takes precedence when the feed supplies both fields.
    if (event.hasTime()) return event.getTime() - scheduled.getEpochSecond();
    return event.hasDelay() ? event.getDelay() : Long.MAX_VALUE;
  }

  private static boolean reasonable(long seconds) {
    return seconds >= -6 * 3600 && seconds <= 6 * 3600;
  }
}
