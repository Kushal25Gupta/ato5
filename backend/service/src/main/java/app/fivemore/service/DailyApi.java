package app.fivemore.service;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.AskApi.Route;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Receipt;
import app.fivemore.service.SimulationApi.Station;
import app.fivemore.timetable.NycStudy;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Daily New York queries are never stored in, or mistaken for, the frozen study. */
@RestController
@RequestMapping("/v1/daily")
final class DailyApi {
  static final ZoneId NYC = ZoneId.of("America/New_York");

  record Input(String when, Route route) {}

  record Question(String when, Route route, String question) {}

  record Plan(
      City city,
      Receipt receipt,
      String status,
      Instant calculatedAt,
      Instant scheduleFetchedAt,
      Instant feedTimestamp,
      int updatedTrips,
      int cancelledTrips,
      int ignoredUpdates,
      List<Integer> matchedStarts) {}

  private final Clock clock;
  private final DailyFeeds feeds;
  private final LirrRealtime realtime;
  private final AskApi ask;
  private final Semaphore slots = new Semaphore(2);

  @Autowired
  DailyApi(
      @Value("${ato5.data:.local-data}") String directory,
      @Value("${ato5.daily.online:false}") boolean online,
      AskApi ask) {
    this(
        Clock.systemUTC(),
        new DailyFeeds(Path.of(directory), Clock.systemUTC(), online ? new DailyFeeds.Mta() : null),
        online ? new LirrRealtime() : null,
        ask);
  }

  DailyApi(Clock clock, DailyFeeds feeds, LirrRealtime realtime, AskApi ask) {
    this.clock = clock;
    this.feeds = feeds;
    this.realtime = realtime;
    this.ask = ask;
  }

  @PostMapping("/ask")
  AskApi.Answer answer(@RequestBody Question q) {
    if (q.question() == null || q.question().isBlank() || q.question().length() > 320)
      throw Failure.invalid("Please ask a short timetable question.");
    var plan = run(new Input(q.when(), q.route()));
    String question =
        q.question()
            .replaceAll("(?i)\\b" + (q.when().equals("now") ? "today" : "tomorrow") + "\\b", " ")
            .strip();
    var result = ask.answer(new AskApi.Input(question, q.route()), plan);
    if (!date(q.when()).toString().equals(result.date())
        || (q.when().equals("now")
            && (clock.instant().isAfter(plan.calculatedAt().plusSeconds(60))
                || (result.departure() != null
                    && !Instant.parse(result.departure()).isAfter(clock.instant())))))
      throw Failure.invalid("The departure window changed. Check the route again.");
    return result;
  }

  private LocalDate date(String when) {
    var today = LocalDate.now(clock.withZone(NYC));
    return switch (when) {
      case "now" -> today;
      case "tomorrow" -> today.plusDays(1);
      default -> throw Failure.invalid("Choose now or tomorrow.");
    };
  }

  @PostMapping
  Plan run(@RequestBody Input input) {
    var r = input.route();
    if (input.when() == null
        || r == null
        || !"nyc".equals(r.city())
        || r.origin() == null
        || !r.origin().matches("LI:[a-zA-Z0-9_-]{1,24}")
        || !(NycStudy.TIMES.id().equals(r.destination())
            || NycStudy.PENN.id().equals(r.destination()))
        || r.origin().equals(r.destination())
        || (r.transferSeconds() != null && r.transferSeconds() != 180))
      throw Failure.invalid("Choose a New York rail origin and Times Square or Penn Station.");
    var date = date(input.when());
    int access = CityCatalog.bounded(r.accessSeconds(), 600, 3600),
        egress = CityCatalog.bounded(r.egressSeconds(), 300, 3600);
    if (!slots.tryAcquire())
      throw new Failure(429, "BUSY", "The planner is busy. Please check again shortly.");
    try {
      var day = feeds.day(date);
      boolean today = input.when().equals("now");
      var table = day.study().timetable();
      var live =
          today && day.downloadedAt() != null && realtime != null
              ? realtime.apply(table, date)
              : new LirrRealtime.Snapshot(
                  table,
                  !today ? "NOT_TODAY" : realtime == null ? "OFFLINE" : "UNAVAILABLE",
                  null,
                  Set.of(),
                  0,
                  0);
      Instant now = clock.instant();
      if (!date.equals(date(input.when())))
        throw Failure.invalid("The date changed. Refresh to check again.");
      var start =
          today
              ? now.truncatedTo(ChronoUnit.MINUTES).plusSeconds(60)
              : date.atTime(7, 0).atZone(NYC).toInstant();
      var midnight = date.plusDays(1).atStartOfDay(NYC).toInstant();
      var cutoff =
          start.plusSeconds(21600).isBefore(midnight)
              ? start.plusSeconds(21600)
              : midnight.minusSeconds(1);
      int count = (int) Math.min(120, Duration.between(start, cutoff).toMinutes());
      if (count < 2) throw Failure.invalid("Not enough time left today. Try tomorrow morning.");
      var stops =
          day.study().stopPoints().stream()
              .filter(s -> !s.id().equals(NycStudy.GRAND.id()))
              .map(s ->
                  new Station(
                      s.id(),
                      s.name(),
                      s.id().equals(NycStudy.TIMES.id()) || s.id().equals(NycStudy.PENN.id())
                          ? "destination"
                          : "origin"))
              .toList();
      var city =
          new City(
              "nyc",
              "New York City",
              date.toString(),
              NYC.getId(),
              CityCatalog.format(start, NYC),
              count,
              access,
              egress,
              180,
              stops,
              "MTA LIRR and selected subway links. Estimates only.",
              null,
              null,
              false,
              false);
      var origin = CityCatalog.stop(city, r.origin(), "origin");
      var destination = CityCatalog.stop(city, r.destination(), "destination");
      var request =
          new Request(
              origin,
              destination,
              start,
              cutoff,
              Duration.ofSeconds(access),
              Duration.ofSeconds(egress));
      var profile = DepartureProfile.simulate(live.timetable(), request, count);
      var samples =
          IntStream.range(0, count)
              .mapToObj(i -> SimulationApi.point(profile, i, null, NYC, day.study()::stopName))
              .toList();
      var matched =
          IntStream.range(0, count)
              .filter(i ->
                  samples.get(i).legs().stream()
                      .anyMatch(l -> live.updatedTrips().contains(l.trip())))
              .boxed()
              .toList();
      var receipt =
          new Receipt(
              "nyc",
              r.origin(),
              r.destination(),
              "scheduled",
              NYC.getId(),
              CityCatalog.format(cutoff, NYC),
              "connection-scan-v1",
              "daily-nyc-v1",
              day.study().sources(),
              access,
              egress,
              180,
              0,
              samples.getFirst(),
              CityCatalog.cliffOf(profile),
              profile.counts(1),
              profile.counts(5),
              samples,
              null);
      return new Plan(
          city,
          receipt,
          live.status(),
          now,
          day.downloadedAt(),
          live.feedTimestamp(),
          live.updatedTrips().size(),
          live.cancelledTrips(),
          live.ignoredUpdates(),
          matched);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new Failure(503, "INTERRUPTED", "Timetable check interrupted. Retry shortly.");
    } catch (IOException | IllegalArgumentException | IllegalStateException invalid) {
      throw new Failure(
          503,
          "NO_DAILY_FEED",
          "No validated timetable for this date. Check the operator rather than relying on the"
              + " saved study.");
    } finally {
      slots.release();
    }
  }
}
