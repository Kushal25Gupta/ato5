package app.fivemore.timetable;

import app.fivemore.engine.ConnectionScanRouter;
import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Local schedule experiment, not a full NYC trip planner or an actual-service reconstruction. */
public final class NycStudy {
  public static final Stop PORT = new Stop("LI:171");
  public static final Stop JAMAICA = new Stop("LI:102");
  public static final Stop PENN = new Stop("LI:237");
  public static final Stop GRAND = new Stop("LI:349");
  public static final Stop TIMES = new Stop("NYC:TimesSquare");
  private static final DateTimeFormatter CLOCK =
      DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ScheduleFeed.ZONE);

  private record Link(Stop hub, Stop platform, Stop target, int walkMinutes) {}

  private static final List<Link> LINKS =
      List.of(
          new Link(PENN, new Stop("NY:128N"), new Stop("NY:127N"), 5),
          new Link(GRAND, new Stop("NY:723S"), new Stop("NY:725S"), 10),
          new Link(GRAND, new Stop("NY:901N"), new Stop("NY:902N"), 10));

  public record Source(String name, String version, String digest) {}

  public List<Source> sources() {
    return feeds.stream().map(f -> new Source(f.name(), f.version(), f.digest())).toList();
  }

  public String stopName(Stop stop) {
    for (var feed : feeds) {
      if (stop.id().startsWith(feed.name() + ":"))
        return feed.names().getOrDefault(stop.id().substring(feed.name().length() + 1), stop.id());
    }
    return stop.equals(TIMES) ? "Times Square" : stop.id();
  }

  private final LocalDate date;
  private final Timetable table;
  private final ConnectionScanRouter router;
  private final int segmentCount;
  private final List<ScheduleFeed> feeds;

  private NycStudy(LocalDate date, Timetable table, List<ScheduleFeed> feeds) {
    this.date = date;
    this.table = table;
    this.router = new ConnectionScanRouter(table);
    this.segmentCount = table.connections().size();
    this.feeds = List.copyOf(feeds);
  }

  public List<Geo.StopPoint> stopPoints() {
    var activeStops = new java.util.HashSet<String>();
    for (var c : table.connections()) {
      activeStops.add(c.from().id());
      activeStops.add(c.to().id());
    }
    var out = new ArrayList<Geo.StopPoint>();
    for (var feed : feeds) {
      if (!feed.name().equals("LI")) continue;
      for (var entry : feed.names().entrySet()) {
        String fullId = "LI:" + entry.getKey();
        if (!activeStops.contains(fullId)) continue;
        double[] c = feed.coords().get(entry.getKey());
        if (c != null) out.add(new Geo.StopPoint(fullId, entry.getValue(), c[0], c[1]));
      }
    }
    if (feeds.size() > 1) {
      out.add(new Geo.StopPoint(TIMES.id(), "Times Square", 40.7559, -73.9871));
    }
    out.sort(java.util.Comparator.comparing(Geo.StopPoint::name).thenComparing(Geo.StopPoint::id));
    return List.copyOf(out);
  }

  public boolean hasStop(Stop stop) {
    if (stop.equals(TIMES)) return feeds.size() > 1;
    for (var c : table.connections()) {
      if (c.from().equals(stop) || c.to().equals(stop)) return true;
    }
    return false;
  }

  public Timetable timetable() {
    return table;
  }

  public static NycStudy load(LocalDate date, Path railZip, Path subwayZip) throws IOException {
    var start = date.atTime(7, 0).atZone(ScheduleFeed.ZONE).toInstant();
    return load(date, railZip, subwayZip, start, start.plusSeconds(21600));
  }

  /** Separate daily index. Use timetable() with an explicit search window, not the 07:00 study. */
  public static NycStudy loadDay(LocalDate date, Path railZip, Path subwayZip) throws IOException {
    return load(
        date,
        railZip,
        subwayZip,
        date.atStartOfDay(ScheduleFeed.ZONE).toInstant(),
        date.plusDays(1).atStartOfDay(ScheduleFeed.ZONE).toInstant());
  }

  private static NycStudy load(
      LocalDate date,
      Path railZip,
      Path subwayZip,
      java.time.Instant startAt,
      java.time.Instant endAt)
      throws IOException {
    var rail = ScheduleFeed.read(railZip, "LI", date, Set.of(), startAt, endAt);
    verify(rail, PORT, "Port Washington");
    verify(rail, JAMAICA, "Jamaica");
    verify(rail, PENN, "Penn Station");
    var rides = new ArrayList<>(rail.rides());
    var transfers = new ArrayList<Transfer>();
    for (String id : rail.names().keySet()) {
      var stop = new Stop("LI:" + id);
      transfers.add(new Transfer(stop, stop, Duration.ofMinutes(3)));
    }
    if (subwayZip == null)
      return new NycStudy(date, new Timetable(rides, transfers), List.of(rail));
    verify(rail, GRAND, "Grand Central");
    var metro =
        ScheduleFeed.read(
            subwayZip, "NY", date, Set.of("1", "2", "3", "7", "7X", "GS"), startAt, endAt);
    // Keep whole rides along the designated final subway legs, including intermediate stops.
    var trips = new HashMap<String, List<Connection>>();
    for (var c : metro.rides()) trips.computeIfAbsent(c.tripId(), k -> new ArrayList<>()).add(c);
    for (var link : LINKS) {
      verify(
          metro,
          link.platform,
          link.hub.equals(PENN) ? "34 St-Penn Station" : "Grand Central-42 St");
      verify(metro, link.target, "Times Sq-42 St");
      transfers.add(new Transfer(link.hub, link.platform, Duration.ofMinutes(link.walkMinutes)));
      transfers.add(new Transfer(link.target, TIMES, Duration.ZERO));
      int count = 0;
      for (var legs : trips.values()) {
        int start = -1;
        for (int i = 0; i < legs.size(); i++) {
          var c = legs.get(i);
          if (c.from().equals(link.platform) && c.pickupAllowed()) start = i;
          if (start >= 0 && c.to().equals(link.target) && c.dropOffAllowed()) {
            rides.addAll(legs.subList(start, i + 1));
            count++;
            break;
          }
        }
      }
      if (count == 0)
        throw new IOException(
            "Missing subway coverage: " + link.platform.id() + " to " + link.target.id());
    }
    return new NycStudy(date, new Timetable(rides, transfers), List.of(rail, metro));
  }

  private static void verify(ScheduleFeed feed, Stop stop, String expected) throws IOException {
    String id = stop.id().split(":")[1];
    if (!expected.equals(feed.names().get(id)))
      throw new IOException("Review station mapping: " + stop.id() + " expected " + expected);
  }

  DepartureProfile profile(Stop origin, Stop destination) {
    return profile(origin, destination, 0, 120, 600, 300);
  }

  /** Morning offsets count minutes from 07:00 local; all requests share the 13:00 cutoff. */
  public DepartureProfile profile(
      Stop origin, Stop destination, int offset, int minutes, int access, int egress) {
    if (destination.equals(TIMES) && feeds.size() < 2)
      throw new IllegalStateException("Missing subway feed; Penn fallback only");
    if (origin.equals(destination)
        || !hasStop(origin)
        || !hasStop(destination)
        || offset < 0
        || minutes < 1
        || minutes > 180
        || offset > 360 - minutes
        || access < 0
        || access > 3600
        || egress < 0
        || egress > 3600) throw new IllegalArgumentException("Unsupported NYC corridor or window");
    var start = date.atTime(7, 0).atZone(ScheduleFeed.ZONE);
    return DepartureProfile.simulate(
        router,
        new Request(
            origin,
            destination,
            start.plusMinutes(offset).toInstant(),
            start.plusHours(6).toInstant(),
            Duration.ofSeconds(access),
            Duration.ofSeconds(egress)),
        minutes);
  }

  private void report(Stop origin, Stop destination, boolean csv) {
    long started = System.nanoTime();
    var p = profile(origin, destination);
    long elapsed = System.nanoTime() - started;
    if (csv) {
      for (var sample : p.samples())
        System.out.printf(
            "%s,%s,%s,%s%n",
            origin.id(),
            destination.id(),
            CLOCK.format(sample.departure()),
            sample.result() instanceof Journey j ? CLOCK.format(j.arrival()) : sample.result());
      return;
    }
    var c = p.counts(1);
    var five = p.counts(5);
    String from = origin.equals(PORT) ? "Port Washington" : "Jamaica";
    String to = destination.equals(TIMES) ? "Times Square" : "Penn Station (fallback)";
    System.out.printf(
        Locale.ROOT,
        "%n%s → %s | %.2f ms | +1 free %d/%d | +5 free %d/%d | lost %d%n",
        from,
        to,
        elapsed / 1e6,
        c.free(),
        c.comparable(),
        five.free(),
        five.comparable(),
        c.lostService());
    if (c.comparable() != c.possible())
      System.out.println("Incomplete coverage: no full-window cliff reported.");
    else
      p.worstCliff()
          .ifPresentOrElse(
              cliff -> {
                long s = cliff.penalty().toSeconds();
                System.out.printf(
                    "Cliff %s → %s: +%d min %02d sec (%d occurrence(s))%n",
                    CLOCK.format(cliff.before().departure()),
                    CLOCK.format(cliff.after().departure()),
                    s / 60,
                    s % 60,
                    cliff.ties());
                for (var sample : List.of(cliff.before(), cliff.after())) {
                  var journey = (Journey) sample.result();
                  System.out.printf(
                      "  %s → %s",
                      CLOCK.format(sample.departure()), CLOCK.format(journey.arrival()));
                  var legs = journey.rides();
                  for (int i = 0; i < legs.size(); ) {
                    var leg = legs.get(i++);
                    while (i < legs.size() && legs.get(i).tripId().equals(leg.tripId())) i++;
                    var last = legs.get(i - 1);
                    System.out.printf(
                        " | %s %s %s → %s %s",
                        leg.tripId(),
                        leg.from().id(),
                        CLOCK.format(leg.departure()),
                        last.to().id(),
                        CLOCK.format(last.arrival()));
                  }
                  System.out.println();
                }
              },
              () -> System.out.println("No positive cliff."));
  }

  // End-to-end smoke timing, not a concurrent API load test.
  private void benchmark() {
    var destinations = feeds.size() == 2 ? List.of(TIMES, PENN) : List.of(PENN);
    var times = new ArrayList<Long>();
    for (int round = 0; round < 15; round++) {
      for (var origin : List.of(PORT, JAMAICA))
        for (var destination : destinations) {
          long start = System.nanoTime();
          var result = profile(origin, destination);
          result.worstCliff();
          result.counts(5);
          if (round >= 5) times.add(System.nanoTime() - start);
        }
    }
    times.sort(Long::compare);
    System.out.printf(
        Locale.ROOT,
        "Warm profiles n=%d, median %.2f ms, p95 %.2f ms (nearest rank, serial)%n",
        times.size(),
        times.get((times.size() - 1) / 2) / 1e6,
        times.get((int) Math.ceil(0.95 * times.size()) - 1) / 1e6);
  }

  public static void main(String[] args) throws IOException {
    if (args.length < 3
        || args.length > 4
        || (args.length == 4 && !Set.of("--csv", "--benchmark").contains(args[3])))
      throw new IllegalArgumentException(
          "Usage: NycStudy DATE LIRR.zip SUBWAY.zip|--penn-only [--csv|--benchmark]");
    long started = System.nanoTime();
    var study =
        load(
            LocalDate.parse(args[0]),
            Path.of(args[1]),
            args[2].equals("--penn-only") ? null : Path.of(args[2]));
    System.err.printf(
        Locale.ROOT,
        "MTA timetable experiment | %s America/New_York 07:00–08:59 | cutoff 13:00 | import %.2f"
            + " ms%n",
        study.date,
        (System.nanoTime() - started) / 1e6);
    System.err.println(
        "Fixed policy v1: 10 min access, 3 min train change, Penn 5 / Grand Central 10 total"
            + " interchange, 5 egress. Not live. Source transfer rows replaced by scenario"
            + " assumptions.");
    for (var feed : study.feeds)
      System.err.printf(
          "%s version=%s sha256=%s activeServices=%d sourceTransferRows=%d%n",
          feed.name(), feed.version(), feed.digest(), feed.services(), feed.sourceTransferRows());
    System.err.println("Indexed segments: " + study.segmentCount);
    if (args.length == 4 && args[3].equals("--benchmark")) {
      study.benchmark();
      return;
    }
    boolean csv = args.length == 4;
    if (csv) System.out.println("origin,destination,departure,arrival");
    for (var origin : List.of(PORT, JAMAICA)) {
      if (study.feeds.size() == 2) study.report(origin, TIMES, csv);
      study.report(origin, PENN, csv);
    }
  }
}
