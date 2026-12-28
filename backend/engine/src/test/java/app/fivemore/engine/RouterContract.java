package app.fivemore.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Shared F01 contract for the reference and future optimized routers. */
abstract class RouterContract {
  abstract EarliestArrivalRouter router();

  @Test
  void matchesAllTwelveF01Itineraries() {
    var subject = router();
    SixthMinute.EXPECTED.forEach((start, expected) -> assertEquals(
        expected, subject.route(SixthMinute.TIMETABLE, SixthMinute.request(start)), start));
  }
}
