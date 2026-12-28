package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.AskApi.Route;
import app.fivemore.service.DailyApi.Input;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

class DailyApiTest {
  private static final Route ROUTE = new Route("nyc", "LI:171", "NYC:TimesSquare", 600, 300, 180);
  // UTC has rolled to the next date; the NYC planner must still use Tuesday night.
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2027-01-06T01:00:20Z"), ZoneOffset.UTC);

  @Test
  void rejectsUnsupportedServiceDaysAndDoesNotReuseTheStudy(@TempDir Path dir) {
    var api = new DailyApi(CLOCK, new DailyFeeds(dir, CLOCK, null), null, null);
    assertEquals(422, assertThrows(Failure.class, () -> api.run(new Input("later", ROUTE))).status);
    assertEquals(
        503, assertThrows(Failure.class, () -> api.run(new Input("tomorrow", ROUTE))).status);
    assertThrows(
        Failure.class,
        () -> api.run(new Input("now", new Route("demo", "A", "D", null, null, null))));
  }

  @Test
  @EnabledIfSystemProperty(named = "ato5.frozenNyc", matches = ".+")
  void tomorrowIsScheduledAndTodaysOverlayCannotChangeIt() throws Exception {
    Path dir = Path.of(System.getProperty("ato5.frozenNyc"));
    var catalog = new CityCatalog(dir.toString());
    var ask =
        new AskApi(
            catalog,
            new AskTools(new SimulationApi(catalog), new ButterflyApi(catalog)),
            "local",
            null);
    var fetches = new AtomicInteger();
    var feeds =
        new DailyFeeds(
            dir,
            CLOCK,
            () -> {
              fetches.incrementAndGet();
              return new DailyFeeds.Pair(
                  Files.readAllBytes(dir.resolve("lirr.zip")),
                  Files.readAllBytes(dir.resolve("subway.zip")));
            });
    var checks = new AtomicInteger();
    var realtime =
        new LirrRealtime(
            CLOCK,
            () -> {
              checks.incrementAndGet();
              throw new java.io.IOException();
            });
    var api = new DailyApi(CLOCK, feeds, realtime, ask);
    var tomorrow = api.run(new Input("tomorrow", ROUTE));
    assertEquals("NOT_TODAY", tomorrow.status());
    assertEquals("2027-01-06", tomorrow.city().date());
    assertEquals(2160, tomorrow.receipt().cliff().penaltySeconds());
    assertEquals(118, tomorrow.receipt().cliff().index());
    assertEquals(0, checks.get());
    var answer =
        api.answer(new DailyApi.Question("tomorrow", ROUTE, "Can I arrive by 9:30 tomorrow?"));
    assertEquals(77, answer.index());
    assertTrue(answer.answer().contains("8:17 AM"));
    assertThrows(
        Failure.class,
        () ->
            api.answer(
                new DailyApi.Question("tomorrow", ROUTE, "What if the 8:32 is 7 minutes late?")));
    var now = api.run(new Input("now", ROUTE));
    assertEquals("2027-01-05T20:01:00-05:00", now.city().start());
    assertEquals("UNAVAILABLE", now.status());
    assertTrue(now.matchedStarts().isEmpty());
    assertEquals(1, checks.get());
    assertEquals(1, fetches.get());
    assertEquals(tomorrow, api.run(new Input("tomorrow", ROUTE)));
  }
}
