package app.fivemore.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real browser-side WebSocket to embedded Tomcat, in-memory upstream. Never resolves credentials.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ato5.data=target/empty-test-feeds",
      "ato5.ask.provider=vertex-adc",
      "ato5.ask.project=demo-123",
      "ato5.ask.live.enabled=true",
      "ato5.ask.live.model=gemini-live-test"
    })
class LiveApiTest {
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final String PATH = "/v1/ask/live";
  private static final String MODEL = "gemini-live-test";
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private final LinkedBlockingQueue<JsonNode> sent = new LinkedBlockingQueue<>();
  private final LinkedBlockingQueue<JsonNode> received = new LinkedBlockingQueue<>();
  private final WebSocket cloud = mock(WebSocket.class);
  private WebSocket.Listener provider;
  private WebSocket browser;
  @LocalServerPort int port;
  @TestBean LiveGemini gemini;

  static LiveGemini gemini() {
    var transport = mock(LiveGemini.class);
    when(transport.target())
        .thenReturn(LiveGemini.target("vertex-adc", MODEL, "demo-123", "us-central1"));
    return transport;
  }

  @BeforeEach
  void fakeProvider() throws IOException {
    clearInvocations(gemini);
    when(gemini.connect(any()))
        .thenAnswer(call -> {
          provider = call.getArgument(0);
          return CompletableFuture.completedFuture(cloud);
        });
    when(cloud.sendText(any(), eq(true)))
        .thenAnswer(call -> {
          sent.add(JSON.readTree(call.getArgument(0, String.class)));
          return CompletableFuture.completedFuture(cloud);
        });
  }

  @AfterEach
  void disconnect() {
    if (browser != null) browser.abort();
  }

  private String origin() {
    return "http://127.0.0.1:" + port;
  }

  private WebSocket connect(String origin) throws Exception {
    var builder = HTTP.newWebSocketBuilder();
    if (origin != null) builder.header("Origin", origin);
    return builder
        .buildAsync(
            URI.create("ws://127.0.0.1:" + port + PATH),
            new WebSocket.Listener() {
              private final StringBuilder message = new StringBuilder();

              @Override
              public CompletionStage<?> onText(WebSocket socket, CharSequence part, boolean last) {
                message.append(part);
                if (last) {
                  received.add(JSON.readTree(message.toString()));
                  message.setLength(0);
                }
                socket.request(1);
                return null;
              }
            })
        .get(5, SECONDS);
  }

  private static JsonNode next(LinkedBlockingQueue<JsonNode> queue) throws Exception {
    var message = queue.poll(5, SECONDS);
    assertNotNull(message, "Missing socket message");
    return message;
  }

  private void ready() throws Exception {
    browser = connect(origin());
    var setup = next(sent).get("setup");
    assertTrue(setup.has("inputAudioTranscription"));
    assertTrue(setup.at("/realtimeInputConfig/automaticActivityDetection/disabled").asBoolean());
    provider.onText(cloud, "{\"setup", false);
    provider.onText(cloud, "Complete\":{}}", true);
    assertTrue(next(sent).path("realtimeInput").has("activityStart"));
    assertEquals("ready", next(received).get("type").asString());
  }

  @Test
  void disabledUnlessOptedInWithCloudAndLiveModel() {
    assertFalse(new LiveApi(gemini, "local", true).status().enabled());
    assertFalse(new LiveApi(gemini, "api-key", false).status().enabled());
    assertNull(LiveGemini.target("local", MODEL, "", ""));
    assertNull(LiveGemini.target("api-key", "", "", ""));
    assertNull(LiveGemini.target("api-key", "gemini-test?key=bad", "", ""));
    assertNull(LiveGemini.target("vertex-adc", MODEL, "", "global"));
    assertNull(LiveGemini.target("vertex-adc", MODEL, "demo-123", "evil.example/"));
    var developer = LiveGemini.target("api-key", MODEL, "", "");
    assertEquals("models/" + MODEL, developer.model());
    assertEquals("generativelanguage.googleapis.com", developer.endpoint().getHost());
    assertNull(developer.endpoint().getQuery());
    assertEquals("us-central1-aiplatform.googleapis.com", gemini.target().endpoint().getHost());
    assertEquals(
        "projects/demo-123/locations/us-central1/publishers/google/models/" + MODEL,
        gemini.target().model());
  }

  @Test
  void statusAndBadOriginsNeverOpenProvider() throws Exception {
    var status =
        HTTP.send(
            HttpRequest.newBuilder(URI.create(origin() + PATH)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, status.statusCode());
    assertEquals(
        JSON.readTree("{\"enabled\":true,\"mode\":\"vertex-adc\"}"), JSON.readTree(status.body()));
    for (String bad :
        new String[] {null, "null", "https://127.0.0.1:" + port, "http://127.0.0.1:1"}) {
      var failure = assertThrows(ExecutionException.class, () -> connect(bad));
      var handshake = assertInstanceOf(WebSocketHandshakeException.class, failure.getCause());
      assertEquals(403, handshake.getResponse().statusCode());
    }
    verify(gemini, never()).connect(any());
  }

  @Test
  void sendsPcmBeforeFinishAndOnlyForwardsInputTranscription() throws Exception {
    ready();
    browser.sendBinary(ByteBuffer.wrap(new byte[] {0, 1, 2, 3}), true).get(5, SECONDS);
    var audio = next(sent).at("/realtimeInput/audio");
    assertEquals("audio/pcm;rate=16000", audio.get("mimeType").asString());
    assertEquals("AAECAw==", audio.get("data").asString());
    var part =
        """
        {"serverContent":{"inputTranscription":{"text":"Arrive"},
          "outputTranscription":{"text":"wrong"},"modelTurn":{"parts":[{"text":"wrong"}]}}}
        """
            .getBytes(StandardCharsets.UTF_8);
    provider.onBinary(cloud, ByteBuffer.wrap(part, 0, 5), false);
    provider.onBinary(cloud, ByteBuffer.wrap(part, 5, part.length - 5), true);
    assertEquals(JSON.readTree("{\"type\":\"partial\",\"text\":\"Arrive\"}"), next(received));
    browser.sendText("{\"type\":\"finish\"}", true).get(5, SECONDS);
    assertTrue(next(sent).path("realtimeInput").has("activityEnd"));
    provider.onText(
        cloud,
        """
        {"serverContent":{"inputTranscription":{"text":" by 9:00?","finished":true},
          "modelTurn":{"parts":[{"inlineData":{"data":"wrong"}}]}}}
        """,
        true);
    assertEquals(
        JSON.readTree("{\"type\":\"transcript\",\"text\":\"Arrive by 9:00?\"}"), next(received));
    verify(cloud, timeout(3000)).abort();
  }

  @Test
  void oddPcmFrameIsNeverForwarded() throws Exception {
    ready();
    browser.sendBinary(ByteBuffer.wrap(new byte[] {1}), true).get(5, SECONDS);
    assertEquals("error", next(received).path("type").asString());
    verify(cloud, timeout(3000)).abort();
    assertTrue(sent.isEmpty());
  }

  @Test
  void disconnectCancelsInFlightTurn() throws Exception {
    ready();
    browser.sendClose(1000, "").get(5, SECONDS);
    verify(cloud, timeout(3000)).abort();
    assertTrue(sent.isEmpty());
  }

  @Test
  void neverLeaksProviderFailureDetails() throws Exception {
    ready();
    provider.onError(cloud, new IOException("sensitive provider text"));
    var error = next(received);
    assertEquals("error", error.get("type").asString());
    assertFalse(error.toString().contains("sensitive"));
  }
}
