package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.engine.ConnectionScanRouter;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.EarliestArrivalRouter.Unavailable;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeEvent;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LirrRealtimeTest {
  private static final Instant NOW = Instant.parse("2027-01-07T01:00:00Z"); // Jan 6 in New York
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final LocalDate DAY = LocalDate.of(2027, 1, 6);
  private static final String ID = "LI:2027-01-06:train";
  private static final Stop A = new Stop("LI:10"), B = new Stop("LI:20"), C = new Stop("LI:30");
  private static final Connection AB =
      new Connection(ID, A, B, NOW.plusSeconds(60), NOW.plusSeconds(360), true, true);
  private static final Connection BC =
      new Connection(ID, B, C, NOW.plusSeconds(390), NOW.plusSeconds(600), true, true);
  private static final Connection OTHER =
      new Connection(
          "NY:2027-01-06:train",
          new Stop("NY:10"),
          new Stop("NY:20"),
          NOW,
          NOW.plusSeconds(180),
          true,
          true);
  private static final Timetable TABLE =
      new Timetable(List.of(AB, BC, OTHER), List.of(new Transfer(B, B, Duration.ofMinutes(3))));

  private static TripUpdate.Builder train() {
    return TripUpdate.newBuilder()
        .setTrip(TripDescriptor.newBuilder().setTripId("train").setStartDate("20270106"));
  }

  private static StopTimeUpdate.Builder stop(String id, int delay) {
    return StopTimeUpdate.newBuilder()
        .setStopId(id)
        .setDeparture(StopTimeEvent.newBuilder().setDelay(delay));
  }

  private static FeedMessage.Builder feed(long age, TripUpdate.Builder... updates) {
    var feed =
        FeedMessage.newBuilder()
            .setHeader(
                FeedHeader.newBuilder()
                    .setGtfsRealtimeVersion("2.0")
                    .setTimestamp(NOW.getEpochSecond() - age));
    for (var update : updates)
      feed.addEntity(
          FeedEntity.newBuilder().setId("row" + feed.getEntityCount()).setTripUpdate(update));
    return feed;
  }

  private static LirrRealtime.Snapshot apply(FeedMessage.Builder feed) {
    return new LirrRealtime(CLOCK, () -> feed.build().toByteArray()).apply(TABLE, DAY);
  }

  @Test
  void propagatesAbsoluteAndRelativeTimesWithoutMutatingScheduledData() {
    var middle =
        stop("20", 90)
            .setArrival(
                StopTimeEvent.newBuilder()
                    .setTime(AB.arrival().getEpochSecond() + 45)
                    .setDelay(120));
    var snapshot =
        apply(feed(5, train().addStopTimeUpdate(stop("10", 30)).addStopTimeUpdate(middle)));
    assertEquals("PARTIAL", snapshot.status());
    assertEquals(Set.of(ID), snapshot.updatedTrips());
    assertEquals(NOW.minusSeconds(5), snapshot.feedTimestamp());
    assertEquals(0, snapshot.ignoredUpdates());
    var revised = snapshot.timetable().connections();
    assertEquals(AB.departure().plusSeconds(30), revised.getFirst().departure());
    assertEquals(AB.arrival().plusSeconds(45), revised.getFirst().arrival());
    assertEquals(BC.departure().plusSeconds(90), revised.get(1).departure());
    assertEquals(BC.arrival().plusSeconds(90), revised.get(1).arrival());
    assertSame(OTHER, revised.getLast());
    assertEquals(TABLE.transfers(), snapshot.timetable().transfers());
    assertEquals(NOW.plusSeconds(60), TABLE.connections().getFirst().departure());
  }

  @Test
  void removesOnlyMatchingDatedCancellation() {
    var cancel = train();
    cancel.getTripBuilder().setScheduleRelationship(TripDescriptor.ScheduleRelationship.CANCELED);
    var snapshot = apply(feed(3, cancel));
    assertEquals("PARTIAL", snapshot.status());
    assertEquals(1, snapshot.cancelledTrips());
    assertTrue(snapshot.updatedTrips().isEmpty());
    assertEquals(List.of(OTHER), snapshot.timetable().connections());
    cancel.getTripBuilder().setStartDate("20270107");
    assertSame(TABLE, apply(feed(3, cancel)).timetable());
  }

  @Test
  void skippedStopCannotBeUsedForBoardingOrAlightingButAllowsThroughTravel() {
    var skip =
        StopTimeUpdate.newBuilder()
            .setStopId("20")
            .setScheduleRelationship(StopTimeUpdate.ScheduleRelationship.SKIPPED);
    var timetable = apply(feed(2, train().addStopTimeUpdate(skip))).timetable();
    var router = new ConnectionScanRouter(timetable);
    assertEquals(Unavailable.NO_JOURNEY_BY_CUTOFF, router.route(request(A, B)));
    assertEquals(Unavailable.NO_JOURNEY_BY_CUTOFF, router.route(request(B, C)));
    assertInstanceOf(Journey.class, router.route(request(A, C)));
  }

  private static Request request(Stop from, Stop to) {
    return new Request(from, to, NOW, NOW.plusSeconds(1000), Duration.ZERO, Duration.ZERO);
  }

  @Test
  void noDataResetsPropagationAndIsNotEvidenceOfPunctuality() {
    var gap =
        StopTimeUpdate.newBuilder()
            .setStopId("20")
            .setScheduleRelationship(StopTimeUpdate.ScheduleRelationship.NO_DATA);
    assertEquals("NO_MATCH", apply(feed(2, train().addStopTimeUpdate(gap))).status());
    var revised =
        apply(feed(2, train().addStopTimeUpdate(stop("10", 15)).addStopTimeUpdate(gap)))
            .timetable();
    assertEquals(AB.departure().plusSeconds(15), revised.connections().getFirst().departure());
    assertEquals(AB.arrival(), revised.connections().getFirst().arrival());
    assertEquals(BC, revised.connections().get(1));
  }

  @Test
  void rejectsStaleFutureAndMalformedFeedsWithoutCallingMissingDataOnTime() {
    var match = train().setDelay(60);
    assertEquals("PARTIAL", apply(feed(60, match)).status());
    assertEquals("STALE", apply(feed(61, match)).status());
    assertEquals("FUTURE", apply(feed(-1, match)).status());
    assertEquals("NO_MATCH", apply(feed(1)).status());
    var missing = feed(2, match);
    missing.getHeaderBuilder().clearTimestamp();
    assertEquals("UNAVAILABLE", apply(missing).status());
    var incremental = feed(2, match);
    incremental.getHeaderBuilder().setIncrementality(FeedHeader.Incrementality.DIFFERENTIAL);
    assertEquals("UNAVAILABLE", apply(incremental).status());
    assertEquals(
        "UNAVAILABLE", new LirrRealtime(CLOCK, () -> new byte[] {1, 2}).apply(TABLE, DAY).status());
    assertEquals(
        "UNAVAILABLE",
        new LirrRealtime(
                CLOCK,
                () -> {
                  throw new IOException();
                })
            .apply(TABLE, DAY)
            .status());
  }

  @Test
  void validatesTripTimestampsEvenInFreshFeed() {
    for (long age : List.of(61L, -1L, 1L, Long.MIN_VALUE)) {
      var stale = train().setDelay(30).setTimestamp(NOW.getEpochSecond() - age);
      var snapshot = apply(feed(2, stale));
      assertEquals("NO_MATCH", snapshot.status());
      assertSame(TABLE, snapshot.timetable());
      assertEquals(1, snapshot.ignoredUpdates());
    }
  }

  @Test
  void ignoresUnsupportedAmbiguousOrInconsistentUpdatesAtomically() {
    var unmatched = train().setDelay(60);
    unmatched.getTripBuilder().setTripId("not-train");
    var undated = train().setDelay(60);
    undated.getTripBuilder().clearStartDate();
    var extra = train().setDelay(60);
    extra.getTripBuilder().setScheduleRelationship(TripDescriptor.ScheduleRelationship.NEW);
    for (var update :
        List.of(
            unmatched,
            undated,
            extra,
            train().addStopTimeUpdate(stop("10", 30)).addStopTimeUpdate(stop("missing", 60)),
            train().addStopTimeUpdate(stop("10", 30)).addStopTimeUpdate(stop("10", 40)),
            train().addStopTimeUpdate(stop("20", 90)).addStopTimeUpdate(stop("10", 40)),
            train().addStopTimeUpdate(stop("10", 400)).addStopTimeUpdate(stop("20", 0)),
            train()
                .addStopTimeUpdate(
                    stop("20", -30).setArrival(StopTimeEvent.newBuilder().setDelay(90))),
            train().addStopTimeUpdate(stop("10", 86400)),
            train().addStopTimeUpdate(stop("10", 90).clearStopId().setStopSequence(1)))) {
      var snapshot = apply(feed(5, update));
      assertSame(TABLE, snapshot.timetable());
      assertEquals(1, snapshot.ignoredUpdates());
    }
    assertEquals(2, apply(feed(5, train().setDelay(25), train().setDelay(30))).ignoredUpdates());
  }

  @Test
  void neverFetchesOutsideTodayAndRechecksFreshnessOnCachedUpdates() {
    var requests = new AtomicInteger();
    class TestClock extends Clock {
      Instant now = NOW;

      @Override
      public ZoneId getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return Clock.fixed(now, zone);
      }

      @Override
      public Instant instant() {
        return now;
      }
    }
    var clock = new TestClock();
    var realtime =
        new LirrRealtime(
            clock,
            () -> {
              requests.incrementAndGet();
              return feed(55, train().setDelay(90)).build().toByteArray();
            });
    assertEquals("NOT_TODAY", realtime.apply(TABLE, DAY.plusDays(1)).status());
    assertEquals(0, requests.get());
    assertEquals("PARTIAL", realtime.apply(TABLE, DAY).status());
    clock.now = NOW.plusSeconds(6);
    assertEquals("STALE", realtime.apply(TABLE, DAY).status());
    assertEquals(1, requests.get());
    clock.now = NOW.plusSeconds(21);
    assertEquals("STALE", realtime.apply(TABLE, DAY).status());
    assertEquals(2, requests.get());
  }
}
