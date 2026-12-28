package app.fivemore.service;

import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Hindsight only. A daily extract cannot tell us what a traveller knew at boarding. */
final class ReplayStudy {
  private static final int START = 7 * 3600, END = 13 * 3600, ACCESS = 600, EGRESS = 300;
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .build();

  enum Status {
    OBSERVED,
    ESTIMATED,
    CANCELLED,
    SKIPPED,
    MISSING,
    AMBIGUOUS,
    SCHEDULED
  }

  record Ride(String trip, int dep, int arr, Integer actualDep, Integer actualArr, Status status) {
    Ride {
      if (trip == null
          || trip.isBlank()
          || status == null
          || dep < START
          || dep >= arr
          || arr > END) throw new IllegalArgumentException("Invalid planned ride");
      if (status == Status.OBSERVED
          && (actualDep == null
              || actualArr == null
              || actualDep < 0
              || actualArr <= actualDep
              || actualArr >= 86400)) throw new IllegalArgumentException("Incomplete observation");
    }
  }

  record Input(String date, String scheduleHash, String evidenceHash, List<Ride> rides) {}

  record Point(String departure, String scheduled, String observed, String trip) {}

  record Report(
      String date,
      String mode,
      Map<String, Integer> counts,
      String scheduleHash,
      String evidenceHash,
      List<Point> samples) {}

  // A full revision replaces its predecessor, including omissions. Only message archives
  // with actual receipt timestamps are eligible for an as-of cut, never a daily CSV.
  record Revision(long version, Instant reportedAt, Instant receivedAt, List<Ride> rides) {
    Revision {
      rides = List.copyOf(rides);
    }
  }

  static List<Ride> resolve(List<Revision> history, Instant asOf) {
    var versions = new TreeMap<Long, Map<String, Ride>>();
    for (var batch : history) {
      if (asOf != null && (batch.receivedAt == null || batch.receivedAt.isAfter(asOf))) continue;
      var rows = new TreeMap<String, Ride>();
      for (var r : batch.rides) {
        var previous = rows.putIfAbsent(r.trip, r);
        if (previous != null && !previous.equals(r))
          throw new IllegalArgumentException("Conflicting duplicate trip");
      }
      var prior = versions.putIfAbsent(batch.version, rows);
      if (prior != null && !prior.equals(rows))
        throw new IllegalArgumentException("Conflicting full revision");
    }
    return versions.isEmpty() ? List.of() : List.copyOf(versions.lastEntry().getValue().values());
  }

  static Report parse(byte[] payload) {
    if (payload.length > 2_000_000) throw new IllegalArgumentException("Unexpected archive size");
    var in = JSON.readValue(payload, Input.class);
    if (!"2026-12-23".equals(in.date)
        || !in.scheduleHash.matches("[a-f0-9]{64}")
        || !in.evidenceHash.matches("[a-f0-9]{64}")
        || in.rides.isEmpty()
        || in.rides.size() > 2000)
      throw new IllegalArgumentException("Invalid Swiss study manifest");
    var rows = resolve(List.of(new Revision(1, null, null, in.rides)), null);
    var counts = new TreeMap<String, Integer>();
    for (var status : Status.values()) counts.put(status.name(), 0);
    for (var row : rows) counts.merge(row.status.name(), 1, Integer::sum);
    int observed = counts.get("OBSERVED");
    // A missing train may be faster: never upgrade incomplete evidence to a full result.
    String mode =
        observed == 0 ? "UNAVAILABLE" : observed == rows.size() ? "RECONSTRUCTED" : "EXPERIMENTAL";
    var samples = new ArrayList<Point>();
    if (observed > 0)
      for (int minute = 0; minute < 120; minute++) {
        int departure = START + 60 * minute;
        var planned = best(rows, departure + ACCESS, false);
        var actual = best(rows, departure + ACCESS, true);
        samples.add(
            new Point(
                time(departure),
                planned == null ? null : time(planned.arr + EGRESS),
                actual == null ? null : time(actual.actualArr + EGRESS),
                actual == null ? null : actual.trip));
      }
    return new Report(
        in.date,
        mode,
        Collections.unmodifiableMap(counts),
        in.scheduleHash,
        in.evidenceHash,
        List.copyOf(samples));
  }

  private static String time(int seconds) {
    return LocalTime.ofSecondOfDay(seconds)
        .format(java.time.format.DateTimeFormatter.ISO_LOCAL_TIME);
  }

  private static Ride best(List<Ride> rows, int ready, boolean actual) {
    return rows.stream()
        .filter(r -> !actual || r.status == Status.OBSERVED)
        .filter(r ->
            (actual ? r.actualDep : r.dep) >= ready
                && (actual ? r.actualArr : r.arr) + EGRESS <= END)
        .min(
            Comparator.<Ride>comparingInt(r -> actual ? r.actualArr : r.arr)
                .thenComparing(Ride::trip))
        .orElse(null);
  }
}
