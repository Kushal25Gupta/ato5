package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ato5.data=target/empty-test-feeds")
class ButterflyApiTest {
  @LocalServerPort int port;
  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  private JsonNode post(String path, String body, int status) throws Exception {
    var req =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/" + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    var res = CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
    assertEquals(status, res.statusCode(), res.body());
    return JsonMapper.shared().readTree(res.body());
  }

  @Test
  void f15ButterflyEffectSaves42PersonMinutesAndPreservesBaseline() throws Exception {
    var before = post("simulations", "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\"}", 200);
    var res =
        post(
            "butterfly",
            "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\",\"tripId\":\"G1\",\"delaySeconds\":420}",
            200);

    assertTrue(res.get("scenarioKey").asString().startsWith("bf-"));
    assertEquals("G1", res.get("tripId").asString());
    assertTrue(res.get("tripLabel").asString().contains("8:25 AM"));
    assertTrue(res.get("tripLabel").asString().contains("Harbor Point"));
    assertEquals("X2", res.get("fromStop").asString());
    assertEquals("Central Exchange", res.get("fromStopName").asString());
    assertEquals(1260, res.get("baselineCliff").get("penaltySeconds").asInt());
    assertTrue(res.get("delayedCliff").isNull());

    var s = res.get("summary");
    assertEquals(12, s.get("possible").asInt());
    assertEquals(12, s.get("matchedFinite").asInt());
    assertEquals(6, s.get("earlier").asInt());
    assertEquals(6, s.get("later").asInt());
    assertEquals(0, s.get("equal").asInt());
    assertEquals(0, s.get("gainedService").asInt());
    assertEquals(0, s.get("lostService").asInt());
    assertEquals(0, s.get("unknown").asInt());
    assertEquals(5040, s.get("gainedSeconds").asInt());
    assertEquals(2520, s.get("lostSeconds").asInt());
    assertEquals(2520, s.get("netSavedSeconds").asInt());

    assertEquals("LATER", res.get("samples").get(0).get("outcome").asString());
    assertEquals(420, res.get("samples").get(0).get("changeSeconds").asInt());
    assertEquals("EARLIER", res.get("samples").get(6).get("outcome").asString());
    assertEquals(-840, res.get("samples").get(6).get("changeSeconds").asInt());
    assertEquals("G2", res.get("samples").get(6).get("changedTransfer").get("baselineTrip").asString());
    assertEquals("G1", res.get("samples").get(6).get("changedTransfer").get("delayedTrip").asString());

    // Distinct scenario key for different delay; baseline simulation untouched.
    var other =
        post(
            "butterfly",
            "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\",\"tripId\":\"G1\",\"delaySeconds\":300}",
            200);
    assertNotEquals(res.get("scenarioKey").asString(), other.get("scenarioKey").asString());
    var after = post("simulations", "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\"}", 200);
    assertEquals(before, after);

    // Auto-discovery surfaces F15 (G1 +7 min, +42 min net) without hardcoding.
    var discovered =
        post("butterfly/discover", "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\"}", 200);
    assertEquals("G1", discovered.get("tripId").asString());
    assertEquals(2520, discovered.get("summary").get("netSavedSeconds").asInt());
  }

  @Test
  void rejectsMissingOrInvalidButterflyInputs() throws Exception {
    post("butterfly", "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\"}", 400);
    post(
        "butterfly",
        "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\",\"tripId\":\"NOPE\",\"delaySeconds\":60}",
        404);
    post(
        "butterfly",
        "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\",\"tripId\":\"G1\",\"fromStop\":\"A\",\"delaySeconds\":60}",
        422);
    post(
        "butterfly",
        "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\",\"tripId\":\"G1\",\"delaySeconds\":-1}",
        422);
    post(
        "butterfly",
        "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\",\"tripId\":\"G1\",\"delaySeconds\":14401}",
        422);
  }
}
