package app.fivemore.service;

import app.fivemore.engine.DelayScenario;
import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Journey;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.CityCatalog.ScenarioWindow;
import app.fivemore.service.SimulationApi.Cliff;
import app.fivemore.service.SimulationApi.Leg;
import app.fivemore.timetable.NycStudy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Dedicated controller for S9.1 Butterfly Effect single-trip delay experiments. */
@RestController
@RequestMapping("/v1/butterfly")
final class ButterflyApi {
  record Input(
      String city,
      String origin,
      String destination,
      String start,
      Integer minutes,
      Integer accessSeconds,
      Integer egressSeconds,
      Integer transferSeconds,
      String tripId,
      String fromStop,
      Integer delaySeconds) {}

  record DiscoverInput(
      String city,
      String origin,
      String destination,
      String start,
      Integer minutes,
      Integer accessSeconds,
      Integer egressSeconds,
      Integer transferSeconds) {}

  record StopOption(String id, String name, String departure) {}

  record ShiftedLeg(
      String from,
      String to,
      String originalDeparture,
      String delayedDeparture,
      String originalArrival,
      String delayedArrival) {}

  record TransferDiff(
      String baselineTrip,
      String baselineTripLabel,
      String delayedTrip,
      String delayedTripLabel,
      String atStopId,
      String atStopName) {}

  record Sample(
      String departure,
      String outcome,
      String baselineArrival,
      String delayedArrival,
      Long changeSeconds,
      List<Leg> baselineLegs,
      List<Leg> delayedLegs,
      TransferDiff changedTransfer) {}

  record Receipt(
      String scenarioKey,
      String city,
      String origin,
      String destination,
      String mode,
      String zone,
      String cutoff,
      String solver,
      String policy,
      List<NycStudy.Source> sources,
      String tripId,
      String tripLabel,
      String fromStop,
      String fromStopName,
      int delaySeconds,
      List<StopOption> tripStops,
      List<ShiftedLeg> shiftedSegments,
      Cliff baselineCliff,
      Cliff delayedCliff,
      DelayScenario.Summary summary,
      String caveat,
      List<Sample> samples) {}

  private static final String CAVEAT =
      "Single-corridor counterfactual: one simulated traveller per departure minute, holding all"
          + " other services, transfers and walks fixed. Not observed ridership or a network-wide"
          + " causal outcome; other vehicles do not hold.";

  private final CityCatalog catalog;

  ButterflyApi(CityCatalog catalog) {
    this.catalog = catalog;
  }

  @PostMapping
  Receipt run(@RequestBody Input input) {
    if (input.city == null
        || input.origin == null
        || input.destination == null
        || input.tripId == null
        || input.tripId.isBlank()
        || input.delaySeconds == null)
      throw new Failure(
          400, "REQUIRED", "Specify city, origin, destination, tripId and delaySeconds.");
    var w =
        catalog.resolveWindow(
            input.city,
            input.origin,
            input.destination,
            input.start,
            input.minutes,
            input.accessSeconds,
            input.egressSeconds,
            input.transferSeconds);
    int delay = CityCatalog.bounded(input.delaySeconds, 0, 14400);
    Stop fromStop =
        input.fromStop == null || input.fromStop.isBlank() ? null : new Stop(input.fromStop);
    catalog.acquireSlot();
    try {
      var table = catalog.timetable(w);
      var baseProfile = catalog.profile(w);
      return execute(w, table, baseProfile, input.tripId, fromStop, delay);
    } finally {
      catalog.releaseSlot();
    }
  }

  /**
   * Scan up to 12 distinct services used in the baseline corridor to surface the strongest
   * positive-saving delay headline automatically without hardcoding results.
   */
  @PostMapping("/discover")
  Receipt discover(@RequestBody DiscoverInput input) {
    if (input.city == null || input.origin == null || input.destination == null)
      throw new Failure(400, "REQUIRED", "Specify city, origin and destination.");
    var w =
        catalog.resolveWindow(
            input.city,
            input.origin,
            input.destination,
            input.start,
            input.minutes,
            input.accessSeconds,
            input.egressSeconds,
            input.transferSeconds);
    catalog.acquireSlot();
    try {
      var table = catalog.timetable(w);
      var baseProfile = catalog.profile(w);
      var trips = new LinkedHashSet<String>();
      for (var sample : baseProfile.samples()) {
        if (sample.result() instanceof Journey j) {
          for (var c : j.rides()) {
            trips.add(c.tripId());
            if (trips.size() >= 12) break;
          }
        }
        if (trips.size() >= 12) break;
      }
      if (trips.isEmpty())
        throw new Failure(404, "TRIP", "No reachable trips in this morning window.");
      int[] probeDelays = w.demo() ? new int[] {420, 300} : new int[] {300, 420};
      Receipt best = null;
      for (String tripId : trips) {
        for (int delay : probeDelays) {
          var candidate = execute(w, table, baseProfile, tripId, null, delay);
          if (best == null
              || candidate.summary().netSavedSeconds() > best.summary().netSavedSeconds()
              || (candidate.summary().netSavedSeconds() == best.summary().netSavedSeconds()
                  && candidate.summary().earlier() > best.summary().earlier())) {
            best = candidate;
          }
        }
      }
      return best;
    } finally {
      catalog.releaseSlot();
    }
  }

  private Receipt execute(
      ScenarioWindow w,
      Timetable table,
      DepartureProfile baseProfile,
      String tripId,
      Stop fromStop,
      int delay) {
    var req =
        new Request(
            w.origin(),
            w.destination(),
            w.start().toInstant(),
            w.cutoff().toInstant(),
            Duration.ofSeconds(w.access()),
            Duration.ofSeconds(w.egress()));
    DelayScenario.ResultPair pair;
    try {
      pair =
          DelayScenario.compare(
              baseProfile, table, req, w.count(), tripId, fromStop, Duration.ofSeconds(delay));
    } catch (IllegalArgumentException e) {
      String msg = e.getMessage() == null ? "Invalid delay scenario." : e.getMessage();
      if (msg.startsWith("Unknown trip")) throw new Failure(404, "TRIP", msg);
      throw Failure.invalid(msg);
    }
    Function<Stop, String> names = catalog.stopNames(w);
    var sources = catalog.sources(w);
    var ov = pair.overlay();
    String key =
        scenarioKey(
            w,
            sources,
            ov.tripId(),
            ov.fromStop().id(),
            delay);
    var stops =
        ov.tripStops().stream()
            .map(sc ->
                new StopOption(
                    sc.stop().id(),
                    names.apply(sc.stop()),
                    CityCatalog.format(sc.departure(), w.zone())))
            .toList();
    var shifted =
        ov.shifted().stream()
            .map(seg ->
                new ShiftedLeg(
                    names.apply(seg.before().from()),
                    names.apply(seg.before().to()),
                    CityCatalog.format(seg.before().departure(), w.zone()),
                    CityCatalog.format(seg.after().departure(), w.zone()),
                    CityCatalog.format(seg.before().arrival(), w.zone()),
                    CityCatalog.format(seg.after().arrival(), w.zone())))
            .toList();
    var samples =
        pair.comparisons().stream()
            .map(c ->
                new Sample(
                    CityCatalog.format(c.departure(), w.zone()),
                    c.outcome().name(),
                    c.baseline() instanceof Journey j ? CityCatalog.format(j.arrival(), w.zone()) : null,
                    c.delayed() instanceof Journey j ? CityCatalog.format(j.arrival(), w.zone()) : null,
                    c.changeSeconds(),
                    c.baseline() instanceof Journey j ? CityCatalog.legs(j, w.zone(), names) : List.of(),
                    c.delayed() instanceof Journey j ? CityCatalog.legs(j, w.zone(), names) : List.of(),
                    c.changedTransfer() == null
                        ? null
                        : new TransferDiff(
                            c.changedTransfer().baselineTrip(),
                            CityCatalog.tripLabel(
                                table, c.changedTransfer().baselineTrip(), w.zone(), names),
                            c.changedTransfer().delayedTrip(),
                            CityCatalog.tripLabel(
                                table, c.changedTransfer().delayedTrip(), w.zone(), names),
                            c.changedTransfer().atStop().id(),
                            names.apply(c.changedTransfer().atStop()))))
            .toList();
    return new Receipt(
        key,
        w.city().id(),
        w.origin().id(),
        w.destination().id(),
        w.demo() ? "fictional" : "scheduled",
        w.city().zone(),
        CityCatalog.format(w.cutoff().toInstant(), w.zone()),
        "connection-scan-v1",
        w.demo() ? "F01" : "fixed-v1",
        sources,
        ov.tripId(),
        CityCatalog.tripLabel(table, ov.tripId(), w.zone(), names),
        ov.fromStop().id(),
        names.apply(ov.fromStop()),
        delay,
        stops,
        shifted,
        CityCatalog.cliffOf(pair.baseline()),
        CityCatalog.cliffOf(pair.delayed()),
        pair.summary(),
        CAVEAT,
        samples);
  }

  private static String scenarioKey(
      ScenarioWindow w,
      List<NycStudy.Source> sources,
      String tripId,
      String fromStop,
      int delaySeconds) {
    String digests =
        sources.stream()
            .map(s -> s.name() + "=" + s.digest())
            .collect(Collectors.joining(","));
    String canonical =
        String.join(
            "|",
            "butterfly-v1",
            w.city().id(),
            digests,
            w.origin().id(),
            w.destination().id(),
            CityCatalog.format(w.start().toInstant(), w.zone()),
            Integer.toString(w.count()),
            Integer.toString(w.access()),
            Integer.toString(w.egress()),
            Integer.toString(w.transfer()),
            CityCatalog.format(w.cutoff().toInstant(), w.zone()),
            "connection-scan-v1",
            tripId,
            fromStop,
            Integer.toString(delaySeconds));
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
      return "bf-" + HexFormat.of().formatHex(hash, 0, 12);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
