package app.fivemore.service;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.timetable.NycStudy;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.databind.json.JsonMapper;

/** Frozen Times Square experiment. Never reads browser receipts, broker output or live traffic. */
final class LongIslandStudy {
  private static final Map<String, String> PINNED =
      Map.of(
          "LI", "1987077ff63ac7c2766873ac7d1b763fee578bf46754a54aa995a389bcdbfbcf",
          "NY", "acb122715bd90aeacf61f4559722ccf0b7de9c63317200a6dd7480246488f1e6");
  private static final ZoneId ZONE = ZoneId.of("America/New_York");
  private static final DateTimeFormatter HOME =
      DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(ZONE);
  private static final DateTimeFormatter ARRIVAL =
      DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZONE);

  record Cliff(
      String station,
      String homeBefore,
      String homeAfter,
      String arriveBefore,
      String arriveAfter,
      long penaltySeconds) {}

  record Stats(
      int solved,
      int unresolved,
      int free1,
      int comparable1,
      int free5,
      int comparable5,
      List<Cliff> worst) {}

  record Station(String id, String name, Stats stats) {}

  record Day(String date, Stats total, List<Station> stations) {}

  record Minute(String homeAfter, int comparable, int jumps, long penaltySeconds) {
    Minute add(long seconds) {
      return new Minute(
          homeAfter, comparable + 1, jumps + (seconds > 0 ? 1 : 0), penaltySeconds + seconds);
    }
  }

  record Report(List<NycStudy.Source> sources, List<Day> days, List<Minute> minutes) {
    String json() {
      // Put array members on separate lines without expanding every scalar to its own line.
      var printer =
          new DefaultPrettyPrinter()
              .withObjectIndenter(DefaultPrettyPrinter.NopIndenter.instance())
              .withArrayIndenter(new DefaultIndenter("  ", "\n"));
      return JsonMapper.shared().writer().with(printer).writeValueAsString(this) + "\n";
    }
  }

  /** Keep *all* equally costly home-minute pairs, even at the same station. */
  private static void consider(List<Cliff> worst, Cliff candidate) {
    if (!worst.isEmpty()) {
      long best = worst.getFirst().penaltySeconds();
      if (candidate.penaltySeconds() < best) return;
      if (candidate.penaltySeconds() > best) worst.clear();
    }
    worst.add(candidate);
  }

  static Stats measure(String station, DepartureProfile profile, Map<String, Minute> minutes) {
    var samples = profile.samples();
    int solved = (int) samples.stream().filter(s -> s.result() instanceof Journey).count();
    var one = profile.counts(1);
    var five = profile.counts(5);
    var worst = new ArrayList<Cliff>();
    for (int i = 1; i < samples.size(); i++) {
      var delta = profile.tax(i - 1, 1);
      if (delta.isEmpty()) continue; // Neither a zero-cost pair nor an infinite penalty.
      var before = samples.get(i - 1);
      var after = samples.get(i);
      String later = HOME.format(after.departure());
      long seconds = delta.get().toSeconds();
      minutes.put(later, minutes.getOrDefault(later, new Minute(later, 0, 0, 0)).add(seconds));
      if (seconds == 0) continue;
      consider(
          worst,
          new Cliff(
              station,
              HOME.format(before.departure()),
              later,
              ARRIVAL.format(((Journey) before.result()).arrival()),
              ARRIVAL.format(((Journey) after.result()).arrival()),
              seconds));
    }
    return new Stats(
        solved,
        samples.size() - solved,
        one.free(),
        one.comparable(),
        five.free(),
        five.comparable(),
        List.copyOf(worst));
  }

  static Stats aggregate(List<Station> stations) {
    int solved = 0, unresolved = 0, free1 = 0, comparable1 = 0, free5 = 0, comparable5 = 0;
    var worst = new ArrayList<Cliff>();
    for (var station : stations) {
      var stats = station.stats();
      solved += stats.solved();
      unresolved += stats.unresolved();
      free1 += stats.free1();
      comparable1 += stats.comparable1();
      free5 += stats.free5();
      comparable5 += stats.comparable5();
      stats.worst().forEach(cliff -> consider(worst, cliff));
    }
    worst.sort(Comparator.comparing(Cliff::homeBefore).thenComparing(Cliff::station));
    return new Stats(
        solved, unresolved, free1, comparable1, free5, comparable5, List.copyOf(worst));
  }

  static Report measure(Path directory) throws IOException {
    var work = BatchWork.longIslandWeek(directory);
    // BatchWork already enforces identical source identities across all seven service dates.
    var sources = work.chunk(work.keys().getFirst()).study().sources();
    if (sources.size() != PINNED.size()
        || sources.stream().anyMatch(s -> !s.digest().equals(PINNED.get(s.name())))) {
      throw new IOException("Expected the pinned Long Island study feeds; review the ZIP hashes");
    }
    var byDate = new TreeMap<String, List<Station>>();
    var minutes = new TreeMap<String, Minute>();
    for (String key : work.keys()) {
      var chunk = work.chunk(key);
      var origin = chunk.origin();
      var profile = chunk.study().profile(origin, NycStudy.TIMES, 0, 120, 600, 300);
      byDate
          .computeIfAbsent(key.substring(0, 10), date -> new ArrayList<>())
          .add(
              new Station(
                  origin.id(),
                  chunk.study().stopName(origin),
                  measure(origin.id(), profile, minutes)));
    }
    var days = new ArrayList<Day>();
    byDate.forEach((date, stations) -> days.add(new Day(date, aggregate(stations), stations)));
    return new Report(sources, days, List.copyOf(minutes.values()));
  }
}
