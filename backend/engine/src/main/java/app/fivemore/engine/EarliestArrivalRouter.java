package app.fivemore.engine;

import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Earliest feasible arrival for a fixed timetable and travel policy. */
@FunctionalInterface
public interface EarliestArrivalRouter {
  Result route(Timetable timetable, Request request);

  /** Departure is from the starting point. Cutoff is inclusive at the final destination. */
  record Request(Stop origin, Stop destination, Instant departure, Instant cutoff,
                 Duration access, Duration egress) {
    public Request {
      Objects.requireNonNull(origin);
      Objects.requireNonNull(destination);
      if (cutoff.isBefore(departure) || access.isNegative() || egress.isNegative()) {
        throw new IllegalArgumentException("Invalid search window or walk duration");
      }
    }
  }

  sealed interface Result permits Journey, Unavailable {}

  /** Arrival includes egress. The ordered ride segments are the itinerary witness. */
  record Journey(Instant arrival, List<Connection> rides) implements Result {
    public Journey {
      Objects.requireNonNull(arrival);
      rides = List.copyOf(rides);
      if (!rides.isEmpty() && arrival.isBefore(rides.getLast().arrival())) {
        throw new IllegalArgumentException("Journey ends before the last ride");
      }
    }
  }

  enum Unavailable implements Result {
    NO_JOURNEY_BY_CUTOFF, UNKNOWN, UNSUPPORTED
  }
}
