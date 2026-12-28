package app.fivemore.service;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Server-only Gemini Live transport. The endpoint is never chosen by a browser or by a model. */
@Component
final class LiveGemini {
  record Target(URI endpoint, String model) {
    Map<String, Object> setup() {
      // Native audio models require an output modality. Only inputTranscription goes to the UI.
      return Map.of(
          "setup",
          Map.of(
              "model", model,
              "generationConfig", Map.of("responseModalities", List.of("AUDIO")),
              "inputAudioTranscription", Map.of(),
              "realtimeInputConfig", Map.of("automaticActivityDetection", Map.of("disabled", true)),
              "systemInstruction",
                  Map.of("parts", List.of(Map.of("text", "Never answer. Say only OK.")))));
    }
  }

  private final Target target;
  private final GeminiModel.Credentials credentials;
  private final HttpClient client;

  LiveGemini(
      @Value("${ato5.ask.provider}") String provider,
      @Value("${ato5.ask.live.enabled:false}") boolean enabled,
      @Value("${ato5.ask.live.model:}") String model,
      @Value("${ato5.ask.project}") String project,
      @Value("${ato5.ask.live.location}") String location) {
    target = enabled ? target(provider, model, project, location) : null;
    credentials =
        target == null
            ? null
            : provider.equals("api-key")
                ? GeminiModel.apiKey(System.getenv("GEMINI_API_KEY"))
                : new GeminiModel.Adc();
    client =
        target == null
            ? null
            : HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
  }

  Target target() {
    return target;
  }

  static Target target(String provider, String model, String project, String location) {
    if (!model.matches("gemini-[a-z0-9][a-z0-9.-]{0,90}")) return null;
    if (provider.equals("api-key"))
      return new Target(
          URI.create(
              "wss://generativelanguage.googleapis.com/ws/"
                  + "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"),
          "models/" + model);
    if (!provider.equals("vertex-adc")
        || !project.matches("[a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]{6,20}")
        || !location.matches("global|[a-z]+-[a-z]+[0-9]+")) return null;
    String prefix = location.equals("global") ? "" : location + "-";
    return new Target(
        URI.create(
            "wss://"
                + prefix
                + "aiplatform.googleapis.com/ws/"
                + "google.cloud.aiplatform.v1.LlmBidiService/BidiGenerateContent"),
        "projects/" + project + "/locations/" + location + "/publishers/google/models/" + model);
  }

  CompletableFuture<WebSocket> connect(WebSocket.Listener listener) throws IOException {
    if (target == null) throw new IOException("Voice disabled");
    var socket = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(7));
    // Request ADC metadata for the HTTPS handshake. No credentials in URLs, setup or status.
    var handshake =
        URI.create("https://" + target.endpoint().getAuthority() + target.endpoint().getPath());
    credentials
        .headers(handshake)
        .forEach((key, values) -> values.forEach(v -> socket.header(key, v)));
    return socket.buildAsync(target.endpoint(), listener);
  }

  @PreDestroy
  void close() {
    if (client != null) client.shutdownNow();
  }
}
