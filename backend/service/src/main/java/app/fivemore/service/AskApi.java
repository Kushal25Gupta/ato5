package app.fivemore.service;

import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.service.AskModel.Call;
import app.fivemore.service.SimulationApi.City;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Local by default. Only an explicit server setting enables remote inference. */
@RestController
@RequestMapping("/v1/ask")
final class AskApi {
  record Route(
      String city,
      String origin,
      String destination,
      Integer accessSeconds,
      Integer egressSeconds,
      Integer transferSeconds) {}

  record Input(String question, Route route) {}

  record Mode(String provider) {}

  record Delay(String tripId, String fromStop, int delaySeconds) {}

  record Answer(
      String answer,
      String source,
      String tool,
      Route route,
      String from,
      String to,
      String date,
      String zone,
      String mode,
      String windowStart,
      String windowEnd,
      Integer index,
      String departure,
      String arrival,
      Delay delay) {}

  private final List<City> cities;
  private final AskTools tools;
  private final AskModel model;
  private final String provider;
  private final Semaphore slots = new Semaphore(2);

  @Autowired
  AskApi(
      CityCatalog catalog,
      AskTools tools,
      @Value("${ato5.ask.provider}") String provider,
      @Value("${ato5.ask.model}") String model,
      @Value("${ato5.ask.project}") String project,
      @Value("${ato5.ask.location}") String location) {
    this(catalog, tools, provider, GeminiModel.configured(provider, model, project, location));
  }

  AskApi(CityCatalog catalog, AskTools tools, String provider, AskModel model) {
    this.cities = catalog.cities().stream().filter(c -> !c.imported()).toList();
    this.tools = tools;
    this.model = model;
    this.provider = provider;
  }

  @GetMapping
  Mode mode() {
    return new Mode(provider);
  }

  private City city(String id) {
    return cities.stream()
        .filter(c -> c.id().equals(id))
        .findFirst()
        .orElseThrow(() ->
            Failure.invalid(
                "Ask ato5 works with the built-in timetables. Choose one in the route form."));
  }

  private String station(City city, String id, String role) {
    CityCatalog.stop(city, id, role);
    return city.stops().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow().name();
  }

  @PostMapping(consumes = "application/json")
  Answer ask(@RequestBody Input input) {
    return answer(input, null);
  }

  Answer answer(Input input, DailyApi.Plan daily) {
    var catalogue = daily == null ? cities : List.of(daily.city());
    if (input == null
        || input.question() == null
        || input.question().isBlank()
        || input.question().length() > 320
        || input.route() == null)
      throw new Failure(
          400, "REQUIRED", "Choose a route and ask a short question (up to 320 characters).");
    String question = input.question().strip();
    var current = input.route();
    var selected = daily == null ? city(current.city()) : daily.city();
    station(selected, current.origin(), "origin");
    station(selected, current.destination(), "destination");
    if (current.origin().equals(current.destination()))
      throw Failure.invalid("Choose two different stops.");
    if (!slots.tryAcquire())
      throw new Failure(429, "BUSY", "Ask ato5 is busy. Try the route form.");
    try {
      AskModel.Selection selection = null;
      if (model != null) {
        try {
          selection = model.select(question, current, catalogue);
        } catch (IOException | RuntimeException unavailable) {
          // Never return upstream bodies, user text, request metadata or authentication errors.
          throw new Failure(
              503,
              "MODEL_UNAVAILABLE",
              "Gemini couldn’t read this request. Use the route form below or check server setup.");
        }
      }
      Call call =
          AskLanguage.interpret(
              question, current, catalogue, selection == null ? null : selection.call());
      var target = daily == null ? city(call.city()) : daily.city();
      String from = station(target, call.origin(), "origin"),
          to = station(target, call.destination(), "destination");
      boolean same =
          current.city().equals(call.city())
              && current.origin().equals(call.origin())
              && current.destination().equals(call.destination());
      var route =
          new Route(
              call.city(),
              call.origin(),
              call.destination(),
              same && current.accessSeconds() != null
                  ? current.accessSeconds()
                  : target.accessSeconds(),
              same && current.egressSeconds() != null
                  ? current.egressSeconds()
                  : target.egressSeconds(),
              same && current.transferSeconds() != null
                  ? current.transferSeconds()
                  : target.transferSeconds());
      if (daily != null && (!same || call.name().equals("delay_train")))
        throw Failure.invalid(
            "Daily questions use the selected route. Use Butterfly for hypothetical delays.");
      var result =
          daily == null
              ? tools.execute(call, route, target)
              : call.name().equals("biggest_cliff")
                  ? AskTools.cliff(daily.receipt())
                  : AskTools.latest(
                      daily.receipt(),
                      java.time.OffsetDateTime.parse(target.start())
                          .with(java.time.LocalTime.parse(call.time()))
                          .toString());
      String answer = result.sentences().getFirst();
      String source = model == null ? "local" : "engine-fallback";
      if (selection != null) {
        try {
          String proposed = selection.speaker().explain(result.sentences());
          // Stronger than checking numbers: protects units, signs, role swaps and negation too.
          if (result.sentences().contains(proposed)) {
            answer = proposed;
            source = "gemini";
          }
        } catch (IOException | RuntimeException unverified) {
          // The deterministic answer survives explanation failure.
        }
      }
      if (daily != null) {
        boolean matched = result.index() != null && daily.matchedStarts().contains(result.index());
        answer =
            (matched
                    ? "Partial rail updates, not guaranteed. "
                    : "Timetable estimate, no confirmed live timing for this start. ")
                + answer;
      }
      var end = java.time.OffsetDateTime.parse(target.start()).plusMinutes(target.minutes() - 1);
      return new Answer(
          answer,
          source,
          call.name(),
          route,
          from,
          to,
          target.date(),
          target.zone(),
          target.id().equals("demo") ? "fictional" : "scheduled",
          target.start(),
          end.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME),
          result.index(),
          result.departure(),
          result.arrival(),
          result.delay());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new Failure(503, "INTERRUPTED", "Request interrupted. Use the route form below.");
    } finally {
      slots.release();
    }
  }
}
