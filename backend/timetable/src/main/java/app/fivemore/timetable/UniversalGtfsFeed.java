package app.fivemore.timetable;

import app.fivemore.engine.ConnectionScanRouter;
import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.io.IOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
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
import java.util.TreeSet;

/**
 * General-purpose GTFS ZIP loader for any city/agency worldwide.
 *
 * <p>Reads agency timezone, auto-picks an active weekday if date is omitted, indexes active morning
 * connections (05:00–15:00 local), and constructs bounded spatial walk transfers (<= 450 m).
 */
public final class UniversalGtfsFeed {
  private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.BASIC_ISO_DATE;
  private static final int MAX_CONNECTIONS = 250_000;
  private static final double WALK_TRANSFER_RADIUS_METERS = 450.0;
  private static final int MAX_NEIGHBORS_PER_STOP = 8;
  private static final double GRID_DEG = 0.005;

  private record Call(int seq, Stop stop, int in, int out, boolean pickup, boolean drop) {}

  private record CalendarRange(
      String serviceId, LocalDate start, LocalDate end, Set<DayOfWeek> days) {}

  private final String id;
  private final String name;
  private final LocalDate date;
  private final ZoneId zone;
  private final String version;
  private final String digest;
  private final Map<String, String> stopNames;
  private final List<Geo.StopPoint> stopPoints;
  private final double centerLat;
  private final double centerLon;
  private final Timetable timetable;
  private final ConnectionScanRouter router;

  private UniversalGtfsFeed(
      String id,
      String name,
      LocalDate date,
      ZoneId zone,
      String version,
      String digest,
      Map<String, String> stopNames,
      List<Geo.StopPoint> stopPoints,
      double centerLat,
      double centerLon,
      Timetable timetable) {
    this.id = id;
    this.name = name;
    this.date = date;
    this.zone = zone;
    this.version = version;
    this.digest = digest;
    this.stopNames = Map.copyOf(stopNames);
    this.stopPoints = List.copyOf(stopPoints);
    this.centerLat = centerLat;
    this.centerLon = centerLon;
    this.timetable = timetable;
    this.router = new ConnectionScanRouter(timetable);
  }

  public static UniversalGtfsFeed load(
      String id, String displayName, Path zipPath, LocalDate requestedDate) throws IOException {
    try (var zip = new GtfsZip(zipPath)) {
      var agencyNames = new ArrayList<String>();
      var zones = new ArrayList<ZoneId>();
      zip.rows(
          "agency",
          r -> {
            String nm = r.get("agency_name");
            if (!nm.isEmpty()) agencyNames.add(nm);
            String tz = r.require("agency_timezone");
            zones.add(ZoneId.of(tz));
          });
      if (zones.isEmpty()) throw new IOException("GTFS agency.txt has no agency rows.");
      ZoneId zone = zones.getFirst();
      String resolvedName =
          displayName != null && !displayName.isBlank()
              ? displayName.strip()
              : (agencyNames.isEmpty() ? id : agencyNames.getFirst());

      String version = "gtfs";
      if (zip.has("feed_info")) {
        var versions = new ArrayList<String>();
        zip.rows(
            "feed_info",
            r -> {
              String v = r.get("feed_version");
              if (!v.isEmpty()) versions.add(v);
            });
        if (!versions.isEmpty()) version = versions.getFirst();
      }

      LocalDate date = requestedDate != null ? requestedDate : pickServiceDate(zip, zone);
      Set<String> activeToday = activeServices(zip, date);
      Set<String> activeYesterday = activeServices(zip, date.minusDays(1));
      if (activeToday.isEmpty() && activeYesterday.isEmpty())
        throw new IOException("No active GTFS services found on " + date + ".");

      var rawNames = new HashMap<String, String>();
      var rawCoords = new HashMap<String, double[]>();
      zip.rows(
          "stops",
          r -> {
            String stopId = r.require("stop_id");
            String stopName = r.get("stop_name");
            rawNames.put(stopId, stopName.isEmpty() ? stopId : stopName);
            String latStr = r.get("stop_lat"), lonStr = r.get("stop_lon");
            if (!latStr.isEmpty() && !lonStr.isEmpty()) {
              try {
                double lat = Double.parseDouble(latStr), lon = Double.parseDouble(lonStr);
                if (Geo.valid(lat, lon)) rawCoords.put(stopId, new double[] {lat, lon});
              } catch (NumberFormatException ignored) {
                /* optional coordinates */
              }
            }
          });

      var tripServices = new HashMap<String, String>();
      zip.rows(
          "trips",
          r -> {
            String sid = r.require("service_id");
            if (activeToday.contains(sid) || activeYesterday.contains(sid)) {
              tripServices.put(r.require("trip_id"), sid);
            }
          });
      if (tripServices.isEmpty())
        throw new IOException("No active trips found in GTFS on " + date + ".");

      var calls = new HashMap<String, List<Call>>();
      zip.rows(
          "stop_times",
          r -> {
            String tripId = r.require("trip_id");
            if (!tripServices.containsKey(tripId)) return;
            String arrStr = r.get("arrival_time"), depStr = r.get("departure_time");
            if (arrStr.isEmpty() || depStr.isEmpty()) return;
            String stopId = r.require("stop_id");
            if (!rawNames.containsKey(stopId)) return;
            int seq = Integer.parseInt(r.require("stop_sequence"));
            int in = parseGtfsSeconds(arrStr), out = parseGtfsSeconds(depStr);
            if (seq < 0 || out < in) return;
            calls
                .computeIfAbsent(tripId, k -> new ArrayList<>())
                .add(
                    new Call(
                        seq,
                        new Stop(stopId),
                        in,
                        out,
                        !"1".equals(r.get("pickup_type")),
                        !"1".equals(r.get("drop_off_type"))));
          });

      Instant windowStart = date.atTime(5, 0).atZone(zone).toInstant();
      Instant windowEnd = date.atTime(15, 0).atZone(zone).toInstant();
      Instant zeroToday = serviceZero(date, zone);
      Instant zeroYesterday = serviceZero(date.minusDays(1), zone);

      var rides = new ArrayList<Connection>();
      var usedStops = new HashSet<String>();
      for (var entry : tripServices.entrySet()) {
        var tripCalls = calls.get(entry.getKey());
        if (tripCalls == null || tripCalls.size() < 2) continue;
        tripCalls.sort(Comparator.comparingInt(Call::seq));
        String sid = entry.getValue();
        for (int pass = 0; pass < 2; pass++) {
          boolean isToday = pass == 1;
          if (isToday ? !activeToday.contains(sid) : !activeYesterday.contains(sid)) continue;
          Instant zero = isToday ? zeroToday : zeroYesterday;
          String tripKey = (isToday ? date : date.minusDays(1)) + ":" + entry.getKey();
          for (int i = 1; i < tripCalls.size(); i++) {
            Call a = tripCalls.get(i - 1), b = tripCalls.get(i);
            if (a.seq == b.seq || a.out > b.in) continue;
            Instant dep = zero.plusSeconds(a.out), arr = zero.plusSeconds(b.in);
            if (dep.isBefore(windowStart) || arr.isAfter(windowEnd)) continue;
            rides.add(new Connection(tripKey, a.stop, b.stop, dep, arr, a.pickup, b.drop));
            usedStops.add(a.stop.id());
            usedStops.add(b.stop.id());
            if (rides.size() > MAX_CONNECTIONS)
              throw new IOException(
                  "GTFS feed exceeds " + MAX_CONNECTIONS + " morning segments; upload a regional feed.");
          }
        }
      }
      if (rides.isEmpty())
        throw new IOException("No morning transit segments (05:00–15:00) found on " + date + ".");
      rides.sort(Comparator.comparing(Connection::departure).thenComparing(Connection::tripId));

      var activeStopNames = new HashMap<String, String>();
      var points = new ArrayList<Geo.StopPoint>();
      double latSum = 0.0, lonSum = 0.0;
      int geoCount = 0;
      for (String sid : usedStops) {
        String label = rawNames.getOrDefault(sid, sid);
        activeStopNames.put(sid, label);
        double[] c = rawCoords.get(sid);
        if (c != null) {
          points.add(new Geo.StopPoint(sid, label, c[0], c[1]));
          latSum += c[0];
          lonSum += c[1];
          geoCount++;
        }
      }
      points.sort(Comparator.comparing(Geo.StopPoint::name).thenComparing(Geo.StopPoint::id));

      var transfers = buildTransfers(zip, usedStops, points);
      double centerLat = geoCount > 0 ? latSum / geoCount : 0.0;
      double centerLon = geoCount > 0 ? lonSum / geoCount : 0.0;

      return new UniversalGtfsFeed(
          id,
          resolvedName,
          date,
          zone,
          version,
          zip.digest(),
          activeStopNames,
          points,
          centerLat,
          centerLon,
          new Timetable(rides, transfers));
    }
  }

  private static List<Transfer> buildTransfers(
      GtfsZip zip, Set<String> usedStops, List<Geo.StopPoint> points) throws IOException {
    var best = new HashMap<String, Duration>();
    for (String sid : usedStops) {
      best.put(sid + "\t" + sid, Duration.ofMinutes(3));
    }
    if (zip.has("transfers")) {
      zip.rows(
          "transfers",
          r -> {
            String from = r.get("from_stop_id"), to = r.get("to_stop_id");
            if (!usedStops.contains(from) || !usedStops.contains(to)) return;
            if ("3".equals(r.get("transfer_type"))) return;
            String minStr = r.get("min_transfer_time");
            int secs = 180;
            if (!minStr.isEmpty()) {
              try {
                secs = Math.max(60, Math.min(3600, Integer.parseInt(minStr)));
              } catch (NumberFormatException ignored) {
                secs = 180;
              }
            }
            best.merge(
                from + "\t" + to,
                Duration.ofSeconds(secs),
                (a, b) -> a.compareTo(b) <= 0 ? a : b);
          });
    }
    // Spatial grid bucketing for O(N) walkable transfers <= 450m.
    var grid = new HashMap<Long, List<Geo.StopPoint>>();
    for (var p : points) {
      long gx = (long) Math.floor(p.lat() / GRID_DEG);
      long gy = (long) Math.floor(p.lon() / GRID_DEG);
      grid.computeIfAbsent((gx << 32) ^ (gy & 0xffffffffL), k -> new ArrayList<>()).add(p);
    }
    for (var a : points) {
      long gx = (long) Math.floor(a.lat() / GRID_DEG);
      long gy = (long) Math.floor(a.lon() / GRID_DEG);
      var nearby = new ArrayList<Geo.NearbyStop>();
      for (long dx = -1; dx <= 1; dx++) {
        for (long dy = -1; dy <= 1; dy++) {
          var bucket = grid.get(((gx + dx) << 32) ^ ((gy + dy) & 0xffffffffL));
          if (bucket == null) continue;
          for (var b : bucket) {
            if (a.id().equals(b.id())) continue;
            double d = Geo.haversineMeters(a.lat(), a.lon(), b.lat(), b.lon());
            if (d <= WALK_TRANSFER_RADIUS_METERS) {
              nearby.add(
                  new Geo.NearbyStop(
                      b.id(), b.name(), b.lat(), b.lon(), (int) Math.round(d), Geo.walkSeconds(d)));
            }
          }
        }
      }
      nearby.sort(Comparator.comparingInt(Geo.NearbyStop::distanceMeters));
      for (int i = 0; i < Math.min(nearby.size(), MAX_NEIGHBORS_PER_STOP); i++) {
        var b = nearby.get(i);
        Duration walk = Duration.ofSeconds(Math.max(120, b.walkSeconds()));
        best.merge(a.id() + "\t" + b.id(), walk, (x, y) -> x.compareTo(y) <= 0 ? x : y);
      }
    }
    var out = new ArrayList<Transfer>(best.size());
    for (var e : best.entrySet()) {
      String[] pair = e.getKey().split("\t", 2);
      out.add(new Transfer(new Stop(pair[0]), new Stop(pair[1]), e.getValue()));
    }
    return out;
  }

  private static LocalDate pickServiceDate(GtfsZip zip, ZoneId zone) throws IOException {
    var ranges = new ArrayList<CalendarRange>();
    if (zip.has("calendar")) {
      zip.rows(
          "calendar",
          r -> {
            var days = new HashSet<DayOfWeek>();
            if ("1".equals(r.get("monday"))) days.add(DayOfWeek.MONDAY);
            if ("1".equals(r.get("tuesday"))) days.add(DayOfWeek.TUESDAY);
            if ("1".equals(r.get("wednesday"))) days.add(DayOfWeek.WEDNESDAY);
            if ("1".equals(r.get("thursday"))) days.add(DayOfWeek.THURSDAY);
            if ("1".equals(r.get("friday"))) days.add(DayOfWeek.FRIDAY);
            if ("1".equals(r.get("saturday"))) days.add(DayOfWeek.SATURDAY);
            if ("1".equals(r.get("sunday"))) days.add(DayOfWeek.SUNDAY);
            if (!days.isEmpty()) {
              ranges.add(
                  new CalendarRange(
                      r.require("service_id"),
                      LocalDate.parse(r.require("start_date"), BASIC_DATE),
                      LocalDate.parse(r.require("end_date"), BASIC_DATE),
                      days));
            }
          });
    }
    LocalDate today = LocalDate.now(zone);
    if (isActiveInRanges(ranges, today)) return today;
    for (var r : ranges) {
      LocalDate cursor = r.start();
      for (int i = 0; i < 14 && !cursor.isAfter(r.end()); i++, cursor = cursor.plusDays(1)) {
        if (r.days().contains(cursor.getDayOfWeek())
            && Set.of(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY)
                .contains(cursor.getDayOfWeek())) {
          return cursor;
        }
      }
    }
    if (!ranges.isEmpty()) {
      var r = ranges.getFirst();
      LocalDate cursor = r.start();
      for (int i = 0; i < 7 && !cursor.isAfter(r.end()); i++, cursor = cursor.plusDays(1)) {
        if (r.days().contains(cursor.getDayOfWeek())) return cursor;
      }
    }
    var addedDates = new TreeSet<LocalDate>();
    if (zip.has("calendar_dates")) {
      zip.rows(
          "calendar_dates",
          r -> {
            if ("1".equals(r.get("exception_type"))) {
              addedDates.add(LocalDate.parse(r.require("date"), BASIC_DATE));
            }
          });
    }
    if (addedDates.contains(today)) return today;
    for (LocalDate d : addedDates) {
      if (Set.of(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY)
          .contains(d.getDayOfWeek())) {
        return d;
      }
    }
    if (!addedDates.isEmpty()) return addedDates.first();
    throw new IOException("Could not determine an active service date from GTFS calendar files.");
  }

  private static boolean isActiveInRanges(List<CalendarRange> ranges, LocalDate date) {
    for (var r : ranges) {
      if (!date.isBefore(r.start())
          && !date.isAfter(r.end())
          && r.days().contains(date.getDayOfWeek())) return true;
    }
    return false;
  }

  private static Set<String> activeServices(GtfsZip zip, LocalDate date) throws IOException {
    var active = new HashSet<String>();
    String key = date.format(BASIC_DATE);
    String weekday = date.getDayOfWeek().name().toLowerCase(Locale.ROOT);
    if (zip.has("calendar")) {
      zip.rows(
          "calendar",
          r -> {
            LocalDate start = LocalDate.parse(r.require("start_date"), BASIC_DATE);
            LocalDate end = LocalDate.parse(r.require("end_date"), BASIC_DATE);
            if (!date.isBefore(start) && !date.isAfter(end) && "1".equals(r.get(weekday))) {
              active.add(r.require("service_id"));
            }
          });
    }
    if (zip.has("calendar_dates")) {
      zip.rows(
          "calendar_dates",
          r -> {
            if (!key.equals(r.get("date"))) return;
            String sid = r.require("service_id");
            if ("1".equals(r.get("exception_type"))) active.add(sid);
            else if ("2".equals(r.get("exception_type"))) active.remove(sid);
          });
    }
    return active;
  }

  private static Instant serviceZero(LocalDate date, ZoneId zone) {
    return date.atTime(12, 0).atZone(zone).toInstant().minusSeconds(43200);
  }

  static int parseGtfsSeconds(String time) {
    String[] hms = time.strip().split(":", -1);
    if (hms.length != 3 || hms[1].length() != 2 || hms[2].length() != 2)
      throw new IllegalArgumentException("Invalid GTFS time: " + time);
    int h = Integer.parseInt(hms[0]), m = Integer.parseInt(hms[1]), s = Integer.parseInt(hms[2]);
    if (h < 0 || h >= 48 || m < 0 || m > 59 || s < 0 || s > 59)
      throw new IllegalArgumentException("Unsupported GTFS time: " + time);
    return 3600 * h + 60 * m + s;
  }

  public String id() {
    return id;
  }

  public String name() {
    return name;
  }

  public LocalDate date() {
    return date;
  }

  public ZoneId zone() {
    return zone;
  }

  public NycStudy.Source source() {
    return new NycStudy.Source(id, version, digest);
  }

  public Map<String, String> stopNames() {
    return stopNames;
  }

  public String stopName(Stop stop) {
    return stopNames.getOrDefault(stop.id(), stop.id());
  }

  public List<Geo.StopPoint> stopPoints() {
    return stopPoints;
  }

  public double centerLat() {
    return centerLat;
  }

  public double centerLon() {
    return centerLon;
  }

  public Timetable timetable() {
    return timetable;
  }

  public boolean hasStop(Stop stop) {
    return stopNames.containsKey(stop.id());
  }

  public List<Geo.NearbyStop> nearest(double lat, double lon, int limit, double maxMeters) {
    return Geo.nearest(stopPoints, lat, lon, limit, maxMeters);
  }

  public DepartureProfile profile(
      Stop origin,
      Stop destination,
      Instant start,
      Instant cutoff,
      int minutes,
      int accessSeconds,
      int egressSeconds) {
    return DepartureProfile.simulate(
        router,
        new Request(
            origin,
            destination,
            start,
            cutoff,
            Duration.ofSeconds(accessSeconds),
            Duration.ofSeconds(egressSeconds)),
        minutes);
  }
}
