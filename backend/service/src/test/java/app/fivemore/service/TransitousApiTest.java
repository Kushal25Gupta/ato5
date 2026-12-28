package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.TransitousApi.SimulateInput;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TransitousApiTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2027-01-05T12:00:00Z"), ZoneOffset.UTC);

  // Modeled on live Transitous /api/v5/plan output for Potsdam Hbf -> Berlin Alexanderplatz
  // (2027-01-06).
  private static final String BERLIN_PLAN_JSON =
      """
      {
        "direct": [
          {
            "duration": 1840,
            "legs": [{"mode": "CAR", "duration": 1840, "distance": 35864.0}]
          }
        ],
        "itineraries": [
          {
            "startTime": "2027-01-06T06:06:00Z",
            "endTime": "2027-01-06T06:43:00Z",
            "duration": 2220,
            "transfers": 0,
            "legs": [
              {"mode": "WALK", "startTime": "2027-01-06T06:06:00Z", "endTime": "2027-01-06T06:10:00Z", "duration": 240, "from": {"name": "START"}, "to": {"name": "S Potsdam Hauptbahnhof"}},
              {"mode": "REGIONAL_RAIL", "routeShortName": "RE1", "agencyName": "ODEG Ostdeutsche Eisenbahn GmbH", "tripId": "t1", "startTime": "2027-01-06T06:10:00Z", "endTime": "2027-01-06T06:42:00Z", "duration": 1920, "realTime": true, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}},
              {"mode": "WALK", "startTime": "2027-01-06T06:42:00Z", "endTime": "2027-01-06T06:43:00Z", "duration": 60, "from": {"name": "S+U Alexanderplatz Bhf (Berlin)"}, "to": {"name": "END"}}
            ]
          },
          {
            "startTime": "2027-01-06T06:20:00Z",
            "endTime": "2027-01-06T07:05:00Z",
            "duration": 2700,
            "transfers": 0,
            "legs": [
              {"mode": "WALK", "startTime": "2027-01-06T06:20:00Z", "endTime": "2027-01-06T06:21:00Z", "duration": 60, "from": {"name": "START"}, "to": {"name": "S Potsdam Hauptbahnhof"}},
              {"mode": "SUBURBAN", "routeShortName": "S7", "agencyName": "S-Bahn Berlin GmbH", "tripId": "t2", "startTime": "2027-01-06T06:21:00Z", "endTime": "2027-01-06T07:04:00Z", "duration": 2580, "realTime": false, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}},
              {"mode": "WALK", "startTime": "2027-01-06T07:04:00Z", "endTime": "2027-01-06T07:05:00Z", "duration": 60, "from": {"name": "S+U Alexanderplatz Bhf (Berlin)"}, "to": {"name": "END"}}
            ]
          },
          {
            "startTime": "2027-01-06T06:28:00Z",
            "endTime": "2027-01-06T07:06:00Z",
            "duration": 2280,
            "transfers": 0,
            "legs": [
              {"mode": "REGIONAL_RAIL", "routeShortName": "RE1", "agencyName": "ODEG Ostdeutsche Eisenbahn GmbH", "tripId": "t3", "startTime": "2027-01-06T06:32:00Z", "endTime": "2027-01-06T07:05:00Z", "duration": 1980, "realTime": false, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}}
            ]
          },
          {
            "startTime": "2027-01-06T06:46:00Z",
            "endTime": "2027-01-06T07:22:00Z",
            "duration": 2160,
            "transfers": 0,
            "legs": [
              {"mode": "REGIONAL_RAIL", "routeShortName": "RE1", "agencyName": "ODEG Ostdeutsche Eisenbahn GmbH", "tripId": "t4", "startTime": "2027-01-06T06:50:00Z", "endTime": "2027-01-06T07:21:00Z", "duration": 1860, "realTime": false, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}}
            ]
          },
          {
            "startTime": "2027-01-06T07:06:00Z",
            "endTime": "2027-01-06T07:43:00Z",
            "duration": 2220,
            "transfers": 0,
            "legs": [
              {"mode": "REGIONAL_RAIL", "routeShortName": "RE1", "agencyName": "ODEG Ostdeutsche Eisenbahn GmbH", "tripId": "t5", "startTime": "2027-01-06T07:10:00Z", "endTime": "2027-01-06T07:42:00Z", "duration": 1920, "realTime": false, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}}
            ]
          },
          {
            "startTime": "2027-01-06T07:46:00Z",
            "endTime": "2027-01-06T08:22:00Z",
            "duration": 2160,
            "transfers": 0,
            "legs": [
              {"mode": "REGIONAL_RAIL", "routeShortName": "RE1", "agencyName": "ODEG Ostdeutsche Eisenbahn GmbH", "tripId": "t6", "startTime": "2027-01-06T07:50:00Z", "endTime": "2027-01-06T08:21:00Z", "duration": 1860, "realTime": false, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}}
            ]
          },
          {
            "startTime": "2027-01-06T08:06:00Z",
            "endTime": "2027-01-06T08:43:00Z",
            "duration": 2220,
            "transfers": 0,
            "legs": [
              {"mode": "REGIONAL_RAIL", "routeShortName": "RE1", "agencyName": "ODEG Ostdeutsche Eisenbahn GmbH", "tripId": "t7", "startTime": "2027-01-06T08:10:00Z", "endTime": "2027-01-06T08:42:00Z", "duration": 1920, "realTime": false, "from": {"name": "S Potsdam Hauptbahnhof"}, "to": {"name": "S+U Alexanderplatz Bhf (Berlin)"}}
            ]
          }
        ]
      }
      """;

  private static final String GEOCODE_JSON =
      """
      [
        {
          "type": "STOP",
          "name": "S Potsdam Hauptbahnhof",
          "id": "de-DELFI_123",
          "lat": 52.39151,
          "lon": 13.06670,
          "country": "DE",
          "tz": "Europe/Berlin",
          "modes": ["REGIONAL_RAIL", "SUBURBAN", "BUS"],
          "areas": [
            {"name": "Germany", "adminLevel": 2},
            {"name": "Brandenburg", "adminLevel": 4},
            {"name": "Potsdam", "adminLevel": 6}
          ]
        }
      ]
      """;

  private static final String DELHI_FLIXBUS_TRAP_JSON =
      """
      {
        "direct": [{"duration": 3300, "legs": [{"mode": "CAR", "duration": 3300, "distance": 38000.0}]}],
        "itineraries": [
          {
            "startTime": "2027-01-06T02:55:00Z",
            "endTime": "2027-01-06T13:33:00Z",
            "duration": 38280,
            "transfers": 2,
            "legs": [
              {"mode": "COACH", "routeShortName": "FlixBus IN0320D", "agencyName": "FlixBus-in", "tripId": "f1", "startTime": "2027-01-06T03:05:00Z", "endTime": "2027-01-06T13:20:00Z", "duration": 36900, "from": {"name": "Gurugram"}, "to": {"name": "Noida Sec 18"}}
            ]
          }
        ]
      }
      """;

  private static final String BENGALURU_LOOP_JSON =
      """
      {
        "direct": [{"duration": 2700, "legs": [{"mode": "CAR", "duration": 2700, "distance": 24000.0}]}],
        "itineraries": [
          {
            "startTime": "2027-01-06T02:06:00Z",
            "endTime": "2027-01-06T03:32:00Z",
            "duration": 5160,
            "transfers": 1,
            "legs": [
              {"mode": "BUS", "routeShortName": "333-E", "agencyName": "BMTC", "tripId": "loop", "startTime": "2027-01-06T02:09:00Z", "endTime": "2027-01-06T02:09:00Z", "duration": 0, "from": {"name": "Kadugodi Bus Stand"}, "to": {"name": "Kadugodi Bus Stand"}},
              {"mode": "BUS", "routeShortName": "V-335E", "agencyName": "BMTC", "tripId": "b1", "startTime": "2027-01-06T02:10:00Z", "endTime": "2027-01-06T03:20:00Z", "duration": 4200, "from": {"name": "Kadugodi Bus Stand"}, "to": {"name": "Kempegowda Bus Station"}}
            ]
          },
          {
            "startTime": "2027-01-06T02:21:00Z",
            "endTime": "2027-01-06T03:47:00Z",
            "duration": 5160,
            "transfers": 0,
            "legs": [
              {"mode": "BUS", "routeShortName": "V-335E", "agencyName": "BMTC", "tripId": "b2", "startTime": "2027-01-06T02:25:00Z", "endTime": "2027-01-06T03:35:00Z", "duration": 4200, "from": {"name": "Kadugodi Bus Stand"}, "to": {"name": "Kempegowda Bus Station"}}
            ]
          },
          {
            "startTime": "2027-01-06T02:36:00Z",
            "endTime": "2027-01-06T04:02:00Z",
            "duration": 5160,
            "transfers": 0,
            "legs": [
              {"mode": "BUS", "routeShortName": "KBS-1K", "agencyName": "BMTC", "tripId": "b3", "startTime": "2027-01-06T02:40:00Z", "endTime": "2027-01-06T03:50:00Z", "duration": 4200, "from": {"name": "Kadugodi Bus Stand"}, "to": {"name": "Kempegowda Bus Station"}}
            ]
          }
        ]
      }
      """;

  @Test
  void disabledServerRejectsWithoutNetworkCalls() {
    var calls = new AtomicInteger();
    var client =
        new TransitousClient(
            false,
            "https://api.transitous.org",
            "ato5-test/1",
            "",
            10,
            CLOCK,
            (u, ua) -> {
              calls.incrementAndGet();
              return "{}";
            });
    var api = new TransitousApi(client, CLOCK);
    assertFalse(api.status().enabled());
    assertEquals(503, assertThrows(Failure.class, () -> api.places("Berlin", "en")).status);
    assertEquals(
        503,
        assertThrows(
                Failure.class,
                () ->
                    api.simulate(
                        new SimulateInput(
                            52.3917,
                            13.0668,
                            "Potsdam",
                            52.5215,
                            13.4112,
                            "Berlin",
                            "Europe/Berlin",
                            "tomorrow",
                            null,
                            "07:00",
                            120,
                            "08:30",
                            20,
                            5,
                            null)))
            .status);
    assertEquals(0, calls.get());
  }

  @Test
  void berlinCliffRescueWakeAndCachingWorkEndToEnd() {
    var calls = new AtomicInteger();
    var client =
        new TransitousClient(
            true,
            "https://api.transitous.org",
            "ato5-test/1 (contact@example.org)",
            "",
            10,
            CLOCK,
            (uri, ua) -> {
              assertTrue(ua.contains("ato5-test/1"));
              calls.incrementAndGet();
              if (uri.getPath().endsWith("/geocode")) return GEOCODE_JSON;
              return BERLIN_PLAN_JSON;
            });
    var api = new TransitousApi(client, CLOCK);

    var places = api.places("Potsdam Hbf", "en");
    assertEquals(1, places.size());
    assertEquals("S Potsdam Hauptbahnhof", places.getFirst().name());
    assertEquals("Europe/Berlin", places.getFirst().zone());
    assertEquals("Potsdam, Brandenburg, Germany", places.getFirst().subtitle());
    // Cached second geocode call makes zero new upstream hits.
    assertEquals(1, api.places("potsdam hbf", "en").size());
    assertEquals(1, calls.get());

    var input =
        new SimulateInput(
            52.3917,
            13.0668,
            "Potsdam Hbf",
            52.5215,
            13.4112,
            "Berlin Alexanderplatz",
            "Europe/Berlin",
            "tomorrow",
            null,
            "07:00",
            120,
            "08:15",
            20,
            5,
            null);
    var plan = api.simulate(input);
    assertEquals(2, calls.get());
    assertFalse(plan.cached());
    assertEquals("TIMETABLE", plan.quality().verdict());
    assertEquals(1, plan.quality().liveTripsCount());
    assertEquals("TRANSITOUS_CAR", plan.road().source());
    assertEquals(1840, plan.road().fastSeconds());
    var legs = plan.receipt().samples().getFirst().legs();
    assertEquals(3, legs.size());
    assertEquals("Walk", legs.getFirst().trip());
    assertEquals("Potsdam Hbf", legs.getFirst().from());
    assertTrue(legs.get(1).trip().contains("RE1"));
    assertEquals("Walk", legs.getLast().trip());
    assertEquals("Berlin Alexanderplatz", legs.getLast().to());
    assertEquals(plan.receipt().samples().getFirst().arrival(), legs.getLast().arrival());
    assertTrue(plan.rescue().missedService().contains("RE1"));

    // The synthetic timetable intentionally omits two later options. Its largest jump is
    // 08:06 → 08:07 at home, moving the arrival from 08:43 to 09:22.
    assertEquals(67, plan.receipt().cliff().index());
    assertEquals(39 * 60, plan.receipt().cliff().penaltySeconds());
    assertNotNull(plan.rescue().headline());
    assertTrue(plan.rescue().savesMinSeconds() > 0);
    assertTrue(plan.rescue().cabBeatsTransitBusyCount() > 0);

    // Deadline 08:15: latest start arriving <= 08:15 is 07:28 (RE1 arriving 08:06); wake = 07:28 -
    // 25m = 07:03.
    assertTrue(plan.wake().meetsDeadline());
    assertEquals("2027-01-06T07:28:00+01:00", plan.wake().leaveHome());
    assertEquals("2027-01-06T07:03:00+01:00", plan.wake().wakeUp());

    // Second identical request hits plan cache.
    var cached = api.simulate(input);
    assertTrue(cached.cached());
    assertEquals(2, calls.get());
  }

  @Test
  void flagsCoachOnlyIntercityDetourAsPoor() {
    var client =
        new TransitousClient(
            true,
            "https://api.transitous.org",
            "ato5-test/1",
            "",
            10,
            CLOCK,
            (u, ua) -> DELHI_FLIXBUS_TRAP_JSON);
    var api = new TransitousApi(client, CLOCK);
    var plan =
        api.simulate(
            new SimulateInput(
                28.4593,
                77.0725,
                "Millennium City Centre Gurugram",
                28.5708,
                77.3261,
                "Noida Sector 18",
                "Asia/Kolkata",
                "tomorrow",
                null,
                "07:30",
                120,
                "09:30",
                20,
                5,
                null));
    assertEquals("POOR", plan.quality().verdict());
    assertNull(plan.wake().wakeUp());
    assertNull(plan.rescue());
    assertTrue(plan.receipt().samples().stream().allMatch(p -> p.arrival() == null));
    assertTrue(
        plan.quality().warnings().stream()
            .anyMatch(w -> w.toLowerCase().contains("intercity coach")));
  }

  @Test
  void dropsWholeJourneyForInvalidBusLoopAndWithholdsWake() {
    var client =
        new TransitousClient(
            true,
            "https://api.transitous.org",
            "ato5-test/1",
            "",
            10,
            CLOCK,
            (u, ua) -> BENGALURU_LOOP_JSON);
    var api = new TransitousApi(client, CLOCK);
    var plan =
        api.simulate(
            new SimulateInput(
                12.9955,
                77.7577,
                "Whitefield (Kadugodi)",
                12.9767,
                77.5713,
                "Majestic",
                "Asia/Kolkata",
                "tomorrow",
                null,
                "07:30",
                90,
                "09:30",
                20,
                5,
                null));
    assertEquals("LIMITED", plan.quality().verdict());
    assertEquals(1, plan.quality().strippedLoops());
    assertNull(plan.wake().wakeUp());
    assertNull(plan.receipt().cliff());
    assertEquals("2027-01-06T09:17:00+05:30", plan.receipt().samples().getFirst().arrival());
    assertEquals(1, plan.receipt().samples().getFirst().legs().size());
    assertEquals("Bus V-335E · BMTC", plan.receipt().samples().getFirst().legs().getFirst().trip());
  }

  @Test
  void enforcesDailyBudgetAndSupportsSelfHostedOsrmOverride() {
    var client =
        new TransitousClient(
            true,
            "https://api.transitous.org",
            "ato5-test/1",
            "http://127.0.0.1:5000",
            1,
            CLOCK,
            (uri, ua) -> {
              if (uri.getHost().equals("127.0.0.1")) {
                return "{\"routes\":[{\"duration\":1500.0,\"distance\":34100.0}]}";
              }
              return BERLIN_PLAN_JSON;
            });
    var api = new TransitousApi(client, CLOCK);
    var p1 =
        api.simulate(
            new SimulateInput(
                52.3917,
                13.0668,
                "Potsdam",
                52.5215,
                13.4112,
                "Berlin",
                "Europe/Berlin",
                "tomorrow",
                null,
                "07:00",
                60,
                "08:30",
                20,
                5,
                null));
    assertEquals("OSRM", p1.road().source());
    assertEquals(1500, p1.road().fastSeconds());
    assertEquals(0, api.status().dailyRemainingBudget());

    // Distinct route hits the 1/day budget limit cleanly with HTTP 429.
    assertEquals(
        429,
        assertThrows(
                Failure.class,
                () ->
                    api.simulate(
                        new SimulateInput(
                            47.5003,
                            8.7239,
                            "Winterthur",
                            47.3698,
                            8.5389,
                            "Zurich",
                            "Europe/Zurich",
                            "tomorrow",
                            null,
                            "07:00",
                            60,
                            "08:30",
                            20,
                            5,
                            null)))
            .status);
  }

  @Test
  void validatesDistanceBounds() {
    var client =
        new TransitousClient(
            true, "https://api.transitous.org", "ato5-test/1", "", 10, CLOCK, (u, ua) -> "{}");
    var api = new TransitousApi(client, CLOCK);
    assertEquals(
        422,
        assertThrows(
                Failure.class,
                () ->
                    api.simulate(
                        new SimulateInput(
                            52.3917,
                            13.0668,
                            "Same",
                            52.3917,
                            13.0668,
                            "Same",
                            "Europe/Berlin",
                            "tomorrow",
                            null,
                            "07:00",
                            60,
                            null,
                            20,
                            5,
                            null)))
            .status);
    assertEquals(
        422,
        assertThrows(
                Failure.class,
                () ->
                    api.simulate(
                        new SimulateInput(
                            28.6139,
                            77.2090,
                            "Delhi",
                            19.0760,
                            72.8777,
                            "Mumbai",
                            "Asia/Kolkata",
                            "tomorrow",
                            null,
                            "07:00",
                            60,
                            null,
                            20,
                            5,
                            null)))
            .status);
  }

  private static SimulateInput trip(
      String zone, String date, String start, String deadline, Integer cab) {
    return new SimulateInput(
        52.3917, 13.0668, "Potsdam", 52.5215, 13.4112, "Berlin", zone, "date", date, start, 120,
        deadline, 20, 5, cab);
  }

  private static TransitousApi testApi(String response) {
    return new TransitousApi(
        new TransitousClient(
            true, "https://example.org", "test", "", 10, CLOCK, (uri, ua) -> response),
        CLOCK);
  }

  @Test
  void missingZoneInvalidDatesAndAmbiguousClocksFailBeforeLookup() {
    var api = testApi("{}");
    for (var input :
        java.util.List.of(
            trip(null, "2027-01-06", "07:00", "08:15", null),
            trip("+05:00", "2027-01-06", "07:00", "08:15", null),
            trip("Europe/Berlin", null, "07:00", "08:15", null),
            trip("Europe/Berlin", "2027-01-05", "07:00", "08:15", null),
            trip("Europe/Berlin", "2027-01-06", "07:00", "06:15", null),
            trip("Europe/Berlin", "2027-03-28", "02:30", "08:15", null),
            trip("Europe/Berlin", "2027-10-31", "02:30", "08:15", null),
            trip("Europe/Berlin", "2027-10-31", "01:00", "02:30", null))) {
      assertEquals(422, assertThrows(Failure.class, () -> api.simulate(input)).status);
    }
    assertEquals(10, api.status().dailyRemainingBudget());
  }

  @Test
  void nearbyEntrancesDifferentMinutesAndDatedPlansDoNotShareResults() throws Exception {
    var calls = new AtomicInteger();
    var client =
        new TransitousClient(
            true,
            "https://example.org",
            "test",
            "",
            10,
            CLOCK,
            (uri, ua) -> {
              calls.incrementAndGet();
              return BERLIN_PLAN_JSON;
            });
    var start = Instant.parse("2027-01-06T06:00:00Z");
    assertFalse(client.plan(52.3917, 13.0668, 52.5215, 13.4112, start, 9000, false).cached());
    assertTrue(client.plan(52.3917, 13.0668, 52.5215, 13.4112, start, 9000, false).cached());
    assertFalse(client.plan(52.3918, 13.0668, 52.5215, 13.4112, start, 9000, false).cached());
    assertFalse(
        client
            .plan(52.3917, 13.0668, 52.5215, 13.4112, start.plusSeconds(60), 9000, false)
            .cached());
    assertFalse(client.plan(52.3917, 13.0668, 52.5215, 13.4112, start, 9000, true).cached());
    assertEquals(4, calls.get());
  }

  @Test
  void operatorZoneMismatchRejectsTheWrongLocalMorning() {
    var api =
        testApi(
            BERLIN_PLAN_JSON.replace(
                "\"name\": \"START\"", "\"name\": \"START\", \"tz\": \"Europe/Berlin\""));
    assertEquals(
        422,
        assertThrows(
                Failure.class,
                () -> api.simulate(trip("Asia/Kolkata", "2027-01-06", "07:00", "08:15", null)))
            .status);
  }

  @Test
  void cancelledOrMalformedLegCannotDisappearFromAnOtherwiseValidJourney() {
    var input = trip("Europe/Berlin", "2027-01-06", "07:00", "08:15", null);
    for (var data :
        java.util.List.of(
            BERLIN_PLAN_JSON.replace("\"tripId\": \"t1\"", "\"cancelled\": true"),
            BERLIN_PLAN_JSON.replace("06:10:00Z", "invalid"),
            BERLIN_PLAN_JSON.replace("06:42:00Z", "06:09:00Z"))) {
      var plan = testApi(data).simulate(input);
      assertEquals("2027-01-06T08:05:00+01:00", plan.receipt().samples().getFirst().arrival());
    }
  }

  @Test
  void outsideWindowResultsCannotProduceCliffsOrWakeTimes() {
    var plan =
        testApi(BERLIN_PLAN_JSON)
            .simulate(trip("Europe/Berlin", "2027-01-07", "07:00", "09:30", null));
    assertEquals("NO_SERVICE", plan.quality().verdict());
    assertNull(plan.receipt().cliff());
    assertNull(plan.wake().wakeUp());
    assertNull(plan.rescue());
  }

  @Test
  void manualCabCannotDisqualifyATrainAndMissingRoadIsNotInvented() {
    var api = testApi(BERLIN_PLAN_JSON.replace("\"CAR\"", "\"BIKE\""));
    var base = api.simulate(trip("Europe/Berlin", "2027-01-06", "07:00", "08:15", null));
    assertEquals("UNAVAILABLE", base.road().source());
    var manual = api.simulate(trip("Europe/Berlin", "2027-01-06", "07:00", "08:15", 1));
    assertEquals("TIMETABLE", manual.quality().verdict());
    assertEquals(base.wake().wakeUp(), manual.wake().wakeUp());
    assertNull(manual.road().distanceMeters());
  }
}
