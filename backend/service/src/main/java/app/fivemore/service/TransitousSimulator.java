package app.fivemore.service;

import app.fivemore.engine.DepartureProfile;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Cliff;
import app.fivemore.service.SimulationApi.Leg;
import app.fivemore.service.SimulationApi.Point;
import app.fivemore.service.SimulationApi.Receipt;
import app.fivemore.service.SimulationApi.ResolvedLocation;
import app.fivemore.service.SimulationApi.Station;
import app.fivemore.service.TransitousClient.ItineraryData;
import app.fivemore.service.TransitousClient.LegData;
import app.fivemore.service.TransitousClient.PlanData;
import app.fivemore.service.TransitousClient.RoadData;
import app.fivemore.timetable.Geo;
import app.fivemore.timetable.NycStudy;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic minute-by-minute cliff simulator, honest data-quality guardrails, wake-up planner,
 * and "Rescue me" (transit cliff vs. smooth cab curve) analyzer on top of Transitous itineraries.
 */
final class TransitousSimulator {
  private static final Set<String> TRANSIT =
      Set.of(
          "BUS",
          "TRAM",
          "SUBWAY",
          "SUBURBAN",
          "REGIONAL_RAIL",
          "LONG_DISTANCE",
          "HIGHSPEED_RAIL",
          "FERRY",
          "COACH",
          "RAIL",
          "TROLLEYBUS");
  private static final DateTimeFormatter CLOCK_12H =
      DateTimeFormatter.ofPattern("h:mm a", Locale.US);
  private static final int DEFAULT_CAB_PICKUP_SECONDS = 180;
  private static final double BUSY_TRAFFIC_MULTIPLIER = 1.55;

  record Spec(
      String originLabel,
      double originLat,
      double originLon,
      String destinationLabel,
      double destinationLat,
      double destinationLon,
      ZoneId zone,
      LocalDate date,
      Instant windowStart,
      int windowMinutes,
      LocalTime deadline,
      int prepMinutes,
      int bufferMinutes,
      Integer cabMinutesOverride) {}

  record Quality(
      String verdict,
      List<String> warnings,
      List<String> agencies,
      List<String> modes,
      int liveTripsCount,
      int totalTripsCount,
      int strippedLoops,
      String attribution,
      String sourcesUrl) {}

  record RoadEstimate(
      String source,
      Double distanceMeters,
      int pickupSeconds,
      int fastSeconds,
      int slowSeconds,
      String note) {}

  record RescueSummary(
      Integer cliffIndex,
      String cliffDeparture,
      String missedService,
      String beforeArrival,
      String nextTransitArrival,
      String cabFastArrival,
      String cabSlowArrival,
      Long savesMinSeconds,
      Long savesMaxSeconds,
      int cabBeatsTransitFastCount,
      int cabBeatsTransitBusyCount,
      String headline) {}

  record WakeSummary(
      String deadline,
      Integer latestSafeIndex,
      String leaveHome,
      String arriveAt,
      String wakeUp,
      int prepMinutes,
      int bufferMinutes,
      boolean meetsDeadline,
      boolean cabCanRescueDeadline,
      String cabRescueLeaveBy) {}

  record WorldPlan(
      City city,
      Receipt receipt,
      Quality quality,
      RoadEstimate road,
      RescueSummary rescue,
      WakeSummary wake,
      Instant fetchedAt,
      boolean cached) {}

  private record Candidate(
      Instant startTime,
      Instant endTime,
      long durationSeconds,
      int transfers,
      LegData firstRide,
      List<Leg> receiptLegs,
      int accessWalkSeconds,
      int egressWalkSeconds) {}

  private TransitousSimulator() {}

  static WorldPlan simulate(Spec spec, PlanData plan) {
    double straightMeters =
        Geo.haversineMeters(
            spec.originLat(), spec.originLon(), spec.destinationLat(), spec.destinationLon());

    List<Candidate> candidates = new ArrayList<>();
    int strippedLoops = 0;
    LinkedHashSet<String> agencies = new LinkedHashSet<>();
    LinkedHashSet<String> modes = new LinkedHashSet<>();
    int liveTrips = 0;

    Instant cutoff = spec.windowStart().plus(Duration.ofHours(6));
    Instant windowEnd = spec.windowStart().plusSeconds(spec.windowMinutes() * 60L);
    Instant lastOption = windowEnd.plusSeconds(30 * 60L);
    boolean rejectedCoach = false;
    itinerary:
    for (ItineraryData it : plan.itineraries()) {
      if (it.startTime().isBefore(spec.windowStart()) || !it.startTime().isBefore(lastOption))
        continue;
      if (straightMeters < 80000 && it.legs().stream().anyMatch(l -> l.mode().equals("COACH"))) {
        rejectedCoach = true;
        continue;
      }
      if (it.endTime().isAfter(cutoff)) continue;
      List<LegData> cleanTransit = new ArrayList<>();
      int accessWalk = 0;
      int egressWalk = 0;
      boolean seenTransit = false;
      boolean hasLive = false;

      for (LegData leg : it.legs()) {
        if (leg.mode().equals("WALK")) {
          if (!seenTransit) accessWalk += (int) Math.max(0, leg.durationSeconds());
          else egressWalk += (int) Math.max(0, leg.durationSeconds());
          continue;
        }
        if (!TRANSIT.contains(leg.mode())) continue itinerary;
        // Never reconnect the legs around an unreliable same-stop bus ride.
        if (!leg.fromName().isEmpty()
            && leg.fromName().equalsIgnoreCase(leg.toName())
            && leg.durationSeconds() <= 60) {
          strippedLoops++;
          continue itinerary;
        }
        if (leg.durationSeconds() <= 0) continue itinerary;
        seenTransit = true;
        egressWalk = 0; // Reset until trailing walk after last transit leg.
        cleanTransit.add(leg);
        if (leg.realTime()) hasLive = true;
      }
      if (cleanTransit.isEmpty()) continue;
      for (var leg : cleanTransit) {
        if (!leg.agencyName().isEmpty()) agencies.add(leg.agencyName());
        modes.add(leg.mode());
      }
      if (hasLive) liveTrips++;
      int transfers = Math.max(0, cleanTransit.size() - 1);
      candidates.add(
          new Candidate(
              it.startTime(),
              it.endTime(),
              it.durationSeconds(),
              transfers,
              cleanTransit.getFirst(),
              it.legs().stream().map(leg -> toReceiptLeg(leg, spec)).toList(),
              accessWalk,
              egressWalk));
    }

    RoadEstimate road = computeRoad(spec, plan.road());
    Quality quality =
        assessQuality(
            candidates,
            agencies,
            modes,
            liveTrips,
            strippedLoops,
            straightMeters,
            plan.road(),
            rejectedCoach,
            windowEnd);
    if (quality.verdict().equals("POOR") || quality.verdict().equals("NO_SERVICE"))
      candidates.clear();
    int count = spec.windowMinutes();
    Candidate[] chosen = new Candidate[count];
    Instant[] starts = new Instant[count];

    for (int i = 0; i < count; i++) {
      Instant dep = spec.windowStart().plusSeconds(60L * i);
      starts[i] = dep;
      Candidate best = null;
      for (Candidate c : candidates) {
        if (c.startTime().isBefore(dep) || c.endTime().isAfter(cutoff)) continue;
        if (best == null || isBetter(c, best)) best = c;
      }
      chosen[i] = best;
    }

    Instant deadlineInstant =
        spec.deadline() == null
            ? null
            : spec.date().atTime(spec.deadline()).atZone(spec.zone()).toInstant();

    List<Point> samples = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      String depStr = CityCatalog.format(starts[i], spec.zone());
      Candidate c = chosen[i];
      if (c == null) {
        samples.add(
            new Point(depStr, null, "NO_JOURNEY_BY_CUTOFF", null, false, null, null, List.of()));
        continue;
      }
      int end = i;
      while (end + 1 < count
          && chosen[end + 1] != null
          && chosen[end + 1].endTime().equals(c.endTime())) {
        end++;
      }
      boolean lowerBound = end + 1 == count || chosen[end + 1] == null;
      Long tax5 =
          i + 5 < count && chosen[i + 5] != null
              ? Math.max(0L, Duration.between(c.endTime(), chosen[i + 5].endTime()).toSeconds())
              : null;
      Long margin =
          deadlineInstant == null
              ? null
              : Duration.between(c.endTime(), deadlineInstant).toSeconds();
      samples.add(
          new Point(
              depStr,
              CityCatalog.format(c.endTime(), spec.zone()),
              "REACHABLE",
              end - i,
              lowerBound,
              tax5,
              margin,
              c.receiptLegs()));
    }

    Cliff cliff = chosen[count - 1] == null ? null : worstCliff(chosen);
    DepartureProfile.Counts oneMin = counts(chosen, 1);
    DepartureProfile.Counts fiveMin = counts(chosen, 5);

    RescueSummary rescue =
        candidates.isEmpty() ? null : computeRescue(starts, chosen, cliff, road, spec.zone());
    WakeSummary wake =
        computeWake(
            spec, starts, chosen, road, quality.verdict().equals("TIMETABLE"), plan.fetchedAt());
    int initialIdx =
        wake.latestSafeIndex() != null
            ? wake.latestSafeIndex()
            : cliff == null ? 0 : cliff.index() - 1;
    Candidate selected = chosen[initialIdx];
    int access = selected == null ? 0 : Math.min(3600, selected.accessWalkSeconds());
    int egress = selected == null ? 0 : Math.min(3600, selected.egressWalkSeconds());
    String slug = "world:" + slugify(spec.originLabel()) + "-" + slugify(spec.destinationLabel());

    City city =
        new City(
            slug,
            spec.originLabel() + " → " + spec.destinationLabel(),
            spec.date().toString(),
            spec.zone().getId(),
            CityCatalog.format(spec.windowStart(), spec.zone()),
            count,
            access,
            egress,
            180,
            List.of(
                new Station(
                    "WORLD:ORIGIN",
                    spec.originLabel(),
                    "origin",
                    spec.originLat(),
                    spec.originLon()),
                new Station(
                    "WORLD:DEST",
                    spec.destinationLabel(),
                    "destination",
                    spec.destinationLat(),
                    spec.destinationLon())),
            "Worldwide open transit schedule via Transitous (MOTIS). Estimates only.",
            (spec.originLat() + spec.destinationLat()) / 2.0,
            (spec.originLon() + spec.destinationLon()) / 2.0,
            true,
            false);

    ResolvedLocation resolved =
        new ResolvedLocation(
            spec.originLabel(),
            spec.originLat(),
            spec.originLon(),
            "WORLD:ORIGIN",
            spec.originLabel(),
            null,
            spec.destinationLabel(),
            spec.destinationLat(),
            spec.destinationLon(),
            "WORLD:DEST",
            spec.destinationLabel(),
            null);

    List<NycStudy.Source> sources =
        agencies.isEmpty()
            ? List.of(new NycStudy.Source("Transitous", "MOTIS / OpenStreetMap", "live-query"))
            : agencies.stream()
                .limit(6)
                .map(a -> new NycStudy.Source(a, "via Transitous", "live-query"))
                .toList();

    Receipt receipt =
        new Receipt(
            slug,
            "WORLD:ORIGIN",
            "WORLD:DEST",
            "scheduled",
            spec.zone().getId(),
            CityCatalog.format(cutoff, spec.zone()),
            "transitous-motis-v5",
            "world-transitous-v1",
            sources,
            access,
            egress,
            180,
            initialIdx,
            samples.get(initialIdx),
            cliff,
            oneMin,
            fiveMin,
            samples,
            resolved);

    return new WorldPlan(
        city, receipt, quality, road, rescue, wake, plan.fetchedAt(), plan.cached());
  }

  private static boolean isBetter(Candidate a, Candidate b) {
    int cmp = a.endTime().compareTo(b.endTime());
    if (cmp != 0) return cmp < 0;
    if (a.transfers() != b.transfers()) return a.transfers() < b.transfers();
    // Same arrival & transfers: prefer the later home departure (less platform waiting).
    return a.startTime().isAfter(b.startTime());
  }

  private static Leg toReceiptLeg(LegData l, Spec spec) {
    ZoneId zone = spec.zone();
    boolean walk = l.mode().equals("WALK");
    String from = l.fromName().isEmpty() ? "Stop" : l.fromName();
    String to = l.toName().isEmpty() ? "Stop" : l.toName();
    if (walk && from.equals("START")) from = spec.originLabel();
    if (walk && to.equals("END")) to = spec.destinationLabel();
    String tripTag =
        walk
            ? "Walk"
            : formatServiceLabel(l) + (l.agencyName().isEmpty() ? "" : " · " + l.agencyName());
    return new Leg(
        tripTag,
        from,
        to,
        CityCatalog.format(l.startTime(), zone),
        CityCatalog.format(l.endTime(), zone));
  }

  static String formatServiceLabel(LegData l) {
    String mode =
        switch (l.mode()) {
          case "BUS" -> "Bus";
          case "TRAM" -> "Tram";
          case "SUBWAY" -> "Metro";
          case "SUBURBAN" -> "Suburban rail";
          case "REGIONAL_RAIL" -> "Regional train";
          case "LONG_DISTANCE", "HIGHSPEED_RAIL" -> "Rail";
          case "FERRY" -> "Ferry";
          case "COACH" -> "Coach";
          default -> "Transit";
        };
    String route = !l.routeShortName().isEmpty() ? l.routeShortName() : l.routeLongName();
    if (route.isEmpty()) return mode;
    if (route.toLowerCase(Locale.ROOT).startsWith(mode.toLowerCase(Locale.ROOT))) return route;
    return mode + " " + route;
  }

  private static Cliff worstCliff(Candidate[] chosen) {
    int bestIdx = -1;
    long bestPenalty = 0;
    int ties = 0;
    for (int i = 1; i < chosen.length; i++) {
      if (chosen[i - 1] == null || chosen[i] == null) continue;
      long delta = Duration.between(chosen[i - 1].endTime(), chosen[i].endTime()).toSeconds();
      if (delta <= 0) continue;
      if (delta > bestPenalty) {
        bestPenalty = delta;
        bestIdx = i;
        ties = 1;
      } else if (delta == bestPenalty) {
        ties++;
      }
    }
    return bestIdx < 0 ? null : new Cliff(bestIdx, bestPenalty, ties);
  }

  private static DepartureProfile.Counts counts(Candidate[] chosen, int step) {
    int possible = Math.max(0, chosen.length - step);
    int comparable = 0, free = 0, lost = 0;
    for (int i = 0; i < possible; i++) {
      if (chosen[i] != null && chosen[i + step] != null) {
        comparable++;
        if (chosen[i].endTime().equals(chosen[i + step].endTime())) free++;
      } else if (chosen[i] != null && chosen[i + step] == null) {
        lost++;
      }
    }
    return new DepartureProfile.Counts(possible, comparable, free, lost);
  }

  private static RoadEstimate computeRoad(Spec spec, RoadData upstream) {
    if (spec.cabMinutesOverride() != null && spec.cabMinutesOverride() >= 1) {
      int sec = spec.cabMinutesOverride() * 60;
      return new RoadEstimate(
          "MANUAL",
          upstream != null ? upstream.distanceMeters() : null,
          0,
          sec,
          sec,
          "Using your manual cab/auto estimate (no live traffic).");
    }
    if (upstream != null && upstream.durationSeconds() > 0) {
      int fast = (int) Math.max(60, upstream.durationSeconds());
      int slow = (int) Math.max(fast + 180, Math.round(fast * BUSY_TRAFFIC_MULTIPLIER));
      String srcNote =
          "OSRM".equals(upstream.source())
              ? "Self-hosted OSRM road route + 3 min pickup wait. Illustrative range, not live"
                  + " traffic: route time plus up to 55% or 3 min, whichever is greater."
              : "OpenStreetMap road route via Transitous + 3 min pickup wait. Illustrative range,"
                  + " not live traffic: route time plus up to 55% or 3 min, whichever is"
                  + " greater.";
      return new RoadEstimate(
          upstream.source(),
          upstream.distanceMeters(),
          DEFAULT_CAB_PICKUP_SECONDS,
          fast,
          slow,
          srcNote);
    }
    return new RoadEstimate(
        "UNAVAILABLE",
        null,
        0,
        0,
        0,
        "No driving route returned. Enter your own cab time to compare.");
  }

  private static Quality assessQuality(
      List<Candidate> candidates,
      Set<String> agencies,
      Set<String> modes,
      int liveTrips,
      int strippedLoops,
      double straightMeters,
      RoadData road,
      boolean rejectedCoach,
      Instant windowEnd) {
    List<String> warnings = new ArrayList<>();
    String attribution =
        agencies.isEmpty()
            ? "Data via Transitous & OpenStreetMap"
            : String.join(" · ", agencies.stream().limit(4).toList()) + " · via Transitous";

    String verdict = "TIMETABLE";
    if (candidates.isEmpty()) {
      verdict = rejectedCoach ? "POOR" : "NO_SERVICE";
      warnings.add(
          rejectedCoach
              ? "Only intercity coach options remained for a local trip. Check the local operator"
                  + " or enter your timetable."
              : "No usable journey was returned for this window. This does not mean there is no"
                  + " service.");
    } else {
      List<Long> durations = candidates.stream().map(Candidate::durationSeconds).sorted().toList();
      long median = durations.get(durations.size() / 2);
      // A user-entered cab duration must never change a transit quality decision.
      if ((straightMeters < 45000 && median > 150 * 60L)
          || (road != null && straightMeters < 80000 && median > road.durationSeconds() * 4.5)) {
        verdict = "POOR";
        warnings.add("Unusually long transit detour. Check for missing local services.");
      } else {
        if (strippedLoops > 0) warnings.add("Skipped journeys with a suspicious same-stop ride.");
        if (modes.equals(Set.of("BUS")))
          warnings.add("Bus-only results. Traffic and missing rail options can change this trip.");
        long departures =
            candidates.stream()
                .map(Candidate::startTime)
                .filter(t -> t.isBefore(windowEnd))
                .distinct()
                .count();
        if (departures < 3) warnings.add("Fewer than three distinct starts in this window.");
        if (candidates.stream().noneMatch(c -> !c.startTime().isBefore(windowEnd.minusSeconds(60))))
          warnings.add("Missing options at the end of the window. No largest delay reported.");
        if (!warnings.isEmpty()) verdict = "LIMITED";
      }
    }
    return new Quality(
        verdict,
        List.copyOf(warnings),
        List.copyOf(agencies),
        List.copyOf(modes),
        liveTrips,
        candidates.size(),
        strippedLoops,
        attribution,
        TransitousClient.SOURCES_URL);
  }

  private static RescueSummary computeRescue(
      Instant[] starts, Candidate[] chosen, Cliff cliff, RoadEstimate road, ZoneId zone) {
    if ("UNAVAILABLE".equals(road.source()) || road.fastSeconds() <= 0) {
      return new RescueSummary(
          cliff != null ? cliff.index() : null,
          cliff != null ? CityCatalog.format(starts[cliff.index()], zone) : null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          0,
          0,
          "Enter a road/cab estimate to compare against transit cliffs.");
    }

    int fastBeats = 0;
    int busyBeats = 0;
    for (int i = 0; i < starts.length; i++) {
      if (chosen[i] == null) continue;
      Instant cabFast = starts[i].plusSeconds(road.pickupSeconds() + road.fastSeconds());
      Instant cabSlow = starts[i].plusSeconds(road.pickupSeconds() + road.slowSeconds());
      if (cabFast.isBefore(chosen[i].endTime())) fastBeats++;
      if (cabSlow.isBefore(chosen[i].endTime())) busyBeats++;
    }

    if (cliff == null) {
      return new RescueSummary(
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          fastBeats,
          busyBeats,
          "No complete one-minute jump to compare. Select a departure to compare travel times.");
    }

    int idx = cliff.index();
    Candidate before = chosen[idx - 1];
    Candidate after = chosen[idx];
    Instant dep = starts[idx];
    Instant cabFast = dep.plusSeconds(road.pickupSeconds() + road.fastSeconds());
    Instant cabSlow = dep.plusSeconds(road.pickupSeconds() + road.slowSeconds());
    long savesMin = Duration.between(cabSlow, after.endTime()).toSeconds();
    long savesMax = Duration.between(cabFast, after.endTime()).toSeconds();

    String missed =
        clock(before.firstRide().startTime(), zone) + " " + formatServiceLabel(before.firstRide());
    String nextArrStr = clock(after.endTime(), zone);
    String cabRangeStr =
        cabFast.equals(cabSlow)
            ? clock(cabFast, zone)
            : clock(cabFast, zone) + "–" + clock(cabSlow, zone);

    String headline;
    if (savesMin > 60) {
      headline =
          "Slept through the "
              + missed
              + "? Next transit arrives "
              + nextArrStr
              + ". A cab gets you there around "
              + cabRangeStr
              + " ("
              + (savesMin / 60)
              + "–"
              + Math.max(savesMin / 60, savesMax / 60)
              + " min faster).";
    } else if (savesMax > 60) {
      headline =
          "Slept through the "
              + missed
              + "? Next transit arrives "
              + nextArrStr
              + ". In light traffic a cab reaches around "
              + cabRangeStr
              + " (up to "
              + (savesMax / 60)
              + " min faster, traffic-dependent).";
    } else {
      headline =
          "Even if you miss the "
              + missed
              + " (next transit arrives "
              + nextArrStr
              + "), transit still matches or beats an estimated cab ("
              + cabRangeStr
              + ").";
    }

    return new RescueSummary(
        idx,
        CityCatalog.format(dep, zone),
        missed,
        CityCatalog.format(before.endTime(), zone),
        CityCatalog.format(after.endTime(), zone),
        CityCatalog.format(cabFast, zone),
        CityCatalog.format(cabSlow, zone),
        savesMin,
        savesMax,
        fastBeats,
        busyBeats,
        headline);
  }

  private static WakeSummary computeWake(
      Spec spec,
      Instant[] starts,
      Candidate[] chosen,
      RoadEstimate road,
      boolean eligible,
      Instant fetchedAt) {
    if (spec.deadline() == null || !eligible) {
      return new WakeSummary(
          spec.deadline() == null ? null : spec.deadline().toString(),
          null,
          null,
          null,
          null,
          spec.prepMinutes(),
          spec.bufferMinutes(),
          false,
          false,
          null);
    }
    Instant deadlineInstant = spec.date().atTime(spec.deadline()).atZone(spec.zone()).toInstant();
    Integer latestIdx = null;
    for (int i = starts.length - 1; i >= 0; i--) {
      if (chosen[i] != null && !chosen[i].endTime().isAfter(deadlineInstant)) {
        latestIdx = i;
        break;
      }
    }
    String deadlineStr = spec.deadline().format(DateTimeFormatter.ofPattern("HH:mm"));
    boolean cabCanRescue = false;
    String cabLeaveBy = null;
    if (!"UNAVAILABLE".equals(road.source()) && road.slowSeconds() > 0) {
      Instant latestCabDep =
          deadlineInstant.minusSeconds(road.pickupSeconds() + road.slowSeconds());
      if (!latestCabDep.isBefore(starts[0])) {
        cabCanRescue = true;
        cabLeaveBy = CityCatalog.format(latestCabDep, spec.zone());
      }
    }

    if (latestIdx == null) {
      return new WakeSummary(
          deadlineStr,
          null,
          null,
          null,
          null,
          spec.prepMinutes(),
          spec.bufferMinutes(),
          false,
          cabCanRescue,
          cabLeaveBy);
    }

    Instant leave = starts[latestIdx];
    Instant arrive = chosen[latestIdx].endTime();
    Instant wake = leave.minusSeconds((spec.prepMinutes() + spec.bufferMinutes()) * 60L);
    return new WakeSummary(
        deadlineStr,
        latestIdx,
        CityCatalog.format(leave, spec.zone()),
        CityCatalog.format(arrive, spec.zone()),
        wake.isAfter(fetchedAt) ? CityCatalog.format(wake, spec.zone()) : null,
        spec.prepMinutes(),
        spec.bufferMinutes(),
        true,
        cabCanRescue,
        cabLeaveBy);
  }

  private static String clock(Instant t, ZoneId zone) {
    return t.plusSeconds(30).atZone(zone).format(CLOCK_12H);
  }

  private static String slugify(String raw) {
    String s = raw == null ? "place" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
    s = s.replaceAll("^-+|-+$", "");
    return s.isEmpty() ? "place" : s.substring(0, Math.min(20, s.length()));
  }
}
