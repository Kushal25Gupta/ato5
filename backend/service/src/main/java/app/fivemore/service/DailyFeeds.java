package app.fivemore.service;

import app.fivemore.timetable.NycStudy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/** A separate cache for the daily planner. Never replace the reproducible study ZIPs. */
final class DailyFeeds {
  record Day(NycStudy study, Instant downloadedAt) {}

  record Pair(byte[] rail, byte[] subway) {}

  interface Source {
    Pair get() throws IOException, InterruptedException;
  }

  static final class Mta implements Source {
    private final HttpClient client =
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private byte[] read(String file) throws IOException, InterruptedException {
      var request =
          HttpRequest.newBuilder(URI.create("https://rrgtfsfeeds.s3.amazonaws.com/" + file))
              .timeout(Duration.ofSeconds(25))
              .GET()
              .build();
      var data =
          client.send(request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), 45_000_000));
      if (data.statusCode() != 200) throw new IOException("MTA timetable unavailable");
      return data.body();
    }

    public Pair get() throws IOException, InterruptedException {
      return new Pair(read("gtfslirr.zip"), read("gtfs_supplemented.zip"));
    }
  }

  private final Source source;
  private final Clock clock;
  private final Path local;
  private final Map<LocalDate, Day> days = new HashMap<>();
  private Instant nextCheck = Instant.MIN;
  private Instant downloadedAt;
  private Pair downloaded;

  DailyFeeds(Path local, Clock clock, Source source) {
    this.local = local;
    this.clock = clock;
    this.source = source;
  }

  private static NycStudy decode(Pair pair, LocalDate date) throws IOException {
    Path tmp = Files.createTempDirectory("ato5-mta-");
    var rail = tmp.resolve("rail.zip");
    var subway = tmp.resolve("subway.zip");
    try {
      Files.write(rail, pair.rail());
      Files.write(subway, pair.subway());
      return NycStudy.loadDay(date, rail, subway);
    } finally {
      Files.deleteIfExists(rail);
      Files.deleteIfExists(subway);
      Files.deleteIfExists(tmp);
    }
  }

  // A single download serves all routes. Recheck after six hours and back off failed refreshes.
  synchronized Day day(LocalDate date) throws IOException, InterruptedException {
    Instant now = clock.instant();
    if (source != null && !now.isBefore(nextCheck)) {
      nextCheck = now.plusSeconds(300);
      downloaded = null;
      days.clear();
      try {
        var candidate = source.get();
        var study = decode(candidate, date);
        downloadedAt = clock.instant();
        downloaded = candidate;
        days.put(date, new Day(study, downloadedAt));
        nextCheck = downloadedAt.plus(Duration.ofHours(6));
      } catch (IOException | IllegalArgumentException unavailable) {
        // Use only a validated date-specific local timetable, and do not overlay live updates on
        // it.
      }
    }
    if (days.containsKey(date)) return days.get(date);
    if (days.size() >= 2) days.clear();
    Day day;
    if (downloaded == null) {
      day =
          new Day(
              NycStudy.loadDay(date, local.resolve("lirr.zip"), local.resolve("subway.zip")), null);
    } else {
      day = new Day(decode(downloaded, date), downloadedAt);
    }
    days.put(date, day);
    return day;
  }
}
