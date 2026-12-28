package app.fivemore.timetable;

import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * NYC morning schedule slice. Supports explicit, fully timed services under a fixed walk policy.
 */
record ScheduleFeed(
    String name,
    String version,
    String digest,
    Map<String, String> names,
    Map<String, double[]> coords,
    List<Connection> rides,
    int services,
    int sourceTransferRows) {
  static final ZoneId ZONE = ZoneId.of("America/New_York");
  private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;

  private record Call(int seq, Stop stop, int in, int out, boolean pickup, boolean drop) {}

  private record Day(Instant zero, Set<String> active) {}

  static Instant zero(LocalDate date) {
    return date.atTime(12, 0).atZone(ZONE).toInstant().minusSeconds(43200);
  }

  static int seconds(String time) {
    String[] hms = time.split(":", -1);
    if (hms.length != 3 || hms[1].length() != 2 || hms[2].length() != 2)
      throw new IllegalArgumentException("Invalid time " + time);
    int h = Integer.parseInt(hms[0]), m = Integer.parseInt(hms[1]), s = Integer.parseInt(hms[2]);
    if (h < 0 || h >= 48 || m < 0 || m > 59 || s < 0 || s > 59)
      throw new IllegalArgumentException("Unsupported time " + time);
    return 3600 * h + 60 * m + s;
  }

  private static boolean allowed(String value) {
    return switch (value) {
      case "", "0" -> true;
      case "1" -> false;
      default -> throw new IllegalArgumentException("Conditional pickup/drop-off unsupported");
    };
  }

  private static Day calendar(GtfsZip zip, LocalDate date) throws IOException {
    var active = new HashSet<String>();
    String key = date.format(DATE);
    String weekday = date.getDayOfWeek().name().toLowerCase(Locale.ROOT);
    if (zip.has("calendar"))
      zip.rows(
          "calendar",
          r -> {
            if (!date.isBefore(LocalDate.parse(r.require("start_date"), DATE))
                && !date.isAfter(LocalDate.parse(r.require("end_date"), DATE))
                && r.require(weekday).equals("1")) active.add(r.require("service_id"));
          });
    var modified = new HashSet<String>();
    if (zip.has("calendar_dates"))
      zip.rows(
          "calendar_dates",
          r -> {
            if (!r.require("date").equals(key)) return;
            String id = r.require("service_id");
            if (!modified.add(id)) throw new IllegalArgumentException("Duplicate exception " + id);
            switch (r.require("exception_type")) {
              case "1" -> active.add(id);
              case "2" -> active.remove(id);
              default -> throw new IllegalArgumentException("Unknown calendar exception");
            }
          });
    return new Day(zero(date), active);
  }

  static ScheduleFeed read(Path path, String name, LocalDate date, Set<String> routes)
      throws IOException {
    Instant start = date.atTime(7, 0).atZone(ZONE).toInstant();
    return read(path, name, date, routes, start, start.plusSeconds(6 * 3600));
  }

  static ScheduleFeed read(
      Path path, String name, LocalDate date, Set<String> routes, Instant start, Instant end)
      throws IOException {
    if (!start.isBefore(end)
        || start.isBefore(date.atStartOfDay(ZONE).toInstant())
        || end.isAfter(date.plusDays(1).atStartOfDay(ZONE).toInstant()))
      throw new IllegalArgumentException("Expected one NYC calendar day");
    try (var zip = new GtfsZip(path)) {
      var versions = new ArrayList<String>();
      if (zip.has("feed_info"))
        zip.rows(
            "feed_info",
            r -> {
              versions.add(r.get("feed_version"));
              if ((!r.get("feed_start_date").isEmpty()
                      && date.isBefore(LocalDate.parse(r.get("feed_start_date"), DATE)))
                  || (!r.get("feed_end_date").isEmpty()
                      && date.isAfter(LocalDate.parse(r.get("feed_end_date"), DATE))))
                throw new IllegalArgumentException("Date outside feed coverage");
            });
      var zones = new HashSet<String>();
      zip.rows("agency", r -> zones.add(r.require("agency_timezone")));
      if (!zones.equals(Set.of(ZONE.getId())))
        throw new IOException("Expected NYC timezone, got " + zones);
      Day today = calendar(zip, date), yesterday = calendar(zip, date.minusDays(1));
      if (today.active.isEmpty()) throw new IOException(name + ": no active services on " + date);
      var names = new HashMap<String, String>();
      var coords = new HashMap<String, double[]>();
      zip.rows(
          "stops",
          r -> {
            String stopId = r.require("stop_id");
            if (names.put(stopId, r.require("stop_name")) != null)
              throw new IllegalArgumentException("Duplicate stop");
            String latStr = r.get("stop_lat"), lonStr = r.get("stop_lon");
            if (!latStr.isEmpty() && !lonStr.isEmpty()) {
              try {
                double lat = Double.parseDouble(latStr), lon = Double.parseDouble(lonStr);
                if (Geo.valid(lat, lon)) coords.put(stopId, new double[] {lat, lon});
              } catch (NumberFormatException ignored) {
                /* ignore malformed optional coordinates */
              }
            }
          });
      var service = new HashMap<String, String>();
      var seen = new HashSet<String>();
      zip.rows(
          "trips",
          r -> {
            String id = r.require("trip_id");
            if (!seen.add(id)) throw new IllegalArgumentException("Duplicate trip " + id);
            if (!routes.isEmpty() && !routes.contains(r.require("route_id"))) return;
            String sid = r.require("service_id");
            if (today.active.contains(sid) || yesterday.active.contains(sid)) service.put(id, sid);
          });
      if (zip.has("frequencies"))
        zip.rows(
            "frequencies",
            r -> {
              if (service.containsKey(r.require("trip_id")))
                throw new IllegalArgumentException(
                    "Frequency template not supported; cannot report exact cliffs");
            });
      int[] transferRows = {0};
      if (zip.has("transfers"))
        zip.rows(
            "transfers",
            r -> {
              transferRows[0]++;
              if (!Set.of("", "0", "1", "2").contains(r.get("transfer_type")))
                throw new IllegalArgumentException("Restricted/unsupported feed transfer");
            });
      var calls = new HashMap<String, List<Call>>();
      zip.rows(
          "stop_times",
          r -> {
            String id = r.require("trip_id");
            if (!seen.contains(id)) throw new IllegalArgumentException("Unknown trip " + id);
            if (!service.containsKey(id)) return;
            if (!Set.of("", "1").contains(r.get("timepoint")))
              throw new IllegalArgumentException("Inexact timepoint");
            String stop = r.require("stop_id");
            if (!names.containsKey(stop))
              throw new IllegalArgumentException("Unknown stop " + stop);
            int seq = Integer.parseInt(r.require("stop_sequence"));
            int in = seconds(r.require("arrival_time")), out = seconds(r.require("departure_time"));
            if (seq < 0 || out < in) throw new IllegalArgumentException("Invalid call for " + id);
            calls
                .computeIfAbsent(id, k -> new ArrayList<>())
                .add(
                    new Call(
                        seq,
                        new Stop(name + ":" + stop),
                        in,
                        out,
                        allowed(r.get("pickup_type")),
                        allowed(r.get("drop_off_type"))));
          });
      var result = new ArrayList<Connection>();
      for (var trip : service.entrySet()) {
        var rows = calls.get(trip.getKey());
        if (rows == null || rows.size() < 2)
          throw new IOException("Incomplete trip " + trip.getKey());
        rows.sort(Comparator.comparingInt(Call::seq));
        for (Day day : List.of(yesterday, today)) {
          if (!day.active.contains(trip.getValue())) continue;
          String key = name + ":" + (day == today ? date : date.minusDays(1)) + ":" + trip.getKey();
          for (int i = 1; i < rows.size(); i++) {
            Call a = rows.get(i - 1), b = rows.get(i);
            if (a.seq == b.seq || a.out > b.in)
              throw new IOException("Invalid stop order for " + key);
            Instant dep = day.zero.plusSeconds(a.out), arr = day.zero.plusSeconds(b.in);
            if (!dep.isBefore(start) && !arr.isAfter(end))
              result.add(new Connection(key, a.stop, b.stop, dep, arr, a.pickup, b.drop));
          }
        }
      }
      if (result.isEmpty()) throw new IOException(name + ": no service in interval for " + date);
      result.sort(Comparator.comparing(Connection::departure).thenComparing(Connection::tripId));
      return new ScheduleFeed(
          name,
          versions.isEmpty() ? "unspecified" : versions.getFirst(),
          zip.digest(),
          Map.copyOf(names),
          Map.copyOf(coords),
          List.copyOf(result),
          today.active.size(),
          transferRows[0]);
    }
  }
}
