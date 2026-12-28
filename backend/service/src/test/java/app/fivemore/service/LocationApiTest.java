package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ato5.data=target/empty-test-feeds")
class LocationApiTest {
  @LocalServerPort int port;
  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  @Test
  void importGtfsThenSnapCoordinatesRunButterflyAndDelete() throws Exception {
    byte[] zip = sampleFairviewGtfs();
    String boundary = "----ato5TestBoundary";
    var body = new ByteArrayOutputStream();
    body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
    body.write("Content-Disposition: form-data; name=\"name\"\r\n\r\nFairview Metro Test\r\n".getBytes(StandardCharsets.UTF_8));
    body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
    body.write(
        "Content-Disposition: form-data; name=\"file\"; filename=\"fairview.zip\"\r\nContent-Type: application/zip\r\n\r\n"
            .getBytes(StandardCharsets.UTF_8));
    body.write(zip);
    body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

    var upload =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/cities/import"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(201, upload.statusCode(), upload.body());
    JsonNode city = JsonMapper.shared().readTree(upload.body());
    String cityId = city.get("id").asString();
    assertTrue(cityId.startsWith("imp-fairview"));
    assertEquals("Asia/Kolkata", city.get("zone").asString());
    assertTrue(city.get("imported").asBoolean());
    assertTrue(city.get("supportsCoords").asBoolean());

    // Nearest stop lookup returns S1 with walking distance.
    var nearRes =
        CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create(
                        "http://127.0.0.1:"
                            + port
                            + "/v1/stops/nearest?city="
                            + cityId
                            + "&lat=20.2265&lon=76.4012&limit=2"))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, nearRes.statusCode(), nearRes.body());
    JsonNode near = JsonMapper.shared().readTree(nearRes.body());
    assertEquals("S1", near.get(0).get("id").asString());
    assertTrue(near.get(0).get("walkSeconds").asInt() >= 60);

    // Coordinate-only simulation snaps origin & destination and computes walk times + cliff.
    String simBody =
        """
        {
          "city": "%s",
          "originLat": 20.2265,
          "originLon": 76.4012,
          "originLabel": "North Gate Home",
          "destinationLat": 20.2952,
          "destinationLon": 76.3891,
          "destinationLabel": "City Library",
          "minutes": 30
        }
        """
            .formatted(cityId);
    var simRes =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/simulations"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(simBody))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, simRes.statusCode(), simRes.body());
    JsonNode receipt = JsonMapper.shared().readTree(simRes.body());
    assertEquals("S1", receipt.get("origin").asString());
    assertEquals("S3", receipt.get("destination").asString());
    assertNotNull(receipt.get("cliff"));
    assertEquals(33 * 60, receipt.get("cliff").get("penaltySeconds").asInt());
    assertEquals("North Gate Home", receipt.get("resolvedLocation").get("originLabel").asString());

    // Butterfly discover also works automatically on imported cities.
    var bfRes =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/butterfly/discover"))
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "{\"city\":\""
                            + cityId
                            + "\",\"origin\":\"S1\",\"destination\":\"S3\",\"minutes\":30}"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, bfRes.statusCode(), bfRes.body());

    // Cleanup removes imported city.
    var del =
        CLIENT.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/v1/cities/imported/" + cityId))
                .DELETE()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(204, del.statusCode());
  }

  @Test
  void customScheduleWorksForAnyCityWithCoordinatesAndTwoLegs() throws Exception {
    String payload =
        """
        {
          "cityName": "Fairview",
          "zone": "Asia/Kolkata",
          "date": "2027-01-06",
          "originLabel": "Market Square",
          "originLat": 20.2660,
          "originLon": 76.3800,
          "pickupLat": 20.2690,
          "pickupLon": 76.3810,
          "destinationLabel": "City Park",
          "destinationLat": 20.2590,
          "destinationLon": 76.3720,
          "startTime": "07:00",
          "minutes": 60,
          "egressSeconds": 180,
          "transferSeconds": 180,
          "serviceName": "Shuttle",
          "departures": ["07:15", "07:40", "08:05"],
          "rideMinutes": 15,
          "hubName": "Central Station",
          "leg2ServiceName": "Metro",
          "leg2Departures": ["07:35", "08:05", "08:35"],
          "leg2RideMinutes": 20
        }
        """;
    var res =
        CLIENT.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/custom/simulate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, res.statusCode(), res.body());
    JsonNode receipt = JsonMapper.shared().readTree(res.body());
    assertEquals("custom", receipt.get("mode").asString());
    assertEquals("Asia/Kolkata", receipt.get("zone").asString());
    assertTrue(receipt.get("accessSeconds").asInt() >= 240);
    assertEquals(1800, receipt.get("cliff").get("penaltySeconds").asInt());
    assertEquals("Market Square", receipt.get("resolvedLocation").get("originLabel").asString());
    assertTrue(receipt.get("resolvedLocation").get("originDistanceMeters").asInt() > 250);
  }

  private static byte[] sampleFairviewGtfs() throws IOException {
    var out = new ByteArrayOutputStream();
    try (var zos = new ZipOutputStream(out)) {
      zipEntry(
          zos,
          "agency.txt",
          "agency_id,agency_name,agency_url,agency_timezone\n"
              + "G1,Fairview Transit,https://example.invalid,Asia/Kolkata\n");
      zipEntry(
          zos,
          "calendar.txt",
          "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
              + "WK,1,1,1,1,1,0,0,20270104,20270131\n");
      zipEntry(
          zos,
          "stops.txt",
          "stop_id,stop_name,stop_lat,stop_lon\n"
              + "S1,North Gate,20.2260,76.4010\n"
              + "S2,Central Rapid,20.2810,76.3920\n"
              + "S2B,Central Metro,20.2820,76.3930\n"
              + "S3,City Library,20.2950,76.3890\n");
      zipEntry(
          zos,
          "trips.txt",
          "route_id,service_id,trip_id\n"
              + "R1,WK,T1\nR1,WK,T2\nR2,WK,M1\nR2,WK,M2\n");
      zipEntry(
          zos,
          "stop_times.txt",
          "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
              + "T1,07:10:00,07:10:00,S1,1\n"
              + "T1,07:25:00,07:25:00,S2,2\n"
              + "T2,07:35:00,07:35:00,S1,1\n"
              + "T2,07:50:00,07:50:00,S2,2\n"
              + "M1,07:32:00,07:32:00,S2B,1\n"
              + "M1,07:45:00,07:45:00,S3,2\n"
              + "M2,08:05:00,08:05:00,S2B,1\n"
              + "M2,08:18:00,08:18:00,S3,2\n");
    }
    return out.toByteArray();
  }

  private static void zipEntry(ZipOutputStream zos, String name, String content) throws IOException {
    zos.putNextEntry(new ZipEntry(name));
    zos.write(content.getBytes(StandardCharsets.UTF_8));
    zos.closeEntry();
  }
}
