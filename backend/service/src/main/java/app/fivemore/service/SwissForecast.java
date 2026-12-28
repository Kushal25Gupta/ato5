package app.fivemore.service;

import app.fivemore.engine.Timetable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Optional, explicitly approved Swiss 40 v2 scorer. Never uses the tram, observed times or alarms.
 */
@RestController
final class SwissForecast {
  private static final String STUDY = "swiss-40-v2";
  private static final String MODEL = "on-time-logit-v1";
  private static final List<String> FEATURES =
      List.of("slackMinutes", "waitMinutes", "feasibleTrains", "minutesSinceSeven");
  private static final Set<String> GATES =
      Set.of(
          "Lower pooled Brier score",
          "Lower Brier score on every test day",
          "Calibration error ≤ 5%",
          "Label coverage ≥ 95%",
          "At least one prediction ≥ 90%",
          "Late share ≤ 10% at threshold",
          "At least 20 test dates");

  record Report(boolean enabled, String date, List<Double> probabilities) {}

  private static final Report OFF = new Report(false, null, List.of());
  private final Report snapshot;

  SwissForecast(
      CityCatalog catalog,
      @Value("${ato5.forecast.directory:}") String directory,
      @Value("${ato5.forecast.approved-sha256:}") String approved) {
    snapshot = load(catalog, directory, approved);
  }

  @GetMapping("/v1/swiss-40")
  Report get() {
    return snapshot;
  }

  private static Report load(CityCatalog catalog, String directory, String approved) {
    if (directory.isBlank() || approved.isBlank()) return OFF;
    try {
      var folder = Path.of(directory);
      var candidate = Files.readAllBytes(folder.resolve("candidate.json"));
      var report = Files.readAllBytes(folder.resolve("evaluation.json"));
      var weights = validate(candidate, report, approved);
      var window = catalog.resolveWindow("zurich", "6000", "91299", null, null, null, null, null);
      if (window.first().getDayOfWeek().getValue() > 5 || window.first().getHour() != 7) return OFF;
      return score(weights, catalog.timetable(window), window.first());
    } catch (IOException | RuntimeException invalid) {
      LoggerFactory.getLogger(SwissForecast.class)
          .warn("Swiss score disabled: review candidate, evaluation and timetable");
      return OFF;
    }
  }

  static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void require(boolean ok) {
    if (!ok) throw new IllegalArgumentException("Ineligible Swiss 40 candidate");
  }

  static JsonNode validate(byte[] candidate, byte[] evaluation, String approved) {
    require(digest(candidate).equals(approved));
    var json = JsonMapper.shared();
    var c = json.readTree(candidate);
    require(digest(evaluation).equals(c.path("evaluationSha256").asString("")));
    var r = json.readTree(evaluation);
    var p = c.path("protocol");
    require(
        MODEL.equals(c.path("model").asString(""))
            && STUDY.equals(p.path("version").asString(""))
            && STUDY.equals(r.path("version").asString(""))
            && r.path("candidateExported").asBoolean(false)
            && r.path("calibrated").asBoolean(false));
    require(
        p.path("train").size() == 30
            && p.path("calibrate").size() == 10
            && p.path("test").size() == 20
            && r.path("days").size() == 20
            && p.path("access").asInt() == 600
            && p.path("egress").asInt() == 300
            && p.path("budget").asInt() == 2700
            && p.path("snooze").asInt() == 300
            && p.path("samples").asInt() == 115
            && p.path("start").asInt() == 25200);
    var dates = new java.util.HashSet<String>();
    for (var day : p.path("test"))
      require(dates.add(day.asString()) && r.path("days").has(day.asString()));
    var gates = r.path("gates");
    require(Set.copyOf(gates.propertyNames()).equals(GATES));
    for (var gate : gates) require(gate.isBoolean() && gate.asBoolean());
    var model = r.path("results").path(MODEL);
    double ece = number(model.path("ece"));
    require(ece >= 0 && ece < 0.05 && model.path("known").asInt() >= 2185);
    var w = c.path("weights");
    require(w.path("features").equals(json.valueToTree(FEATURES)));
    for (var name : List.of("mean", "scale", "coefficients")) {
      var vector = w.path(name);
      require(vector.isArray() && vector.size() == 4);
      for (var value : vector) require(number(value) > 0 || !name.equals("scale"));
    }
    for (var name : List.of("intercept", "sigmoidSlope", "sigmoidIntercept")) number(w.path(name));
    return w;
  }

  private static double number(JsonNode n) {
    require(n.isNumber() && Double.isFinite(n.asDouble()));
    return n.asDouble();
  }

  /**
   * Mirrors forecast.py cases(): deadline is relative to the original home start, not the snooze.
   */
  static Report score(JsonNode w, Timetable table, OffsetDateTime start) {
    var trains =
        table.connections().stream()
            .filter(c ->
                c.from().id().equals("6000")
                    && c.to().id().equals("3000")
                    && c.pickupAllowed()
                    && c.dropOffAllowed())
            .toList();
    var probabilities = new ArrayList<Double>();
    for (int i = 0; i < 115; i++) {
      long initial = start.toEpochSecond() + 60L * i;
      long ready = initial + 900, latest = initial + 2400;
      long departure = Long.MAX_VALUE, arrival = Long.MAX_VALUE;
      int count = 0;
      for (var c : trains) {
        long d = c.departure().getEpochSecond(), a = c.arrival().getEpochSecond();
        if (d < ready || a <= d || a > start.toEpochSecond() + 21600) continue;
        departure = Math.min(departure, d);
        arrival = Math.min(arrival, a);
        if (a <= latest) count++;
      }
      if (departure == Long.MAX_VALUE) return OFF;
      double[] features = {(latest - arrival) / 60.0, (departure - ready) / 60.0, count, i + 5};
      double z = number(w.get("intercept"));
      for (int j = 0; j < 4; j++) {
        z +=
            (features[j] - number(w.get("mean").get(j)))
                / number(w.get("scale").get(j))
                * number(w.get("coefficients").get(j));
      }
      z = number(w.get("sigmoidSlope")) * z + number(w.get("sigmoidIntercept"));
      require(Double.isFinite(z));
      probabilities.add(1.0 / (1.0 + Math.exp(-z)));
    }
    return new Report(true, start.toLocalDate().toString(), List.copyOf(probabilities));
  }
}
