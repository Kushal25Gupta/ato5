package app.fivemore.service;

import app.fivemore.service.AskApi.Delay;
import app.fivemore.service.AskApi.Route;
import app.fivemore.service.AskModel.Call;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Leg;
import app.fivemore.service.SimulationApi.Point;
import app.fivemore.service.SimulationApi.Receipt;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * All facts and every candidate explanation come from the same fixed-window Java runs as the UI.
 */
@Component
final class AskTools {
  private final SimulationApi simulations;
  private final ButterflyApi butterfly;

  AskTools(SimulationApi simulations, ButterflyApi butterfly) {
    this.simulations = simulations;
    this.butterfly = butterfly;
  }

  record Result(
      Integer index, String departure, String arrival, Delay delay, List<String> sentences) {}

  Result execute(Call call, Route route, City city) {
    String deadline =
        call.name().equals("latest_departure")
            ? OffsetDateTime.parse(city.start()).with(LocalTime.parse(call.time())).toString()
            : null;
    var receipt =
        simulations.simulate(
            new SimulationApi.Input(
                route.city(),
                route.origin(),
                route.destination(),
                null,
                null,
                null,
                route.accessSeconds(),
                route.egressSeconds(),
                route.transferSeconds(),
                deadline,
                null,
                null,
                null,
                null,
                null,
                null));
    return switch (call.name()) {
      case "latest_departure" -> latest(receipt, deadline);
      case "delay_train" -> delay(receipt, call);
      case "biggest_cliff" -> cliff(receipt);
      default ->
          throw ApiErrors.Failure.invalid("Choose an arrival deadline, train delay or cliff.");
    };
  }

  private static String time(String iso) {
    var t = OffsetDateTime.parse(iso);
    return t.format(
        DateTimeFormatter.ofPattern(t.getSecond() == 0 ? "h:mm a" : "h:mm:ss a", Locale.US));
  }

  private static String duration(long seconds) {
    return seconds / 60 + " min" + (seconds % 60 == 0 ? "" : " " + seconds % 60 + " s");
  }

  static Result latest(Receipt receipt, String deadline) {
    if (OffsetDateTime.parse(deadline).isAfter(OffsetDateTime.parse(receipt.cutoff())))
      throw ApiErrors.Failure.invalid(
          "That deadline is beyond the morning timetable. Try an earlier time.");
    var samples = receipt.samples();
    for (int i = samples.size() - 1; i >= 0; i--) {
      Point point = samples.get(i);
      if (point.arrival() == null
          || OffsetDateTime.parse(point.arrival()).isAfter(OffsetDateTime.parse(deadline)))
        continue;
      String leave = time(point.departure()), arrive = time(point.arrival()), by = time(deadline);
      return new Result(
          i,
          point.departure(),
          point.arrival(),
          null,
          List.of(
              "The latest tested start is "
                  + leave
                  + ", getting you there at "
                  + arrive
                  + " for your "
                  + by
                  + " deadline.",
              "To arrive by "
                  + by
                  + ", leave home at "
                  + leave
                  + " — the latest start in this window that gets you there at "
                  + arrive
                  + "."));
    }
    return new Result(
        null,
        null,
        null,
        null,
        List.of(
            "No tested departure gets you there by "
                + time(deadline)
                + ". Try an earlier start window."));
  }

  static Result cliff(Receipt receipt) {
    if (receipt.cliff() == null) {
      String message =
          receipt.samples().stream().anyMatch(p -> p.arrival() == null)
              ? "Some arrivals are missing, so I can’t rank the whole window."
              : "No one-minute change makes you arrive later in this window.";
      return new Result(null, null, null, null, List.of(message));
    }
    int i = receipt.cliff().index() - 1;
    Point before = receipt.samples().get(i), after = receipt.samples().get(i + 1);
    String a = time(before.departure()), b = time(after.departure());
    String cost = duration(receipt.cliff().penaltySeconds());
    return new Result(
        i,
        before.departure(),
        before.arrival(),
        null,
        List.of(
            "Leaving at " + b + " instead of " + a + " pushes your arrival back by " + cost + ".",
            "Your biggest jump is "
                + cost
                + " later if you leave at "
                + b
                + " rather than "
                + a
                + "."));
  }

  private Result delay(Receipt receipt, Call call) {
    // Only baseline services actually shown by the route are addressable. Never guess a trip ID.
    var matches =
        receipt.samples().stream()
            .flatMap(p -> p.legs().stream())
            .filter(l ->
                OffsetDateTime.parse(l.departure())
                    .toLocalTime()
                    .equals(LocalTime.parse(call.time())))
            .map(Leg::trip)
            .distinct()
            .toList();
    if (matches.size() != 1)
      throw ApiErrors.Failure.invalid(
          "That time doesn’t identify exactly one service on this route. Choose the train in"
              + " Butterfly.");
    int seconds = call.minutes() * 60;
    String trip = matches.getFirst();
    var result =
        butterfly.run(
            new ButterflyApi.Input(
                receipt.city(),
                receipt.origin(),
                receipt.destination(),
                null,
                null,
                receipt.accessSeconds(),
                receipt.egressSeconds(),
                receipt.transferSeconds(),
                trip,
                null,
                seconds));
    var s = result.summary();
    var train =
        receipt.samples().stream()
            .flatMap(p -> p.legs().stream())
            .filter(l ->
                l.trip().equals(trip)
                    && OffsetDateTime.parse(l.departure())
                        .toLocalTime()
                        .equals(LocalTime.parse(call.time())))
            .findFirst()
            .orElseThrow();
    String service = time(train.departure()) + " service from " + train.from();
    String effect =
        s.matchedFinite() == 0
            ? "has no comparable arrivals"
            : s.netSavedSeconds() == 0
                ? "leaves total arrival time unchanged"
                : (s.netSavedSeconds() > 0 ? "saves " : "costs ")
                    + duration(Math.abs(s.netSavedSeconds()))
                    + " overall across "
                    + s.matchedFinite()
                    + " comparable departures";
    return new Result(
        null,
        null,
        null,
        new Delay(trip, result.fromStop(), seconds),
        List.of(
            "Delaying the " + service + " by " + duration(seconds) + " " + effect + ".",
            "A " + duration(seconds) + " delay on the " + service + " " + effect + "."));
  }
}
