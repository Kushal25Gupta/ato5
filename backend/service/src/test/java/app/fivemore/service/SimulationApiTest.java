package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    properties = {"ato5.data=target/empty-test-feeds", "ato5.ask.provider=local"})
class SimulationApiTest {
  @LocalServerPort int port;
  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  private JsonNode call(String path, String body, int status) throws Exception {
    var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/" + path));
    if (body != null)
      r.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
    var response = CLIENT.send(r.build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(status, response.statusCode(), response.body());
    return JsonMapper.shared().readTree(response.body());
  }

  private JsonNode simulate(String fields, int status) throws Exception {
    return call(
        "simulations",
        "{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\"" + fields + "}",
        status);
  }

  @Test
  void offlineCatalogueAndSearch() throws Exception {
    assertEquals("demo", call("cities", null, 200).get(0).get("id").asString());
    assertEquals(1, call("stops?city=demo&q=maple", null, 200).size());
    call("stops?city=unknown", null, 404);
    call("stops?city=nyc", null, 503);
    call("replay", null, 404);
    call("runs", "{\"workload\":\"nyc-week-v1\"}", 403);
    call("runs/00000000-0000-0000-0000-000000000001", null, 403);
  }

  @Test
  void askOnlyAcceptsPublicRouteContextAndNeverBrowserCredentials() throws Exception {
    assertEquals("local", call("ask", null, 200).get("provider").asString());
    String fields =
        "\"question\":\"Arrive by"
            + " 9:00\",\"route\":{\"city\":\"demo\",\"origin\":\"A\",\"destination\":\"D\"}";
    var response = call("ask", "{" + fields + "}", 200);
    assertEquals(5, response.get("index").asInt());
    assertEquals("local", response.get("source").asString());
    call("ask", "{" + fields + ",\"apiKey\":\"unsupported\"}", 400);
    call("ask", "{" + fields + ",\"provider\":\"vertex-adc\"}", 400);
    call("ask", "{}", 400);
  }

  @Test
  void fixtureHasCorrectWitnessAndComparison() throws Exception {
    var r = simulate(",\"deadline\":\"2030-01-15T09:00:00Z\"", 200);
    assertEquals(12, r.get("samples").size());
    assertEquals(6, r.get("cliff").get("index").asInt());
    assertEquals(1260, r.get("cliff").get("penaltySeconds").asInt());
    assertEquals(5, r.get("selected").get("freeMinutes").asInt());
    assertEquals(0, r.get("selected").get("taxSeconds").asInt());
    assertEquals(480, r.get("selected").get("marginSeconds").asInt());
    assertEquals("G2", r.get("samples").get(6).get("legs").get(1).get("trip").asString());
    assertTrue(r.get("samples").get(10).get("taxSeconds").isNull());
  }

  @Test
  void longerTransferMovesCliff() throws Exception {
    var r = simulate(",\"transferSeconds\":240,\"baseline\":1", 200);
    assertEquals(1, r.get("cliff").get("index").asInt());
    assertEquals("2030-01-15T09:13:00Z", r.get("selected").get("arrival").asString());
  }

  @Test
  void noServiceIsNotFree() throws Exception {
    var r = simulate(",\"accessSeconds\":3600", 200);
    assertTrue(r.get("cliff").isNull());
    assertTrue(r.get("selected").get("arrival").isNull());
    assertEquals(0, r.get("fiveMinutes").get("comparable").asInt());
  }

  @Test
  void invalidInputsAreBounded() throws Exception {
    for (String fields :
        new String[] {
          ",\"baseline\":12",
          ",\"minutes\":0",
          ",\"minutes\":181",
          ",\"accessSeconds\":-1",
          ",\"start\":\"2030-01-15T08:00:00\"",
          ",\"start\":\"2030-01-15T08:00:00+02:00\"",
          ",\"start\":\"2030-01-16T08:00:00Z\""
        }) {
      assertTrue(!simulate(fields, 422).get("requestId").asString().isBlank());
    }
    call("simulations", "{", 400);
    call("simulations", "{}", 400);
    call("simulations", "{\"city\":\"demo\",\"origin\":\"D\",\"destination\":\"A\"}", 404);
  }
}
