package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;

import app.fivemore.service.AskApi.Input;
import app.fivemore.service.AskApi.Route;
import app.fivemore.service.AskModel.Call;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AskApiTest {
  private static final Route DEMO = new Route("demo", "A", "D", null, null, null);
  private static final Route NYC = new Route("nyc", "LI:171", "NYC:TimesSquare", null, null, null);
  private static final Call BY_NINE = new Call("latest_departure", "demo", "A", "D", "09:00", null);
  private static final Input QUESTION = new Input("Can I arrive by 9:00?", DEMO);
  private static final JsonMapper JSON = JsonMapper.shared();
  private final CityCatalog demo = new CityCatalog("target/empty-test-feeds");

  private static AskApi api(CityCatalog catalogue, AskModel model) {
    return new AskApi(
        catalogue,
        new AskTools(new SimulationApi(catalogue), new ButterflyApi(catalogue)),
        model == null ? "local" : "api-key",
        model);
  }

  @Test
  void routesWithNoCredentialsAndHonorsWalkTimesAndEndOfWindow() {
    var local = api(demo, null);
    assertEquals(5, local.ask(QUESTION).index());
    assertEquals(
        4,
        local
            .ask(new Input(QUESTION.question(), new Route("demo", "A", "D", 360, 120, 180)))
            .index());
    assertEquals(11, local.ask(new Input("By 09:13", DEMO)).index());
    assertNull(local.ask(new Input("By 8:51", DEMO)).index());
    var delay = local.ask(new Input("What if the 8:25 is 7 minutes late?", DEMO));
    assertEquals(new AskApi.Delay("G1", "X2", 420), delay.delay());
    assertTrue(delay.answer().contains("saves 42 min"));
    assertEquals(5, local.ask(new Input("Biggest cliff?", DEMO)).index());
    assertThrows(ApiErrors.Failure.class, () -> local.ask(new Input("Delay 8:59 by 9 min", DEMO)));
    assertThrows(ApiErrors.Failure.class, () -> local.ask(new Input("Arrive by 9:30 pm", DEMO)));
    assertThrows(
        ApiErrors.Failure.class,
        () -> local.ask(new Input("From Atlantis to Harbor Point by 9:00", DEMO)));
    assertThrows(ApiErrors.Failure.class, () -> local.ask(new Input("x".repeat(321), DEMO)));
  }

  @Test
  void authIsExclusiveAndCloudIsOptIn() throws Exception {
    assertNull(GeminiModel.configured("local", "bad", "", ""));
    assertThrows(
        IllegalArgumentException.class,
        () -> GeminiModel.configured("auto", "gemini-test", "", ""));
    var developer =
        new GeminiModel.Rest("api-key", "gemini-test", "", "", GeminiModel.apiKey("test-only"));
    var keyRequest = developer.request(Map.of());
    assertEquals(
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-test:generateContent",
        keyRequest.uri().toString());
    assertEquals("test-only", keyRequest.headers().firstValue("x-goog-api-key").orElseThrow());
    assertFalse(keyRequest.headers().firstValue("Authorization").isPresent());
    var fake =
        GoogleCredentials.create(
            new AccessToken("test-only", new Date(System.currentTimeMillis() + 3600000)));
    for (String region : List.of("global", "us-central1")) {
      var vertex =
          new GeminiModel.Rest(
              "vertex-adc", "gemini-test", "sample-project", region, new GeminiModel.Adc(fake));
      var req = vertex.request(Map.of());
      assertEquals(
          (region.equals("global") ? "" : region + "-") + "aiplatform.googleapis.com",
          req.uri().getHost());
      assertEquals(
          "/v1/projects/sample-project/locations/"
              + region
              + "/publishers/google/models/gemini-test:generateContent",
          req.uri().getPath());
      assertEquals("Bearer test-only", req.headers().firstValue("Authorization").orElseThrow());
      assertTrue(req.headers().firstValue("x-goog-api-key").isEmpty());
    }
    assertThrows(
        IOException.class,
        () ->
            new GeminiModel.Rest(
                    "vertex-adc", "gemini-test", "", "global", new GeminiModel.Adc(fake))
                .request(Map.of()));
    assertThrows(
        IOException.class,
        () ->
            new GeminiModel.Rest("api-key", "gemini-test", "", "", GeminiModel.apiKey(""))
                .request(Map.of()));
  }

  private static JsonNode candidate(List<?> parts) {
    return JSON.valueToTree(
        Map.of(
            "candidates",
            List.of(
                Map.of(
                    "finishReason", "STOP", "content", Map.of("role", "model", "parts", parts)))));
  }

  @Test
  void preservesCallIdAndSignatureAndOnlyAcceptsVerifiedText() {
    var rounds = new AtomicInteger();
    var provider =
        new GeminiModel(body -> {
          JsonNode request = JSON.valueToTree(body);
          if (rounds.incrementAndGet() == 1) {
            assertEquals("ANY", request.at("/toolConfig/functionCallingConfig/mode").asString());
            assertEquals(4, request.at("/tools/0/functionDeclarations").size());
            return candidate(
                List.of(
                    Map.of(
                        "thoughtSignature",
                        "opaque",
                        "functionCall",
                        Map.of(
                            "id",
                            "example",
                            "name",
                            "latest_departure",
                            "args",
                            Map.of(
                                "city",
                                "demo",
                                "origin",
                                "A",
                                "destination",
                                "D",
                                "time",
                                "09:00")))));
          }
          assertEquals("NONE", request.at("/toolConfig/functionCallingConfig/mode").asString());
          assertEquals("opaque", request.at("/contents/1/parts/0/thoughtSignature").asString());
          var result = request.at("/contents/2/parts/0/functionResponse");
          assertEquals("example", result.get("id").asString());
          String chosen = result.at("/response/verifiedExplanations/1").asString();
          return candidate(List.of(Map.of("text", chosen)));
        });
    var answer = api(demo, provider).ask(QUESTION);
    assertEquals(2, rounds.get());
    assertEquals("gemini", answer.source());
    assertTrue(answer.answer().startsWith("To arrive by 9:00 AM, leave home at 8:05 AM"));
  }

  @Test
  void rejectsWrongNumbersAndEvenSwappedOrNegatedFacts() {
    String expected = api(demo, null).ask(QUESTION).answer();
    for (String wrong :
        List.of(
            "Leave at 8:59 AM",
            expected + " Costs $99.",
            "Leave at 8:52 AM to get there by 8:05 AM",
            "Not " + expected,
            "Leave at noon")) {
      var api = api(demo, (q, route, cities) -> new AskModel.Selection(BY_NINE, options -> wrong));
      var result = api.ask(QUESTION);
      assertEquals(expected, result.answer());
      assertEquals("engine-fallback", result.source());
    }
    var unavailable =
        api(
            demo,
            (q, route, cities) -> {
              throw new IOException("upstream private data");
            });
    var failure = assertThrows(ApiErrors.Failure.class, () -> unavailable.ask(QUESTION));
    assertEquals(503, failure.status);
    assertFalse(failure.getMessage().contains("private data"));
    var failedSecond =
        api(
            demo,
            (q, route, cities) ->
                new AskModel.Selection(
                    BY_NINE,
                    o -> {
                      throw new IOException();
                    }));
    assertEquals(expected, failedSecond.ask(QUESTION).answer());
  }

  @Test
  void untrustedToolsAndInventedArgumentsNeverExecute() {
    for (var bad :
        List.of(
            new Call("other", "demo", "A", "D", "09:00", null),
            new Call("latest_departure", "demo", "A", "D", "10:00", null),
            new Call("latest_departure", "demo", "X", "D", "09:00", null))) {
      assertThrows(
          ApiErrors.Failure.class,
          () -> api(demo, (q, r, c) -> new AskModel.Selection(bad, o -> fail())).ask(QUESTION));
    }
    var call =
        Map.of(
            "functionCall",
            Map.of(
                "name",
                "biggest_cliff",
                "args",
                Map.of("city", "demo", "origin", "A", "destination", "D")));
    for (var parts :
        List.of(
            List.of(call, call),
            List.of(Map.of("text", "Just guess")),
            List.of(Map.of("functionCall", Map.of("name", "other", "args", Map.of()))),
            List.of(
                Map.of(
                    "functionCall",
                    Map.of("name", "delay_train", "args", Map.of("minutes", 1.2)))))) {
      var blocked = api(demo, new GeminiModel(body -> candidate(parts)));
      assertThrows(ApiErrors.Failure.class, () -> blocked.ask(QUESTION));
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "ato5.frozenNyc", matches = ".+")
  void fiftyQuestionsWithLocalParserAndReplayOfExpectedToolCalls() throws Exception {
    var catalog = new CityCatalog(System.getProperty("ato5.frozenNyc"));
    List<String> cases;
    try (var stream = getClass().getResourceAsStream("/ask-questions.tsv")) {
      cases = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().skip(1).toList();
    }
    assertEquals(50, cases.size());
    var local = api(catalog, null);
    for (String row : cases) {
      var f = row.split("\t");
      assertEquals(8, f.length, row);
      var question = new Input(f[0], NYC);
      var expected =
          new Call(
              f[1],
              f[2],
              f[3],
              f[4],
              f[5].equals("-") ? null : f[5],
              f[6].equals("-") ? null : Integer.valueOf(f[6]));
      var replay =
          api(catalog, (q, route, cities) -> new AskModel.Selection(expected, List::getFirst));
      if (f[1].equals("clarify")) {
        for (var subject : List.of(local, replay))
          assertEquals(
              422, assertThrows(ApiErrors.Failure.class, () -> subject.ask(question), row).status);
        continue;
      }
      assertEquals(expected, AskLanguage.interpret(f[0], NYC, catalog.cities(), null), row);
      var a = local.ask(question);
      var b = replay.ask(question);
      assertEquals(a.answer(), b.answer(), row);
      assertEquals("gemini", b.source());
      assertEquals(f[7].equals("-") ? null : Integer.valueOf(f[7]), a.index(), row);
      if (f[1].equals("delay_train"))
        assertEquals(60 * Integer.parseInt(f[6]), a.delay().delaySeconds());
      if (f[0].startsWith("What if the 8:32 is 7"))
        assertTrue(a.answer().contains("saves 93 min 30 s"));
    }
  }
}
