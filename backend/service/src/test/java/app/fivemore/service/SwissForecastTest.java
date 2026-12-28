package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.engine.Timetable;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Artificial coefficients only. These tests say nothing about real-world calibration. */
class SwissForecastTest {
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final List<String> DATES =
      IntStream.range(1, 21).mapToObj(i -> "2026-11-%02d".formatted(i)).toList();

  private static byte[] report(double ece, boolean gatesPass) {
    return JSON.writeValueAsBytes(
        Map.of(
            "version",
            "swiss-40-v2",
            "candidateExported",
            true,
            "calibrated",
            true,
            "days",
            DATES.stream().collect(java.util.stream.Collectors.toMap(k -> k, k -> Map.of())),
            "results",
            Map.of("on-time-logit-v1", Map.of("ece", ece, "known", 2300)),
            "gates",
            Map.of(
                "Lower pooled Brier score",
                true,
                "Lower Brier score on every test day",
                gatesPass,
                "Calibration error ≤ 5%",
                true,
                "Label coverage ≥ 95%",
                true,
                "At least one prediction ≥ 90%",
                true,
                "Late share ≤ 10% at threshold",
                true,
                "At least 20 test dates",
                true)));
  }

  private static byte[] candidate(byte[] report) {
    var p =
        Map.of(
            "version",
            "swiss-40-v2",
            "train",
            new int[30],
            "calibrate",
            new int[10],
            "test",
            DATES,
            "access",
            600,
            "egress",
            300,
            "snooze",
            300,
            "budget",
            2700,
            "start",
            25200,
            "samples",
            115);
    var w =
        Map.of(
            "features",
            List.of("slackMinutes", "waitMinutes", "feasibleTrains", "minutesSinceSeven"),
            "mean",
            List.of(1, 2, 0, 5),
            "scale",
            List.of(2, 3, 1, 10),
            "coefficients",
            List.of(2, -1, 1, 0.5),
            "intercept",
            0.25,
            "sigmoidSlope",
            0.6,
            "sigmoidIntercept",
            -0.8);
    return JSON.writeValueAsBytes(
        Map.of(
            "model",
            "on-time-logit-v1",
            "protocol",
            p,
            "weights",
            w,
            "evaluationSha256",
            SwissForecast.digest(report)));
  }

  @Test
  void noScoresWithoutOperatorApprovalAndPassingEvaluation() {
    assertFalse(new SwissForecast(null, "", "").get().enabled());
    for (byte[] r : List.of(report(0.05, true), report(0.04, false))) {
      byte[] c = candidate(r);
      assertThrows(
          IllegalArgumentException.class,
          () -> SwissForecast.validate(c, r, SwissForecast.digest(c)));
    }
    byte[] r = report(0.04, true), c = candidate(r);
    assertThrows(IllegalArgumentException.class, () -> SwissForecast.validate(c, r, "unapproved"));
    assertThrows(
        IllegalArgumentException.class,
        () -> SwissForecast.validate(c, report(0.03, true), SwissForecast.digest(c)));
  }

  @Test
  void reproducesStandardizationAndSigmoidOnAll115DirectRailStarts() {
    byte[] r = report(0.04, true), c = candidate(r);
    var w = SwissForecast.validate(c, r, SwissForecast.digest(c));
    var start = OffsetDateTime.parse("2027-01-06T07:00:00+01:00");
    var rides = new ArrayList<Timetable.Connection>();
    for (int t = 20; t <= 140; t += 10)
      rides.add(
          new Timetable.Connection(
              "train" + t,
              new Timetable.Stop("6000"),
              new Timetable.Stop("3000"),
              start.plusMinutes(t).toInstant(),
              start.plusMinutes(t + 20).toInstant(),
              true,
              true));
    var scores = SwissForecast.score(w, new Timetable(rides, List.of()), start);
    assertTrue(scores.enabled());
    assertEquals(115, scores.probabilities().size());
    for (int i = 0; i < 115; i++) {
      double wait = Math.floorMod(5 - i, 10);
      double score = 0.25 + (4 - wait) - (wait - 2) / 3 + (wait <= 5 ? 1 : 0) + i / 20.0;
      assertEquals(1 / (1 + Math.exp(-(0.6 * score - 0.8))), scores.probabilities().get(i), 1e-12);
    }
    assertFalse(SwissForecast.score(w, new Timetable(List.of(), List.of()), start).enabled());
  }
}
