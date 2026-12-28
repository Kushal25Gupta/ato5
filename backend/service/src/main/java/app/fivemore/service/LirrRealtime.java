package app.fivemore.service;

import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** On-demand public trip updates. No rider input, credentials or raw feed archive. */
final class LirrRealtime {
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final int MAX_AGE_SECONDS = 60;
  private static final int REFRESH_SECONDS = 20;

  /** A matched trip may have estimates at only some stops. All other times remain scheduled. */
  record Snapshot(
      Timetable timetable,
      String status,
      Instant feedTimestamp,
      Set<String> updatedTrips,
      int cancelledTrips,
      int ignoredUpdates) {
    Snapshot {
      updatedTrips = Set.copyOf(updatedTrips);
    }
  }

  interface Source {
    byte[] fetch() throws IOException, InterruptedException;
  }

  private static final class Mta implements Source {
    private final HttpClient http =
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final HttpRequest request =
        HttpRequest.newBuilder(
                URI.create(
                    "https://api-endpoint.mta.info/Dataservice/mtagtfsfeeds/lirr%2Fgtfs-lirr"))
            .timeout(Duration.ofSeconds(5))
            .GET()
            .build();

    @Override
    public byte[] fetch() throws IOException, InterruptedException {
      var result = http.send(request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), 2_000_000));
      if (result.statusCode() != 200) throw new IOException("No LIRR update");
      return result.body();
    }
  }

  private record Feed(Instant timestamp, List<TripUpdate> updates, String failure) {}

  private static final Feed UNAVAILABLE = new Feed(null, List.of(), "UNAVAILABLE");
  private final Clock clock;
  private final Source source;
  private Instant nextFetch = Instant.MIN;
  private Feed cached;

  LirrRealtime() {
    this(Clock.systemUTC(), new Mta());
  }

  LirrRealtime(Clock clock, Source source) {
    this.clock = clock;
    this.source = source;
  }

  // Single flight across simultaneous simulations, including a cooldown after failures.
  private synchronized Feed fetch() {
    if (clock.instant().isBefore(nextFetch)) return cached;
    try {
      cached = parse(FeedMessage.parseFrom(source.fetch()), clock.instant());
    } catch (IOException | DateTimeException e) {
      cached = UNAVAILABLE;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return UNAVAILABLE;
    }
    nextFetch = clock.instant().plusSeconds(REFRESH_SECONDS);
    return cached;
  }

  private static Feed parse(FeedMessage message, Instant now) {
    var header = message.getHeader();
    if (header.getTimestamp() <= 0
        || !header.getGtfsRealtimeVersion().equals("2.0")
        || header.getIncrementality() != FeedHeader.Incrementality.FULL_DATASET
        || header.getUnknownFields().hasField(FeedHeader.INCREMENTALITY_FIELD_NUMBER))
      return UNAVAILABLE;
    Instant timestamp = Instant.ofEpochSecond(header.getTimestamp());
    if (timestamp.isAfter(now)) return new Feed(timestamp, List.of(), "FUTURE");
    if (timestamp.isBefore(now.minusSeconds(MAX_AGE_SECONDS)))
      return new Feed(timestamp, List.of(), "STALE");
    var updates = new ArrayList<TripUpdate>();
    for (var entity : message.getEntityList()) {
      if (entity.getIsDeleted()) return UNAVAILABLE; // Only valid in differential feeds.
      if (entity.hasTripUpdate()) updates.add(entity.getTripUpdate());
    }
    return new Feed(timestamp, List.copyOf(updates), null);
  }

  Snapshot apply(Timetable scheduled, LocalDate serviceDay) {
    if (!LocalDate.now(clock.withZone(NEW_YORK)).equals(serviceDay))
      return new Snapshot(scheduled, "NOT_TODAY", null, Set.of(), 0, 0);
    Feed feed = fetch();
    Instant now = clock.instant();
    if (!LocalDate.ofInstant(now, NEW_YORK).equals(serviceDay))
      return new Snapshot(scheduled, "NOT_TODAY", null, Set.of(), 0, 0);
    if (feed.failure != null)
      return new Snapshot(scheduled, feed.failure, feed.timestamp, Set.of(), 0, 0);
    if (feed.timestamp.isBefore(now.minusSeconds(MAX_AGE_SECONDS)) || feed.timestamp.isAfter(now))
      return new Snapshot(
          scheduled,
          feed.timestamp.isAfter(now) ? "FUTURE" : "STALE",
          feed.timestamp,
          Set.of(),
          0,
          0);

    String day = serviceDay.format(DateTimeFormatter.BASIC_ISO_DATE);
    String prefix = "LI:" + serviceDay + ":";
    var candidates = new HashMap<String, TripUpdate>();
    var duplicates = new HashSet<String>();
    for (var update : feed.updates) {
      var trip = update.getTrip();
      if (!day.equals(trip.getStartDate())
          || trip.getTripId().isBlank()
          || trip.hasModifiedTrip()
          || trip.getUnknownFields().hasField(TripDescriptor.SCHEDULE_RELATIONSHIP_FIELD_NUMBER))
        continue;
      if (update.hasTimestamp()
          && (update.getTimestamp() <= 0
              || update.getTimestamp() > feed.timestamp.getEpochSecond()
              || Instant.ofEpochSecond(update.getTimestamp())
                  .isBefore(now.minusSeconds(MAX_AGE_SECONDS)))) continue;
      String id = prefix + trip.getTripId();
      if (candidates.putIfAbsent(id, update) != null) duplicates.add(id);
    }
    candidates.keySet().removeAll(duplicates);
    var segments = new HashMap<String, List<Connection>>();
    for (var c : scheduled.connections()) {
      if (candidates.containsKey(c.tripId()))
        segments.computeIfAbsent(c.tripId(), k -> new ArrayList<>()).add(c);
    }
    var replacements = new HashMap<Connection, Connection>();
    var cancelled = new HashSet<String>();
    var updated = new HashSet<String>();
    for (var entry : segments.entrySet()) {
      String id = entry.getKey();
      var update = candidates.get(id);
      switch (update.getTrip().getScheduleRelationship()) {
        case CANCELED, DELETED -> cancelled.add(id);
        case SCHEDULED -> {
          var revised = LirrOverlay.revise(entry.getValue(), update);
          if (!revised.isEmpty()) {
            updated.add(id);
            for (int i = 0; i < revised.size(); i++)
              replacements.put(entry.getValue().get(i), revised.get(i));
          }
        }
        default -> {
          /* Added and replacement service needs a complete new timetable. */
        }
      }
    }
    int ignored = feed.updates.size() - cancelled.size() - updated.size();
    if (updated.isEmpty() && cancelled.isEmpty())
      return new Snapshot(scheduled, "NO_MATCH", feed.timestamp, Set.of(), 0, ignored);
    var rides =
        scheduled.connections().stream()
            .filter(c -> !cancelled.contains(c.tripId()))
            .map(c -> replacements.getOrDefault(c, c))
            .toList();
    return new Snapshot(
        new Timetable(rides, scheduled.transfers()),
        "PARTIAL",
        feed.timestamp,
        updated,
        cancelled.size(),
        ignored);
  }
}
