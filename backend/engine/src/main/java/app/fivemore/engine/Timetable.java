package app.fivemore.engine;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** One fixed, fully timed network. Stops and trips are identified within this snapshot. */
public record Timetable(List<Connection> connections, List<Transfer> transfers) {
  public Timetable {
    connections = List.copyOf(connections);
    transfers = List.copyOf(transfers);
  }

  public record Stop(String id) {
    public Stop {
      if (id.isBlank()) {
        throw new IllegalArgumentException("Stop ID is blank");
      }
    }
  }

  /** One scheduled ride segment. A trip ID identifies a dated vehicle run, not a line. */
  public record Connection(
      String tripId, Stop from, Stop to, Instant departure, Instant arrival,
      boolean pickupAllowed, boolean dropOffAllowed) {
    public Connection {
      Objects.requireNonNull(from);
      Objects.requireNonNull(to);
      if (tripId.isBlank() || arrival.isBefore(departure)) {
        throw new IllegalArgumentException("Invalid trip ID or reversed segment times");
      }
    }
  }

  /** A directed interchange, including all required walking time. */
  public record Transfer(Stop from, Stop to, Duration duration) {
    public Transfer {
      Objects.requireNonNull(from);
      Objects.requireNonNull(to);
      if (duration.isNegative()) {
        throw new IllegalArgumentException("Negative transfer time");
      }
    }
  }
}
