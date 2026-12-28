package app.fivemore.service;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.SnapshotStore.Bundle;
import app.fivemore.timetable.Geo;
import app.fivemore.timetable.NycStudy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Thin HTTP facade for city discovery, historical replay, and departure simulations. */
@RestController
@RequestMapping("/v1")
public class SimulationApi {
  static final Map<String, String> NAMES = CityCatalog.NAMES;
  private static final double MAX_SNAP_METERS = 35_000.0;

  record Station(String id, String name, String role, Double lat, Double lon) {
    Station(String id, String name, String role) {
      this(id, name, role, null, null);
    }
  }

  record City(
      String id,
      String name,
      String date,
      String zone,
      String start,
      int minutes,
      int accessSeconds,
      int egressSeconds,
      int transferSeconds,
      List<Station> stops,
      String note,
      Double centerLat,
      Double centerLon,
      boolean supportsCoords,
      boolean imported) {}

  record Coverage(String id, String name, String status, String note, boolean replay) {}

  record Input(
      String city,
      String origin,
      String destination,
      String start,
      Integer minutes,
      Integer baseline,
      Integer accessSeconds,
      Integer egressSeconds,
      Integer transferSeconds,
      String deadline,
      Double originLat,
      Double originLon,
      Double destinationLat,
      Double destinationLon,
      String originLabel,
      String destinationLabel) {}

  record ResolvedLocation(
      String originLabel,
      Double originLat,
      Double originLon,
      String originStopId,
      String originStopName,
      Integer originDistanceMeters,
      String destinationLabel,
      Double destinationLat,
      Double destinationLon,
      String destinationStopId,
      String destinationStopName,
      Integer destinationDistanceMeters) {}

  record Leg(String trip, String from, String to, String departure, String arrival) {}

  record Point(
      String departure,
      String arrival,
      String status,
      Integer freeMinutes,
      boolean lowerBound,
      Long taxSeconds,
      Long marginSeconds,
      List<Leg> legs) {}

  record Cliff(int index, long penaltySeconds, int ties) {}

  record Receipt(
      String city,
      String origin,
      String destination,
      String mode,
      String zone,
      String cutoff,
      String solver,
      String policy,
      List<NycStudy.Source> sources,
      int accessSeconds,
      int egressSeconds,
      int transferSeconds,
      int baseline,
      Point selected,
      Cliff cliff,
      DepartureProfile.Counts oneMinute,
      DepartureProfile.Counts fiveMinutes,
      List<Point> samples,
      ResolvedLocation resolvedLocation) {}

  private final CityCatalog catalog;

  @Autowired
  SimulationApi(CityCatalog catalog) {
    this.catalog = catalog;
  }

  /** Direct constructor for unit tests exercising directory loading without Spring context. */
  SimulationApi(String directory) {
    this(new CityCatalog(directory));
  }

  static CityCatalog.Manifest validate(String city, Bundle data) throws IOException {
    return CityCatalog.validate(city, data);
  }

  static String format(Instant t, ZoneId zone) {
    return CityCatalog.format(t, zone);
  }

  @GetMapping("/cities")
  public List<City> cities() {
    return catalog.cities();
  }

  @GetMapping("/coverage")
  List<Coverage> coverage() {
    return catalog.coverage();
  }

  @GetMapping("/replay")
  ReplayStudy.Report replay() {
    return catalog.replay();
  }

  @GetMapping("/stops")
  public List<Station> stops(
      @RequestParam("city") String id, @RequestParam(value = "q", defaultValue = "") String q) {
    return catalog.stops(id, q);
  }

  @PostMapping("/simulations")
  public Receipt simulate(@RequestBody Input input) {
    boolean hasOriginCoords = input.originLat != null && input.originLon != null;
    boolean hasDestCoords = input.destinationLat != null && input.destinationLon != null;
    if (input.city == null
        || (input.origin == null && !hasOriginCoords)
        || (input.destination == null && !hasDestCoords))
      throw new Failure(
          400, "REQUIRED", "Specify city and origin/destination stations or coordinates.");

    String originId = input.origin;
    String destId = input.destination;
    Integer accessSeconds = input.accessSeconds;
    Integer egressSeconds = input.egressSeconds;
    Geo.NearbyStop snappedOrigin = null;
    Geo.NearbyStop snappedDest = null;

    if (originId == null && hasOriginCoords) {
      var near =
          catalog.nearestStops(
              input.city, input.originLat, input.originLon, "origin", 3, MAX_SNAP_METERS);
      if (near.isEmpty())
        throw Failure.invalid(
            "No station within 35 km of those origin coordinates in this city. Import a GTFS feed or use Custom mode.");
      snappedOrigin = near.getFirst();
      originId = snappedOrigin.id();
      if (accessSeconds == null) accessSeconds = snappedOrigin.walkSeconds();
    }
    if (destId == null && hasDestCoords) {
      var near =
          catalog.nearestStops(
              input.city, input.destinationLat, input.destinationLon, "destination", 5, MAX_SNAP_METERS);
      if (near.isEmpty())
        throw Failure.invalid(
            "No station within 35 km of those destination coordinates in this city. Import a GTFS feed or use Custom mode.");
      final String chosenOrigin = originId;
      snappedDest =
          near.stream()
              .filter(s -> !s.id().equals(chosenOrigin))
              .findFirst()
              .orElseThrow(
                  () ->
                      Failure.invalid(
                          "Origin and destination coordinates snapped to the same station."));
      destId = snappedDest.id();
      if (egressSeconds == null) egressSeconds = snappedDest.walkSeconds();
    }

    var w =
        catalog.resolveWindow(
            input.city,
            originId,
            destId,
            input.start,
            input.minutes,
            accessSeconds,
            egressSeconds,
            input.transferSeconds);
    int baseline = CityCatalog.bounded(input.baseline, 0, w.count() - 1);
    var deadline =
        input.deadline == null ? null : CityCatalog.parse(input.deadline, w.zone()).toInstant();
    catalog.acquireSlot();
    try {
      var profile = catalog.profile(w);
      var names = catalog.stopNames(w);
      var samples =
          IntStream.range(0, w.count())
              .mapToObj(i -> point(profile, i, deadline, w.zone(), names))
              .toList();
      ResolvedLocation resolved =
          snappedOrigin != null || snappedDest != null || hasOriginCoords || hasDestCoords
              ? new ResolvedLocation(
                  input.originLabel != null && !input.originLabel.isBlank()
                      ? input.originLabel.strip()
                      : names.apply(w.origin()),
                  input.originLat,
                  input.originLon,
                  w.origin().id(),
                  names.apply(w.origin()),
                  snappedOrigin != null ? snappedOrigin.distanceMeters() : null,
                  input.destinationLabel != null && !input.destinationLabel.isBlank()
                      ? input.destinationLabel.strip()
                      : names.apply(w.destination()),
                  input.destinationLat,
                  input.destinationLon,
                  w.destination().id(),
                  names.apply(w.destination()),
                  snappedDest != null ? snappedDest.distanceMeters() : null)
              : null;
      return new Receipt(
          w.city().id(),
          originId,
          destId,
          w.demo() ? "fictional" : "scheduled",
          w.city().zone(),
          CityCatalog.format(w.cutoff().toInstant(), w.zone()),
          "connection-scan-v1",
          w.demo() ? "F01" : "fixed-v1",
          catalog.sources(w),
          w.access(),
          w.egress(),
          w.transfer(),
          baseline,
          samples.get(baseline),
          CityCatalog.cliffOf(profile),
          profile.counts(1),
          profile.counts(5),
          samples,
          resolved);
    } finally {
      catalog.releaseSlot();
    }
  }

  static Point point(
      DepartureProfile p, int i, Instant deadline, ZoneId zone, Function<Stop, String> names) {
    var s = p.samples().get(i);
    String departure = CityCatalog.format(s.departure(), zone);
    if (!(s.result() instanceof Journey j))
      return new Point(departure, null, s.result().toString(), null, false, null, null, List.of());
    var window = p.freeWindow(i).orElseThrow();
    return new Point(
        departure,
        CityCatalog.format(j.arrival(), zone),
        "REACHABLE",
        window.freeMinutes(),
        window.lowerBound(),
        p.tax(i, 5).map(Duration::toSeconds).orElse(null),
        deadline == null ? null : s.margin(deadline).orElseThrow().toSeconds(),
        CityCatalog.legs(j, zone, names));
  }
}
