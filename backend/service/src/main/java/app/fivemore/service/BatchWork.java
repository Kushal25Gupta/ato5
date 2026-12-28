package app.fivemore.service;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.timetable.NycStudy;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAccumulator;

/** Scheduled NYC only. Each worker pins the daily indexes for its lifetime. */
final class BatchWork {
  record Result(String digest, int solved, int unresolved, int free, int comparable) {}

  record Chunk(NycStudy study, Stop origin) {}

  private static final List<Stop> DESTINATIONS = List.of(NycStudy.TIMES, NycStudy.PENN);
  private static final DateTimeFormatter CLOCK =
      DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.of("America/New_York"));
  private final Map<String, Chunk> chunks;
  private final List<String> keys;
  private final String digest;

  BatchWork(Path directory) throws IOException {
    this(directory, 4, 8, false);
  }

  /** Full 7-day sweep (Mon Jan 4 – Sun Jan 10, 2027) across every active non-Manhattan LIRR origin. */
  static BatchWork longIslandWeek(Path directory) throws IOException {
    return new BatchWork(directory, 4, 10, true);
  }

  private BatchWork(Path directory, int startDay, int endDay, boolean allStations) throws IOException {
    var plan = new TreeMap<String, Chunk>();
    List<NycStudy.Source> sources = null;
    for (int day = startDay; day <= endDay; day++) {
      var date = LocalDate.of(2027, 1, day);
      var study =
          NycStudy.load(date, directory.resolve("lirr.zip"), directory.resolve("subway.zip"));
      if (sources == null) sources = study.sources();
      else if (!sources.equals(study.sources()))
        throw new IOException("NYC feed changed between dates");
      List<Stop> origins =
          allStations
              ? study.stopPoints().stream()
                  .filter(
                      s ->
                          !s.id().equals(NycStudy.PENN.id())
                              && !s.id().equals(NycStudy.GRAND.id())
                              && !s.id().equals(NycStudy.TIMES.id()))
                  .map(s -> new Stop(s.id()))
                  .toList()
              : List.of(NycStudy.PORT, NycStudy.JAMAICA);
      for (var origin : origins) {
        plan.put(date + ":" + origin.id(), new Chunk(study, origin));
      }
    }
    chunks = Map.copyOf(plan);
    keys = List.copyOf(plan.keySet());
    // Bump the version on any change to routing, extraction, policy or output semantics.
    digest =
        sha256(
            "nyc-csa-fixed-v1|America/New_York|07:00/120x60s/13:00|walk=600/180/300/600/300|+5\n"
                + sources.stream().map(s -> s.name() + ":" + s.digest()).toList()
                + "\n"
                + DESTINATIONS.stream().map(Stop::id).toList()
                + "\n"
                + keys);
  }

  private static String sha256(String data) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  String digest() {
    return digest;
  }

  List<String> keys() {
    return keys;
  }

  Chunk chunk(String key) {
    var chunk = chunks.get(key);
    if (chunk == null) throw new IllegalArgumentException("Unknown NYC chunk: " + key);
    return chunk;
  }

  Result compute(String key) {
    var chunk = chunk(key);
    int solved = 0, unresolved = 0, free = 0, comparable = 0;
    var rows = new StringBuilder();
    for (var destination : DESTINATIONS) {
      var profile = chunk.study.profile(chunk.origin, destination, 0, 120, 600, 300);
      var counts = profile.counts(5);
      free += counts.free();
      comparable += counts.comparable();
      for (var sample : profile.samples()) {
        rows.append(chunk.origin.id())
            .append(',')
            .append(destination.id())
            .append(',')
            .append(CLOCK.format(sample.departure()))
            .append(',');
        if (sample.result() instanceof Journey j) {
          solved++;
          rows.append(CLOCK.format(j.arrival()));
        } else {
          unresolved++;
          rows.append(sample.result());
        }
        rows.append('\n');
      }
    }
    return new Result(sha256(key + "\n" + rows), solved, unresolved, free, comparable);
  }

  private void verifyCsv(Path csv, List<Result> results) throws IOException {
    if (Files.notExists(csv)) {
      System.out.println("Jan 6 CSV comparison skipped: arrivals.csv absent");
      return;
    }
    var lines = Files.readAllLines(csv);
    if (lines.size() != 481 || !lines.getFirst().equals("origin,destination,departure,arrival"))
      throw new IOException("Expected 480 NYC samples plus header");
    for (int i = 0; i < keys.size(); i++) {
      String key = keys.get(i);
      if (!key.startsWith("2027-01-06:")) continue;
      String prefix = chunks.get(key).origin.id() + ",";
      var rows = lines.stream().filter(line -> line.startsWith(prefix)).toList();
      if (!sha256(key + "\n" + String.join("\n", rows) + "\n").equals(results.get(i).digest()))
        throw new IOException("CSV mismatch: " + key);
    }
    System.out.println("Jan 6 CSV agreement: 480/480");
  }

  static void benchmark(Path directory) throws Exception {
    var peak = new LongAccumulator(Long::max, 0);
    var memory = ManagementFactory.getMemoryMXBean();
    try (var sampler = Executors.newSingleThreadScheduledExecutor()) {
      sampler.scheduleAtFixedRate(
          () -> peak.accumulate(memory.getHeapMemoryUsage().getUsed()),
          0,
          10,
          TimeUnit.MILLISECONDS);
      long start = System.nanoTime();
      var work = new BatchWork(directory);
      System.out.printf(
          Locale.ROOT,
          "input=%s importMs=%.2f processors=%d maxHeapMiB=%d%n",
          work.digest,
          (System.nanoTime() - start) / 1e6,
          Runtime.getRuntime().availableProcessors(),
          Runtime.getRuntime().maxMemory() >> 20);
      var reference = new ArrayList<Result>();
      for (var key : work.keys) {
        var result = work.compute(key);
        reference.add(result);
        System.out.println(key + " " + result);
      }
      work.verifyCsv(directory.resolve("arrivals.csv"), reference);
      System.out.printf(
          "solved=%d unresolved=%d free=%d comparable=%d%n",
          reference.stream().mapToInt(Result::solved).sum(),
          reference.stream().mapToInt(Result::unresolved).sum(),
          reference.stream().mapToInt(Result::free).sum(),
          reference.stream().mapToInt(Result::comparable).sum());
      for (int workers : List.of(1, 2)) work.measure(workers, reference);
      System.out.println("sampledPeakHeapMiB=" + (peak.get() >> 20));
    }
  }

  private void measure(int workers, List<Result> reference) throws Exception {
    var costs = new TreeMap<String, List<Long>>();
    keys.forEach(key -> costs.put(key, new ArrayList<>()));
    var tasks = new ArrayList<Callable<Result>>();
    for (var key : keys)
      tasks.add(() -> {
        long start = System.nanoTime();
        var result = compute(key);
        costs.get(key).add(System.nanoTime() - start);
        return result;
      });
    var times = new ArrayList<Long>();
    try (var pool = Executors.newFixedThreadPool(workers)) {
      for (int round = 0; round <= 5; round++) {
        long start = System.nanoTime();
        var results = pool.invokeAll(tasks);
        long elapsed = System.nanoTime() - start;
        for (int i = 0; i < results.size(); i++) {
          if (!results.get(i).get().equals(reference.get(i)))
            throw new IllegalStateException("Mismatch: " + keys.get(i));
        }
        if (round == 0) costs.values().forEach(List::clear);
        else times.add(elapsed);
      }
    }
    System.out.printf(
        Locale.ROOT,
        "workers=%d elapsedNs=%s medianMs=%.2f chunksPerSecond=%.2f mismatches=0%n",
        workers,
        times,
        median(times) / 1e6,
        keys.size() * 1e9 / median(times));
    costs.forEach((key, samples) ->
        System.out.printf(Locale.ROOT, "%s medianMs=%.2f%n", key, median(samples) / 1e6));
  }

  /** Reproducible JSON for Wrapped. This sweep targets Times Square only, not the broker's pair. */
  static void longIslandDiscovery(Path directory) throws IOException {
    System.out.print(LongIslandStudy.measure(directory).json());
  }

  private static long median(List<Long> values) {
    return values.stream().sorted().toList().get(values.size() / 2);
  }
}
