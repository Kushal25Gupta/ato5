package app.fivemore.engine;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.EarliestArrivalRouter.Result;
import app.fivemore.engine.EarliestArrivalRouter.Unavailable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** One immutable departure grid. Offsets are zero-based minutes from the first start. */
public final class DepartureProfile {
  public record Sample(Instant departure, Result result) {
    /** Negative means late. A missing journey has no deadline margin. */
    public Optional<Duration> margin(Instant deadline) {
      return result instanceof Journey j
          ? Optional.of(Duration.between(j.arrival(), deadline))
          : Optional.empty();
    }
  }

  public record Window(int freeMinutes, boolean lowerBound) {}

  public record Counts(int possible, int comparable, int free, int lostService) {}

  public record Cliff(Sample before, Sample after, Duration penalty, int ties) {
    public String explain() {
      return "Leaving at "
          + before.departure()
          + " uses "
          + itinerary(before)
          + "; leaving at "
          + after.departure()
          + " uses "
          + itinerary(after)
          + ". Arrival is "
          + penalty.toSeconds()
          + " seconds later.";
    }

    private static String itinerary(Sample sample) {
      Journey journey = (Journey) sample.result();
      var legs = journey.rides().stream().map(c -> c.tripId() + " at " + c.departure()).toList();
      return (legs.isEmpty() ? "walking" : String.join(" → ", legs))
          + ", arriving "
          + journey.arrival();
    }
  }

  private final List<Sample> samples;

  private DepartureProfile(List<Sample> samples) {
    this.samples = List.copyOf(samples);
  }

  /** Compile a single transfer-aware index for every departure in this profile. */
  public static DepartureProfile simulate(Timetable timetable, Request first, int minutes) {
    return simulate(new ConnectionScanRouter(timetable), first, minutes);
  }

  /** Use a precompiled, transfer-aware snapshot for repeated profiles. */
  public static DepartureProfile simulate(ConnectionScanRouter router, Request first, int minutes) {
    if (minutes < 1
        || minutes > 180
        || first.departure().plusSeconds(60L * (minutes - 1)).isAfter(first.cutoff())) {
      throw new IllegalArgumentException("Require 1–180 starts within the common cutoff");
    }
    var grid = new ArrayList<Sample>();
    for (int i = 0; i < minutes; i++) {
      Instant start = first.departure().plusSeconds(60L * i);
      Request request =
          new Request(
              first.origin(),
              first.destination(),
              start,
              first.cutoff(),
              first.access(),
              first.egress());
      grid.add(new Sample(start, router.route(request)));
    }
    return new DepartureProfile(grid);
  }

  public List<Sample> samples() {
    return samples;
  }

  /** Never treats an out-of-window or unreachable comparison as a zero-minute tax. */
  public Optional<Duration> tax(int index, int extraMinutes) {
    Sample before = samples.get(index);
    if (extraMinutes < 1) throw new IllegalArgumentException("Snooze must be positive");
    if (extraMinutes >= samples.size() - index) return Optional.empty();
    Sample after = samples.get(index + extraMinutes);
    if (before.result() instanceof Journey a && after.result() instanceof Journey b) {
      Duration delta = Duration.between(a.arrival(), b.arrival());
      if (delta.isNegative())
        throw new IllegalStateException("Earlier start could wait for later trip");
      return Optional.of(delta);
    }
    return Optional.empty();
  }

  public Optional<Window> freeWindow(int index) {
    if (!(samples.get(index).result() instanceof Journey)) return Optional.empty();
    int end = index;
    while (end + 1 < samples.size() && tax(end, 1).filter(Duration::isZero).isPresent()) end++;
    boolean truncated =
        end + 1 == samples.size() || !(samples.get(end + 1).result() instanceof Journey);
    return Optional.of(new Window(end - index, truncated));
  }

  public Counts counts(int extraMinutes) {
    if (extraMinutes < 1) throw new IllegalArgumentException("Snooze must be positive");
    int possible = Math.max(0, samples.size() - extraMinutes);
    int comparable = 0, free = 0, lost = 0;
    for (int i = 0; i < possible; i++) {
      var delta = tax(i, extraMinutes);
      if (delta.isPresent()) {
        comparable++;
        if (delta.get().isZero()) free++;
      } else if (samples.get(i).result() instanceof Journey
          && samples.get(i + extraMinutes).result() == Unavailable.NO_JOURNEY_BY_CUTOFF) lost++;
    }
    return new Counts(possible, comparable, free, lost);
  }

  /** The first of equally large jumps wins; ties includes that first occurrence. */
  public Optional<Cliff> worstCliff() {
    Cliff best = null;
    for (int i = 1; i < samples.size(); i++) {
      var delta = tax(i - 1, 1);
      if (delta.isEmpty() || delta.get().isZero()) continue;
      if (best == null || delta.get().compareTo(best.penalty()) > 0) {
        best = new Cliff(samples.get(i - 1), samples.get(i), delta.get(), 1);
      } else if (delta.get().equals(best.penalty())) {
        best = new Cliff(best.before(), best.after(), best.penalty(), best.ties() + 1);
      }
    }
    return Optional.ofNullable(best);
  }
}
