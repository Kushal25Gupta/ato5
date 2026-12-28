package app.fivemore.service;

import app.fivemore.engine.ConnectionScanRouter;
import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Receipt;
import app.fivemore.service.SimulationApi.ResolvedLocation;
import app.fivemore.timetable.Geo;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Spatial stop search, dynamic GTFS .zip import, and universal any-city custom schedules. */
@RestController
@RequestMapping("/v1")
final class LocationApi {
  private static final double DEFAULT_SEARCH_RADIUS_METERS = 35_000.0;

  record CustomInput(
      String cityName,
      String zone,
      String date,
      String originLabel,
      Double originLat,
      Double originLon,
      Double pickupLat,
      Double pickupLon,
      String destinationLabel,
      Double destinationLat,
      Double destinationLon,
      Double dropoffLat,
      Double dropoffLon,
      String startTime,
      Integer minutes,
      Integer accessSeconds,
      Integer egressSeconds,
      Integer transferSeconds,
      String serviceName,
      List<String> departures,
      String firstDeparture,
      String lastDeparture,
      Integer headwayMinutes,
      Integer rideMinutes,
      String hubName,
      String leg2ServiceName,
      List<String> leg2Departures,
      String leg2FirstDeparture,
      String leg2LastDeparture,
      Integer leg2HeadwayMinutes,
      Integer leg2RideMinutes) {}

  private final CityCatalog catalog;

  LocationApi(CityCatalog catalog) {
    this.catalog = catalog;
  }

  @GetMapping("/stops/nearest")
  List<Geo.NearbyStop> nearest(
      @RequestParam("city") String cityId,
      @RequestParam("lat") double lat,
      @RequestParam("lon") double lon,
      @RequestParam(value = "role", defaultValue = "") String role,
      @RequestParam(value = "limit", defaultValue = "5") int limit) {
    return catalog.nearestStops(cityId, lat, lon, role, limit, DEFAULT_SEARCH_RADIUS_METERS);
  }

  @PostMapping(value = "/cities/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  City importGtfs(
      @RequestParam("file") MultipartFile file,
      @RequestParam(value = "name", required = false) String name,
      @RequestParam(value = "date", required = false) String rawDate) {
    if (file == null || file.isEmpty()) throw Failure.invalid("Choose a GTFS .zip file to upload.");
    LocalDate parsedDate = null;
    if (rawDate != null && !rawDate.isBlank()) {
      try {
        parsedDate = LocalDate.parse(rawDate.strip());
      } catch (DateTimeParseException e) {
        throw Failure.invalid("Use YYYY-MM-DD for the optional service date.");
      }
    }
    try {
      String fallbackName =
          name != null && !name.isBlank()
              ? name
              : (file.getOriginalFilename() != null
                  ? file.getOriginalFilename().replaceFirst("(?i)\\.zip$", "")
                  : "Imported city");
      return catalog.importGtfs(fallbackName, parsedDate, file.getBytes());
    } catch (IOException e) {
      throw Failure.invalid("Could not read uploaded file.");
    }
  }

  @DeleteMapping("/cities/imported/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void removeImported(@PathVariable("id") String id) {
    catalog.deleteImported(id);
  }

  /**
   * Simulate a custom commute in ANY city/address/lat-lon worldwide — including cities without
   * public GTFS feeds (such as corporate cab/shuttle schedules or local buses).
   */
  @PostMapping("/custom/simulate")
  Receipt customSimulate(@RequestBody CustomInput in) {
    if (in == null) throw Failure.invalid("Provide a custom commute specification.");
    String cityName = nonBlank(in.cityName, "Custom city");
    String originLabel = nonBlank(in.originLabel, "Home");
    String destLabel = nonBlank(in.destinationLabel, "Destination");
    ZoneId zone = parseZone(in.zone);
    LocalDate date = parseDate(in.date, zone);
    LocalTime startLocal = parseTime(in.startTime == null ? "07:00" : in.startTime);
    int minutes = CityCatalog.bounded(in.minutes, 120, 180);
    if (minutes < 1) throw Failure.invalid("Window must be 1–180 minutes.");

    validateOptionalCoords(in.originLat, in.originLon, "origin");
    validateOptionalCoords(in.pickupLat, in.pickupLon, "pickup");
    validateOptionalCoords(in.destinationLat, in.destinationLon, "destination");
    validateOptionalCoords(in.dropoffLat, in.dropoffLon, "drop-off");

    Integer originDistMeters = null;
    int accessSeconds;
    if (in.accessSeconds != null) {
      accessSeconds = CityCatalog.bounded(in.accessSeconds, 300, 3600);
      if (in.originLat != null && in.originLon != null && in.pickupLat != null && in.pickupLon != null) {
        originDistMeters =
            (int) Math.round(Geo.haversineMeters(in.originLat, in.originLon, in.pickupLat, in.pickupLon));
      }
    } else if (in.originLat != null && in.originLon != null && in.pickupLat != null && in.pickupLon != null) {
      double d = Geo.haversineMeters(in.originLat, in.originLon, in.pickupLat, in.pickupLon);
      originDistMeters = (int) Math.round(d);
      accessSeconds = Geo.walkSeconds(d);
    } else {
      accessSeconds = 300;
    }

    Integer destDistMeters = null;
    int egressSeconds;
    if (in.egressSeconds != null) {
      egressSeconds = CityCatalog.bounded(in.egressSeconds, 180, 3600);
      if (in.destinationLat != null && in.destinationLon != null && in.dropoffLat != null && in.dropoffLon != null) {
        destDistMeters =
            (int) Math.round(Geo.haversineMeters(in.destinationLat, in.destinationLon, in.dropoffLat, in.dropoffLon));
      }
    } else if (in.destinationLat != null && in.destinationLon != null && in.dropoffLat != null && in.dropoffLon != null) {
      double d = Geo.haversineMeters(in.destinationLat, in.destinationLon, in.dropoffLat, in.dropoffLon);
      destDistMeters = (int) Math.round(d);
      egressSeconds = Geo.walkSeconds(d);
    } else {
      egressSeconds = 180;
    }

    int transferSeconds = CityCatalog.bounded(in.transferSeconds, 180, 3600);
    int ride1Minutes = boundedRange(in.rideMinutes == null ? 25 : in.rideMinutes, 1, 360, "Ride duration");
    List<LocalTime> leg1Times = resolveDepartures(in.departures, in.firstDeparture, in.lastDeparture, in.headwayMinutes);
    if (leg1Times.isEmpty())
      throw Failure.invalid("Provide at least one departure time or a valid frequency interval.");

    boolean hasLeg2 =
        (in.leg2Departures != null && !in.leg2Departures.isEmpty())
            || (in.leg2HeadwayMinutes != null && in.leg2HeadwayMinutes > 0);

    Stop originStop = new Stop("CUSTOM:ORIGIN");
    Stop hubStop = new Stop("CUSTOM:HUB");
    Stop destStop = new Stop("CUSTOM:DEST");
    Map<String, String> names = new HashMap<>();
    names.put(originStop.id(), originLabel);
    names.put(destStop.id(), destLabel);
    String hubName = nonBlank(in.hubName, "Interchange hub");
    names.put(hubStop.id(), hubName);

    var rides = new ArrayList<Connection>();
    var transfers = new ArrayList<Transfer>();
    String svc1 = nonBlank(in.serviceName, "L1");
    Stop leg1Target = hasLeg2 ? hubStop : destStop;
    int idx = 1;
    for (LocalTime depLocal : leg1Times) {
      var dep = date.atTime(depLocal).atZone(zone).toInstant();
      var arr = dep.plus(Duration.ofMinutes(ride1Minutes));
      rides.add(new Connection(svc1 + "-" + idx++, originStop, leg1Target, dep, arr, true, true));
    }

    if (hasLeg2) {
      int ride2Minutes =
          boundedRange(in.leg2RideMinutes == null ? 20 : in.leg2RideMinutes, 1, 360, "Second leg duration");
      List<LocalTime> leg2Times =
          resolveDepartures(
              in.leg2Departures,
              in.leg2FirstDeparture,
              in.leg2LastDeparture,
              in.leg2HeadwayMinutes);
      if (leg2Times.isEmpty())
        throw Failure.invalid("Provide valid departures or frequency for the second leg.");
      String svc2 = nonBlank(in.leg2ServiceName, "L2");
      int idx2 = 1;
      for (LocalTime depLocal : leg2Times) {
        var dep = date.atTime(depLocal).atZone(zone).toInstant();
        var arr = dep.plus(Duration.ofMinutes(ride2Minutes));
        rides.add(new Connection(svc2 + "-" + idx2++, hubStop, destStop, dep, arr, true, true));
      }
      transfers.add(new Transfer(hubStop, hubStop, Duration.ofSeconds(transferSeconds)));
    }
    rides.sort(Comparator.comparing(Connection::departure).thenComparing(Connection::tripId));

    var startInstant = date.atTime(startLocal).atZone(zone).toInstant();
    var cutoffInstant = startInstant.plus(Duration.ofHours(6));
    catalog.acquireSlot();
    try {
      var router = new ConnectionScanRouter(new Timetable(rides, transfers));
      var profile =
          DepartureProfile.simulate(
              router,
              new Request(
                  originStop,
                  destStop,
                  startInstant,
                  cutoffInstant,
                  Duration.ofSeconds(accessSeconds),
                  Duration.ofSeconds(egressSeconds)),
              minutes);
      var samples =
          IntStream.range(0, minutes)
              .mapToObj(
                  i ->
                      SimulationApi.point(
                          profile, i, null, zone, s -> names.getOrDefault(s.id(), s.id())))
              .toList();
      var resolved =
          new ResolvedLocation(
              originLabel,
              in.originLat,
              in.originLon,
              originStop.id(),
              originLabel,
              originDistMeters,
              destLabel,
              in.destinationLat,
              in.destinationLon,
              destStop.id(),
              destLabel,
              destDistMeters);
      return new Receipt(
          "custom:" + cityName.toLowerCase().replaceAll("[^a-z0-9]+", "-"),
          originStop.id(),
          destStop.id(),
          "custom",
          zone.getId(),
          CityCatalog.format(cutoffInstant, zone),
          "connection-scan-v1",
          "custom-schedule-v1",
          List.of(),
          accessSeconds,
          egressSeconds,
          transferSeconds,
          0,
          samples.getFirst(),
          CityCatalog.cliffOf(profile),
          profile.counts(1),
          profile.counts(5),
          samples,
          resolved);
    } finally {
      catalog.releaseSlot();
    }
  }

  private static List<LocalTime> resolveDepartures(
      List<String> explicit, String firstRaw, String lastRaw, Integer headwayMinutes) {
    if (explicit != null && !explicit.isEmpty()) {
      if (explicit.size() > 120) throw Failure.invalid("Use at most 120 custom departures per leg.");
      return explicit.stream().map(LocationApi::parseTime).distinct().sorted().toList();
    }
    if (headwayMinutes == null) return List.of();
    int headway = boundedRange(headwayMinutes, 2, 180, "Frequency");
    LocalTime first = parseTime(firstRaw == null ? "07:00" : firstRaw);
    LocalTime last = parseTime(lastRaw == null ? "10:00" : lastRaw);
    if (last.isBefore(first)) throw Failure.invalid("Last departure must be after first departure.");
    var out = new ArrayList<LocalTime>();
    for (LocalTime t = first; !t.isAfter(last) && out.size() < 120; ) {
      out.add(t);
      LocalTime next = t.plusMinutes(headway);
      if (!next.isAfter(t)) break;
      t = next;
    }
    return out;
  }

  private static void validateOptionalCoords(Double lat, Double lon, String label) {
    if ((lat == null) != (lon == null))
      throw Failure.invalid("Provide both latitude and longitude for " + label + ".");
    if (lat != null && !Geo.valid(lat, lon))
      throw Failure.invalid("Invalid latitude/longitude for " + label + ".");
  }

  private static int boundedRange(int v, int min, int max, String label) {
    if (v < min || v > max)
      throw Failure.invalid(label + " must be between " + min + " and " + max + " minutes.");
    return v;
  }

  private static ZoneId parseZone(String raw) {
    if (raw == null || raw.isBlank()) return ZoneId.of("UTC");
    try {
      return ZoneId.of(raw.strip());
    } catch (DateTimeException e) {
      throw Failure.invalid("Unknown IANA timezone: " + raw);
    }
  }

  private static LocalDate parseDate(String raw, ZoneId zone) {
    if (raw == null || raw.isBlank()) return LocalDate.now(zone);
    try {
      return LocalDate.parse(raw.strip());
    } catch (DateTimeParseException e) {
      throw Failure.invalid("Use YYYY-MM-DD for the date.");
    }
  }

  private static LocalTime parseTime(String raw) {
    if (raw == null || raw.isBlank()) throw Failure.invalid("Enter times as HH:MM.");
    try {
      String clean = raw.strip();
      return LocalTime.parse(clean.length() == 4 ? "0" + clean : clean);
    } catch (DateTimeParseException e) {
      throw Failure.invalid("Invalid time '" + raw + "'. Use 24-hour HH:MM.");
    }
  }

  private static String nonBlank(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value.strip();
  }
}
