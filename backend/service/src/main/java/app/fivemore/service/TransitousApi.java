package app.fivemore.service;

import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.TransitousClient.PlaceHit;
import app.fivemore.service.TransitousSimulator.Spec;
import app.fivemore.service.TransitousSimulator.WorldPlan;
import app.fivemore.timetable.Geo;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Worldwide open-transit bus & train simulation and "Rescue me" road comparison via Transitous. */
@RestController
@RequestMapping("/v1/world")
final class TransitousApi {
  private static final double MIN_DISTANCE_METERS = 100.0;
  private static final double MAX_DISTANCE_METERS = 400_000.0;

  record Status(boolean enabled, String sourcesUrl, int dailyRemainingBudget, boolean hasOsrm) {}

  record SimulateInput(
      Double originLat,
      Double originLon,
      String originLabel,
      Double destinationLat,
      Double destinationLon,
      String destinationLabel,
      String zone,
      String when,
      String date,
      String startTime,
      Integer windowMinutes,
      String deadline,
      Integer prepMinutes,
      Integer bufferMinutes,
      Integer cabMinutesOverride) {}

  private final TransitousClient client;
  private final Clock clock;
  private final Semaphore slots = new Semaphore(4);

  @Autowired
  TransitousApi(
      @Value("${ato5.transitous.enabled:false}") boolean enabled,
      @Value("${ato5.transitous.base-url:https://api.transitous.org}") String baseUrl,
      @Value(
              "${ato5.transitous.user-agent:ato5/0.13 (open-source local learning project;"
                  + " non-commercial)}")
          String userAgent,
      @Value("${ato5.osrm.url:}") String osrmUrl,
      @Value("${ato5.transitous.daily-limit:600}") int dailyLimit) {
    this(
        new TransitousClient(
            enabled,
            baseUrl,
            userAgent,
            osrmUrl,
            dailyLimit,
            Clock.systemUTC(),
            TransitousClient.httpTransport()),
        Clock.systemUTC());
  }

  TransitousApi(TransitousClient client, Clock clock) {
    this.client = client;
    this.clock = clock;
  }

  @GetMapping("/status")
  Status status() {
    return new Status(
        client.enabled(), TransitousClient.SOURCES_URL, client.remainingBudget(), client.hasOsrm());
  }

  @GetMapping("/places")
  List<PlaceHit> places(
      @RequestParam("q") String q, @RequestParam(value = "lang", defaultValue = "en") String lang) {
    if (!slots.tryAcquire())
      throw new Failure(429, "BUSY", "Place search is busy. Please try again in a moment.");
    try {
      return client.geocode(q, lang);
    } catch (Failure f) {
      throw f;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Failure(503, "INTERRUPTED", "Place search interrupted. Please retry.");
    } catch (IOException | RuntimeException e) {
      throw new Failure(
          503,
          "GEOCODE_UNAVAILABLE",
          "Could not reach Transitous place search. You can enter latitude/longitude directly.");
    } finally {
      slots.release();
    }
  }

  @PostMapping("/simulate")
  WorldPlan simulate(@RequestBody SimulateInput in) {
    if (in == null
        || in.originLat() == null
        || in.originLon() == null
        || in.destinationLat() == null
        || in.destinationLon() == null)
      throw Failure.invalid("Choose both an origin and destination (or enter coordinates).");
    if (!Geo.valid(in.originLat(), in.originLon())
        || !Geo.valid(in.destinationLat(), in.destinationLon()))
      throw Failure.invalid("Origin or destination coordinates are out of range.");

    double meters =
        Geo.haversineMeters(
            in.originLat(), in.originLon(), in.destinationLat(), in.destinationLon());
    if (meters < MIN_DISTANCE_METERS)
      throw Failure.invalid("Origin and destination are less than 100 m apart.");
    if (meters > MAX_DISTANCE_METERS)
      throw Failure.invalid("Keep trips within 400 km for a daily commute simulation.");

    ZoneId zone = parseZone(in.zone());
    String when = in.when() == null || in.when().isBlank() ? "tomorrow" : in.when().strip();
    int windowMinutes = bounded(in.windowMinutes(), 120, 30, 120, "Window");
    int prepMinutes = bounded(in.prepMinutes(), 20, 1, 240, "Get ready time");
    int bufferMinutes = bounded(in.bufferMinutes(), 5, 0, 120, "Safety buffer");
    Integer cabOverride =
        in.cabMinutesOverride() == null
            ? null
            : bounded(in.cabMinutesOverride(), 30, 1, 360, "Cab duration");

    LocalDate today = LocalDate.now(clock.withZone(zone));
    LocalDate date;
    Instant start;
    boolean datedQuery;

    switch (when) {
      case "now" -> {
        start = clock.instant().truncatedTo(ChronoUnit.MINUTES).plusSeconds(60);
        date = start.atZone(zone).toLocalDate();
        datedQuery = false;
      }
      case "tomorrow" -> {
        date = today.plusDays(1);
        LocalTime t = parseTimeOrDefault(in.startTime(), LocalTime.of(7, 0));
        start = resolve(date, t, zone);
        datedQuery = true;
      }
      case "date" -> {
        date = parseDate(in.date());
        LocalTime t = parseTimeOrDefault(in.startTime(), LocalTime.of(7, 0));
        start = resolve(date, t, zone);
        datedQuery = true;
      }
      default -> throw Failure.invalid("Choose now, tomorrow, or date.");
    }

    LocalTime deadline =
        in.deadline() == null || in.deadline().isBlank() ? null : parseTime(in.deadline());

    if (datedQuery && start.isBefore(clock.instant()))
      throw Failure.invalid("Choose a future start or use Now.");
    if (deadline != null && !resolve(date, deadline, zone).isAfter(start))
      throw Failure.invalid("Choose an arrival time after the start on the same local day.");
    // A repeated local hour cannot be represented unambiguously in an Android calendar import.
    var transition = zone.getRules().nextTransition(start.minusSeconds(1));
    if (transition != null
        && transition.getInstant().isBefore(start.plusSeconds(windowMinutes * 60L)))
      throw Failure.invalid("Choose a departure window outside the local clock change.");

    String originLabel = cleanLabel(in.originLabel(), "Origin");
    String destLabel = cleanLabel(in.destinationLabel(), "Destination");

    // Request window + 30 min tail so departures near the end still have feasible rides.
    int searchWindowSeconds = (windowMinutes + 30) * 60;

    if (!slots.tryAcquire())
      throw new Failure(429, "BUSY", "The planner is busy. Please retry shortly.");
    try {
      var data =
          client.plan(
              in.originLat(),
              in.originLon(),
              in.destinationLat(),
              in.destinationLon(),
              start,
              searchWindowSeconds,
              datedQuery);
      if (!data.originZone().isBlank()
          && !parseZone(data.originZone())
              .getRules()
              .getOffset(start)
              .equals(zone.getRules().getOffset(start)))
        throw Failure.invalid(
            "Time zone does not match the starting point. Check the origin and zone.");
      var spec =
          new Spec(
              originLabel,
              in.originLat(),
              in.originLon(),
              destLabel,
              in.destinationLat(),
              in.destinationLon(),
              zone,
              date,
              start,
              windowMinutes,
              deadline,
              prepMinutes,
              bufferMinutes,
              cabOverride);
      return TransitousSimulator.simulate(spec, data);
    } catch (Failure f) {
      throw f;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Failure(503, "INTERRUPTED", "Transit lookup interrupted. Please retry.");
    } catch (IOException | RuntimeException e) {
      throw new Failure(
          503,
          "TRANSITOUS_UNAVAILABLE",
          "Could not fetch open transit schedules from Transitous right now. Try again shortly or"
              + " use Manual schedule.");
    } finally {
      slots.release();
    }
  }

  private static ZoneId parseZone(String raw) {
    if (raw == null || !ZoneId.getAvailableZoneIds().contains(raw.strip()))
      throw Failure.invalid("Choose the origin’s IANA time zone, for example Asia/Kolkata.");
    return ZoneId.of(raw.strip());
  }

  private static Instant resolve(LocalDate date, LocalTime time, ZoneId zone) {
    var local = date.atTime(time);
    var offsets = zone.getRules().getValidOffsets(local);
    if (offsets.size() != 1)
      throw Failure.invalid("This local time is skipped or repeated. Choose another time.");
    return local.toInstant(offsets.getFirst());
  }

  private static LocalDate parseDate(String raw) {
    if (raw == null || raw.isBlank()) throw Failure.invalid("Choose a travel date.");
    try {
      return LocalDate.parse(raw.strip());
    } catch (DateTimeParseException e) {
      throw Failure.invalid("Use YYYY-MM-DD for the travel date.");
    }
  }

  private static LocalTime parseTimeOrDefault(String raw, LocalTime fallback) {
    if (raw == null || raw.isBlank()) return fallback;
    return parseTime(raw);
  }

  private static LocalTime parseTime(String raw) {
    try {
      String clean = raw.strip();
      if (!clean.matches("[0-9]{1,2}:[0-9]{2}"))
        throw Failure.invalid("Use 24-hour HH:MM time format.");
      return LocalTime.parse(clean.length() == 4 ? "0" + clean : clean);
    } catch (DateTimeParseException e) {
      throw Failure.invalid("Use 24-hour HH:MM time format.");
    }
  }

  private static int bounded(Integer raw, int fallback, int min, int max, String label) {
    int v = raw == null ? fallback : raw;
    if (v < min || v > max)
      throw Failure.invalid(label + " must be between " + min + " and " + max + ".");
    return v;
  }

  private static String cleanLabel(String raw, String fallback) {
    if (raw == null || raw.isBlank()) return fallback;
    String s = raw.replaceAll("[\\r\\n\\t]+", " ").strip();
    return s.length() > 90 ? s.substring(0, 90) : s;
  }
}
