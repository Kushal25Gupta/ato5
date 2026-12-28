package app.fivemore.service;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Cliff;
import app.fivemore.service.SimulationApi.Coverage;
import app.fivemore.service.SimulationApi.Leg;
import app.fivemore.service.SimulationApi.Station;
import app.fivemore.service.SnapshotStore.Bundle;
import app.fivemore.timetable.Geo;
import app.fivemore.timetable.NycStudy;
import app.fivemore.timetable.UniversalGtfsFeed;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Pinned & imported city snapshots, spatial lookup, validation, and shared simulation helpers. */
@Component
final class CityCatalog {
  static final Map<String, String> NAMES =
      Map.of("nyc", "New York City", "delhi", "Delhi NCR", "tokyo", "Tokyo", "zurich", "Zürich");
  private static final LocalDate NYC_DAY = LocalDate.of(2027, 1, 6);
  private static final int MAX_IMPORTED_FEEDS = 10;
  private static final DateTimeFormatter SHORT_CLOCK =
      DateTimeFormatter.ofPattern("h:mm a", Locale.US);

  record Manifest(City city, List<NycStudy.Source> sources) {}

  record ScenarioWindow(
      City city,
      Stop origin,
      Stop destination,
      ZoneId zone,
      boolean demo,
      OffsetDateTime first,
      OffsetDateTime start,
      OffsetDateTime cutoff,
      int count,
      int access,
      int egress,
      int transfer) {}

  private record ImportedEntry(City city, UniversalGtfsFeed feed) {}

  private final NycStudy nyc;
  private final ReplayStudy.Report replay;
  private final List<City> pinnedCities;
  private final Map<String, Pilot> pilots = new HashMap<>();
  private final Map<String, ImportedEntry> imported = new ConcurrentHashMap<>();
  private final Semaphore slots = new Semaphore(5);

  CityCatalog(@Value("${ato5.data:.local-data}") String directory) {
    var store = SnapshotStore.configured();
    replay = loadReplay(store, Path.of(directory));
    List<City> available = new ArrayList<>();
    NycStudy loaded = null;
    for (String id : List.of("nyc", "delhi", "tokyo", "zurich")) {
      try {
        var data = store == null ? Bundle.read(Path.of(directory), id) : store.active(id);
        if (data == null) continue;
        if (id.equals("nyc")) {
          loaded = loadNyc(data);
          available.add(nycCity(loaded));
        } else {
          var pilot = Pilot.read(id, data.primary());
          pilots.put(id, pilot);
          available.add(pilot.city());
        }
        LoggerFactory.getLogger(SimulationApi.class)
            .info("city={} revision={} loaded", id, data.revision());
      } catch (java.nio.file.NoSuchFileException absent) {
        /* optional file */
      } catch (IOException | RuntimeException e) {
        LoggerFactory.getLogger(SimulationApi.class)
            .warn("city={} unavailable: {}", id, e.getClass().getSimpleName());
      }
    }
    nyc = loaded;
    available.add(
        new City(
            "demo",
            "Sample town",
            "2030-01-15",
            "UTC",
            "2030-01-15T08:00:00Z",
            12,
            300,
            120,
            180,
            List.of(
                new Station("A", "Maple Street", "origin"),
                new Station("D", "Harbor Point", "destination")),
            "Fictional timetable.",
            null,
            null,
            false,
            false));
    pinnedCities = List.copyOf(available);
  }

  static Manifest validate(String city, Bundle data) throws IOException {
    if (city.equals("nyc")) {
      var study = loadNyc(data);
      return new Manifest(nycCity(study), study.sources());
    }
    var pilot = Pilot.read(city, data.primary());
    return new Manifest(pilot.city(), List.of(pilot.source()));
  }

  private static NycStudy loadNyc(Bundle data) throws IOException {
    var dir = Files.createTempDirectory("ato5-");
    var rail = dir.resolve("lirr.zip");
    var subway = dir.resolve("subway.zip");
    try {
      Files.write(rail, data.primary());
      if (data.subway().length > 0) Files.write(subway, data.subway());
      return NycStudy.load(NYC_DAY, rail, Files.exists(subway) ? subway : null);
    } finally {
      Files.deleteIfExists(rail);
      Files.deleteIfExists(subway);
      Files.deleteIfExists(dir);
    }
  }

  private static City nycCity(NycStudy loaded) {
    var geoById = new HashMap<String, Geo.StopPoint>();
    for (var sp : loaded.stopPoints()) geoById.put(sp.id(), sp);

    var ordered = new LinkedHashMap<String, Station>();
    addPreset(ordered, geoById, NycStudy.PORT.id(), "Port Washington", "origin");
    addPreset(ordered, geoById, NycStudy.JAMAICA.id(), "Jamaica", "origin");
    if (loaded.sources().size() > 1) {
      addPreset(ordered, geoById, NycStudy.TIMES.id(), "Times Square", "destination");
    }
    addPreset(ordered, geoById, NycStudy.PENN.id(), "Penn Station", "destination");
    for (var sp : loaded.stopPoints()) {
      ordered.putIfAbsent(
          sp.id(), new Station(sp.id(), sp.name(), "both", sp.lat(), sp.lon()));
    }
    return new City(
        "nyc",
        "New York City",
        NYC_DAY.toString(),
        "America/New_York",
        "2027-01-06T07:00:00-05:00",
        120,
        600,
        300,
        180,
        List.copyOf(ordered.values()),
        "MTA • All active LIRR stops + Manhattan subway interchanges. Rail changes 3 min; Penn 5 min / Grand Central 10 min.",
        40.7505,
        -73.9934,
        true,
        false);
  }

  private static void addPreset(
      Map<String, Station> out,
      Map<String, Geo.StopPoint> geoById,
      String id,
      String name,
      String role) {
    var sp = geoById.get(id);
    out.put(
        id,
        new Station(
            id,
            name,
            role,
            sp != null ? sp.lat() : null,
            sp != null ? sp.lon() : null));
  }

  private static ReplayStudy.Report loadReplay(SnapshotStore store, Path directory) {
    try {
      if (store != null) return store.archive().selected();
      var file = directory.resolve("swiss-replay.json");
      return Files.isRegularFile(file) ? ReplayStudy.parse(ReplayArchive.read(file)) : null;
    } catch (IOException | RuntimeException e) {
      LoggerFactory.getLogger(SimulationApi.class)
          .warn("Replay unavailable: {}", e.getClass().getSimpleName());
      return null;
    }
  }

  List<City> cities() {
    if (imported.isEmpty()) return pinnedCities;
    var out = new ArrayList<City>(pinnedCities.size() + imported.size());
    out.addAll(pinnedCities);
    imported.values().stream()
        .map(ImportedEntry::city)
        .sorted(Comparator.comparing(City::name))
        .forEach(out::add);
    return List.copyOf(out);
  }

  City importGtfs(String requestedName, LocalDate requestedDate, byte[] zipBytes) {
    if (zipBytes == null || zipBytes.length == 0)
      throw Failure.invalid("Upload a non-empty GTFS .zip archive.");
    if (zipBytes.length > 52_428_800)
      throw Failure.invalid("GTFS .zip exceeds the 50 MB limit.");
    if (imported.size() >= MAX_IMPORTED_FEEDS)
      throw new Failure(
          429,
          "IMPORT_LIMIT",
          "Maximum " + MAX_IMPORTED_FEEDS + " imported cities reached. Remove one first.");
    Path temp = null;
    try {
      temp = Files.createTempFile("ato5-gtfs-", ".zip");
      Files.write(temp, zipBytes);
      String rawSlug =
          (requestedName == null || requestedName.isBlank() ? "city" : requestedName)
              .toLowerCase(Locale.ROOT)
              .replaceAll("[^a-z0-9]+", "-")
              .replaceAll("^-|-$", "");
      if (rawSlug.isEmpty()) rawSlug = "city";
      if (rawSlug.length() > 20) rawSlug = rawSlug.substring(0, 20);
      var probe = UniversalGtfsFeed.load("imp-" + rawSlug, requestedName, temp, requestedDate);
      String id = "imp-" + rawSlug + "-" + probe.source().digest().substring(0, 6);
      var feed = UniversalGtfsFeed.load(id, probe.name(), temp, probe.date());
      var stations = new ArrayList<Station>();
      var geoById = new HashMap<String, Geo.StopPoint>();
      for (var sp : feed.stopPoints()) geoById.put(sp.id(), sp);
      feed.stopNames().entrySet().stream()
          .sorted(Map.Entry.<String, String>comparingByValue().thenComparing(Map.Entry::getKey))
          .forEach(
              e -> {
                var sp = geoById.get(e.getKey());
                stations.add(
                    new Station(
                        e.getKey(),
                        e.getValue(),
                        "both",
                        sp != null ? sp.lat() : null,
                        sp != null ? sp.lon() : null));
              });
      if (stations.size() < 2)
        throw Failure.invalid("Imported GTFS needs at least 2 active morning stops.");
      var start = feed.date().atTime(7, 0).atZone(feed.zone()).toInstant();
      var city =
          new City(
              id,
              feed.name(),
              feed.date().toString(),
              feed.zone().getId(),
              format(start, feed.zone()),
              120,
              480,
              300,
              180,
              List.copyOf(stations),
              "Imported GTFS • "
                  + stations.size()
                  + " active morning stops • Auto-linked walkable transfers (<= 450 m).",
              feed.stopPoints().isEmpty() ? null : feed.centerLat(),
              feed.stopPoints().isEmpty() ? null : feed.centerLon(),
              !feed.stopPoints().isEmpty(),
              true);
      imported.put(id, new ImportedEntry(city, feed));
      LoggerFactory.getLogger(CityCatalog.class)
          .info(
              "imported city={} name={} stops={} zone={} date={}",
              id,
              city.name(),
              stations.size(),
              city.zone(),
              city.date());
      return city;
    } catch (Failure f) {
      throw f;
    } catch (IOException | RuntimeException e) {
      throw Failure.invalid("Could not import GTFS: " + e.getMessage());
    } finally {
      if (temp != null) {
        try {
          Files.deleteIfExists(temp);
        } catch (IOException ignored) {
          /* best effort */
        }
      }
    }
  }

  void deleteImported(String id) {
    if (imported.remove(id) == null)
      throw new Failure(404, "CITY", "No imported city with id " + id + ".");
  }

  ReplayStudy.Report replay() {
    if (replay == null)
      throw new Failure(404, "NO_ARCHIVE", "No validated historical archive loaded.");
    return replay;
  }

  List<Coverage> coverage() {
    var all = cities();
    var out = new ArrayList<Coverage>();
    for (String id : NAMES.keySet().stream().sorted().toList()) {
      out.add(
          all.stream()
              .filter(c -> c.id().equals(id))
              .findFirst()
              .map(
                  c ->
                      new Coverage(
                          id,
                          c.name(),
                          id.equals("delhi") ? "archive" : "scheduled",
                          c.note(),
                          id.equals("zurich") && replay != null && !replay.samples().isEmpty()))
              .orElse(
                  new Coverage(
                      id,
                      NAMES.get(id),
                      "unavailable",
                      "No validated local timetable loaded.",
                      false)));
    }
    imported.values().stream()
        .map(ImportedEntry::city)
        .sorted(Comparator.comparing(City::name))
        .forEach(
            c -> out.add(new Coverage(c.id(), c.name(), "scheduled", c.note(), false)));
    return List.copyOf(out);
  }

  City city(String id) {
    var imp = imported.get(id);
    if (imp != null) return imp.city();
    if (NAMES.containsKey(id) && pinnedCities.stream().noneMatch(c -> c.id().equals(id)))
      throw new Failure(503, "MISSING_FEED", "Schedules unavailable. Try Sample town.");
    return pinnedCities.stream()
        .filter(c -> c.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new Failure(404, "CITY", "Choose a listed city."));
  }

  List<Station> stops(String id, String q) {
    String needle = q.strip().toLowerCase(Locale.ROOT);
    return city(id).stops().stream()
        .filter(s -> s.name().toLowerCase(Locale.ROOT).contains(needle))
        .toList();
  }

  List<Geo.NearbyStop> nearestStops(
      String cityId, double lat, double lon, String role, int limit, double maxMeters) {
    if (!Geo.valid(lat, lon)) throw Failure.invalid("Enter valid latitude (-90..90) and longitude (-180..180).");
    var c = city(cityId);
    Set<String> allowedRoles =
        role == null || role.isBlank()
            ? Set.of("origin", "destination", "both")
            : Set.of(role, "both");
    var points =
        c.stops().stream()
            .filter(s -> allowedRoles.contains(s.role()) && s.lat() != null && s.lon() != null)
            .map(s -> new Geo.StopPoint(s.id(), s.name(), s.lat(), s.lon()))
            .toList();
    if (points.isEmpty())
      throw Failure.invalid("This city has no stop coordinates. Pick stations or use Custom mode.");
    return Geo.nearest(points, lat, lon, limit, maxMeters);
  }

  static int bounded(Integer x, int fallback, int max) {
    int value = x == null ? fallback : x;
    if (value < 0 || value > max)
      throw Failure.invalid("Check the minute window, baseline or walking times.");
    return value;
  }

  static OffsetDateTime parse(String raw, ZoneId zone) {
    try {
      var t = OffsetDateTime.parse(raw);
      if (!zone.getRules().isValidOffset(t.toLocalDateTime(), t.getOffset()))
        throw Failure.invalid("Offset does not match the city.");
      return t;
    } catch (DateTimeException ex) {
      throw Failure.invalid("Use an ISO date and time with an explicit UTC offset.");
    }
  }

  static Stop stop(City c, String id, String role) {
    if (c.stops().stream()
        .noneMatch(s -> s.id().equals(id) && (s.role().equals(role) || s.role().equals("both"))))
      throw new Failure(404, "STOP", "Choose a supported " + role + ".");
    return new Stop(id);
  }

  ScenarioWindow resolveWindow(
      String cityId,
      String originId,
      String destinationId,
      String rawStart,
      Integer minutes,
      Integer accessSeconds,
      Integer egressSeconds,
      Integer transferSeconds) {
    var city = city(cityId);
    var origin = stop(city, originId, "origin");
    var destination = stop(city, destinationId, "destination");
    if (origin.equals(destination))
      throw Failure.invalid("Origin and destination stations must be different.");
    var zone = ZoneId.of(city.zone());
    boolean demo = city.id().equals("demo");
    var first = OffsetDateTime.parse(city.start());
    var start = rawStart == null ? first : parse(rawStart, zone);
    int count = bounded(minutes, city.minutes(), 180);
    var cutoff = first.plusMinutes(demo ? 252 : 360);
    if (count == 0
        || start.isBefore(first)
        || start.getSecond() != 0
        || start.getNano() != 0
        || start.plusMinutes(count).isAfter(cutoff))
      throw Failure.invalid(
          "Use a whole-minute start and 1–180 samples within this service morning.");
    int access = bounded(accessSeconds, city.accessSeconds(), 3600);
    int egress = bounded(egressSeconds, city.egressSeconds(), 3600);
    int transfer = bounded(transferSeconds, city.transferSeconds(), 3600);
    if (!demo && transfer != city.transferSeconds())
      throw Failure.invalid("Fixed timetable transfer. Try Sample town to vary it.");
    return new ScenarioWindow(
        city, origin, destination, zone, demo, first, start, cutoff, count, access, egress,
        transfer);
  }

  void acquireSlot() {
    if (!slots.tryAcquire()) throw new Failure(429, "BUSY", "Too many simulations. Retry shortly.");
  }

  void releaseSlot() {
    slots.release();
  }

  Timetable timetable(ScenarioWindow w) {
    if (w.demo()) return SampleNetwork.timetable(w.transfer());
    var imp = imported.get(w.city().id());
    if (imp != null) return imp.feed().timetable();
    var pilot = pilots.get(w.city().id());
    return pilot != null ? pilot.timetable() : nyc.timetable();
  }

  DepartureProfile profile(ScenarioWindow w) {
    if (w.demo()) {
      return SampleNetwork.simulate(
          w.start().toInstant(), w.count(), w.access(), w.egress(), w.transfer());
    }
    var imp = imported.get(w.city().id());
    if (imp != null) {
      return imp.feed()
          .profile(
              w.origin(),
              w.destination(),
              w.start().toInstant(),
              w.cutoff().toInstant(),
              w.count(),
              w.access(),
              w.egress());
    }
    var pilot = pilots.get(w.city().id());
    if (pilot != null) {
      return pilot.profile(
          w.origin(),
          w.destination(),
          w.start().toInstant(),
          w.cutoff().toInstant(),
          w.count(),
          w.access(),
          w.egress());
    }
    return nyc.profile(
        w.origin(),
        w.destination(),
        (int) Duration.between(w.first(), w.start()).toMinutes(),
        w.count(),
        w.access(),
        w.egress());
  }

  Function<Stop, String> stopNames(ScenarioWindow w) {
    if (w.demo()) return SampleNetwork::name;
    var imp = imported.get(w.city().id());
    if (imp != null) return imp.feed()::stopName;
    var pilot = pilots.get(w.city().id());
    return pilot != null ? pilot::name : nyc::stopName;
  }

  List<NycStudy.Source> sources(ScenarioWindow w) {
    if (w.demo()) return List.of();
    var imp = imported.get(w.city().id());
    if (imp != null) return List.of(imp.feed().source());
    var pilot = pilots.get(w.city().id());
    return pilot != null ? List.of(pilot.source()) : nyc.sources();
  }

  /** Format a human-friendly service label (e.g. "7:13 AM to Penn Station") from its segments. */
  static String tripLabel(
      Timetable table, String tripId, ZoneId zone, Function<Stop, String> names) {
    if (tripId == null || tripId.equals("none")) return "No service";
    var segments =
        table.connections().stream()
            .filter(c -> c.tripId().equals(tripId))
            .sorted(Comparator.comparing(Timetable.Connection::departure))
            .toList();
    if (segments.isEmpty()) return tripId;
    var first = segments.getFirst();
    var last = segments.getLast();
    String time = SHORT_CLOCK.format(first.departure().atZone(zone));
    String to = names.apply(last.to());
    return tripId.length() <= 4
        ? time + " (" + tripId + ") to " + to
        : time + " to " + to;
  }

  static String format(Instant t, ZoneId zone) {
    return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(t.atZone(zone));
  }

  static Cliff cliffOf(DepartureProfile profile) {
    var one = profile.counts(1);
    return one.comparable() != one.possible()
        ? null
        : profile
            .worstCliff()
            .map(
                c ->
                    new Cliff(
                        profile.samples().indexOf(c.after()), c.penalty().toSeconds(), c.ties()))
            .orElse(null);
  }

  static List<Leg> legs(Journey j, ZoneId zone, Function<Stop, String> names) {
    var rides = j.rides();
    List<Leg> out = new ArrayList<>();
    for (int n = 0; n < rides.size(); ) {
      var first = rides.get(n++);
      while (n < rides.size() && rides.get(n).tripId().equals(first.tripId())) n++;
      var last = rides.get(n - 1);
      out.add(
          new Leg(
              first.tripId(),
              names.apply(first.from()),
              names.apply(last.to()),
              format(first.departure(), zone),
              format(last.arrival(), zone)));
    }
    return out;
  }
}
