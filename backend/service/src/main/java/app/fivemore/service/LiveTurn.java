package app.fivemore.service;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Semaphore;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** One push-to-talk question. A single worker serializes both sockets' events and writes. */
final class LiveTurn extends Endpoint implements WebSocket.Listener {
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .build();
  private static final int MAX_AUDIO = 30 * 16_000 * 2;
  private static final int MAX_MESSAGE = 262_144;
  private static final String UNAVAILABLE = "Voice unavailable. Type your question instead.";

  private sealed interface Event {}

  private record Audio(byte[] bytes) implements Event {}

  private record Control(String text) implements Event {}

  private record Provider(String json) implements Event {}

  private record Disconnected() implements Event {}

  private final LiveGemini gemini;
  private final Semaphore slots;
  private final ArrayBlockingQueue<Event> inbox = new ArrayBlockingQueue<>(64);
  private final StringBuilder text = new StringBuilder();
  private final ByteArrayOutputStream binary = new ByteArrayOutputStream();
  private Thread worker;
  private Session browser;
  private WebSocket cloud;
  private boolean ready;
  private boolean finishing;
  private int bytes;
  private int chunks;
  private final StringBuilder transcript = new StringBuilder();

  LiveTurn(LiveGemini gemini, Semaphore slots) {
    this.gemini = gemini;
    this.slots = slots;
  }

  @Override
  public void onOpen(Session session, EndpointConfig config) {
    browser = session;
    session.setMaxBinaryMessageBufferSize(8192);
    session.setMaxTextMessageBufferSize(128);
    session.setMaxIdleTimeout(45_000);
    worker = Thread.ofVirtual().unstarted(this::run);
    session.addMessageHandler(
        ByteBuffer.class,
        buffer -> {
          var pcm = new byte[buffer.remaining()];
          buffer.get(pcm);
          offer(new Audio(pcm));
        });
    session.addMessageHandler(String.class, raw -> offer(new Control(raw)));
    worker.start();
  }

  @Override
  public void onClose(Session session, CloseReason reason) {
    worker.interrupt();
  }

  @Override
  public void onError(Session session, Throwable failure) {
    worker.interrupt();
  }

  private void offer(Event event) {
    if (!inbox.offer(event)) worker.interrupt();
  }

  private void run() {
    boolean acquired = slots.tryAcquire();
    try {
      if (!acquired) {
        error("Voice is busy. Please try again.");
        return;
      }
      long deadline = System.nanoTime() + SECONDS.toNanos(45);
      var connection = gemini.connect(this);
      try {
        cloud = connection.get(8, SECONDS);
      } finally {
        if (cloud == null && !connection.cancel(true)) connection.thenAccept(WebSocket::abort);
      }
      send(gemini.target().setup());
      while (true) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new IOException();
        switch (inbox.poll(remaining, NANOSECONDS)) {
          case null -> throw new IOException();
          case Disconnected() -> throw new IOException();
          case Audio(var pcm) -> audio(pcm);
          case Control(var message) -> finish(message);
          case Provider(var json) -> {
            if (receive(json)) return;
            cloud.request(1);
          }
        }
      }
    } catch (Exception unavailable) {
      // A provider exception can contain authentication details, input text or audio. Never echo
      // it.
      error(UNAVAILABLE);
    } finally {
      if (cloud != null) cloud.abort();
      if (acquired) slots.release();
      try {
        browser.close();
      } catch (IOException ignored) {
        // Already disconnected.
      }
    }
  }

  private void audio(byte[] pcm) throws Exception {
    if (!ready
        || finishing
        || pcm.length == 0
        || pcm.length > 8192
        || pcm.length % 2 != 0
        || (bytes += pcm.length) > MAX_AUDIO
        || ++chunks > 3000) throw new IOException();
    send(
        Map.of(
            "realtimeInput",
            Map.of(
                "audio",
                Map.of(
                    "mimeType",
                    "audio/pcm;rate=16000",
                    "data",
                    Base64.getEncoder().encodeToString(pcm)))));
  }

  private void finish(String message) throws Exception {
    var command = JSON.readTree(message);
    if (!ready
        || finishing
        || bytes == 0
        || command.size() != 1
        || !"finish".equals(command.path("type").asString(""))) throw new IOException();
    finishing = true;
    send(Map.of("realtimeInput", Map.of("activityEnd", Map.of())));
  }

  private boolean receive(String raw) throws Exception {
    var message = JSON.readTree(raw);
    if (message.has("error") || message.has("goAway")) throw new IOException();
    if (message.has("setupComplete")) {
      if (ready || !message.get("setupComplete").isObject()) throw new IOException();
      send(Map.of("realtimeInput", Map.of("activityStart", Map.of())));
      ready = true;
      notifyBrowser(Map.of("type", "ready"));
      return false;
    }
    var content = message.path("serverContent");
    if (!ready || content.path("interrupted").asBoolean(false)) throw new IOException();
    // Deliberately ignore modelTurn, outputTranscription, tool calls and every other model field.
    var input = content.path("inputTranscription");
    var delta = input.path("text");
    if (delta.isString()) {
      transcript.append(delta.asString());
      if (transcript.length() > 320) {
        error("Please ask a shorter question (320 characters maximum).");
        return true;
      }
    }
    if (finishing
        && (input.path("finished").asBoolean(false)
            || content.path("turnComplete").asBoolean(false))) {
      var question = transcript.toString().strip();
      if (question.isEmpty()) error("No speech detected. Try again or type your question.");
      else notifyBrowser(Map.of("type", "transcript", "text", question));
      return true;
    }
    if (delta.isString()) notifyBrowser(Map.of("type", "partial", "text", transcript.toString()));
    return false;
  }

  private void send(Map<String, ?> payload) throws Exception {
    cloud.sendText(JSON.writeValueAsString(payload), true).get(4, SECONDS);
  }

  private void notifyBrowser(Map<String, String> message) throws IOException {
    browser.getBasicRemote().sendText(JSON.writeValueAsString(message));
  }

  private void error(String message) {
    try {
      if (browser.isOpen()) notifyBrowser(Map.of("type", "error", "message", message));
    } catch (IOException | IllegalStateException ignored) {
      // Browser disconnected during the send.
    }
  }

  // The provider can send UTF-8 JSON as binary or text, split across listener invocations. Request
  // the next complete message only once the worker has consumed the current one.
  @Override
  public CompletionStage<?> onText(WebSocket socket, CharSequence part, boolean last) {
    if (text.length() + part.length() > MAX_MESSAGE) offer(new Disconnected());
    else if (!last) {
      text.append(part);
      socket.request(1);
    } else {
      offer(new Provider(text.append(part).toString()));
      text.setLength(0);
    }
    return null;
  }

  @Override
  public CompletionStage<?> onBinary(WebSocket socket, ByteBuffer part, boolean last) {
    if (binary.size() + part.remaining() > MAX_MESSAGE) {
      offer(new Disconnected());
      return null;
    }
    var data = new byte[part.remaining()];
    part.get(data);
    binary.writeBytes(data);
    if (last) {
      offer(new Provider(binary.toString(StandardCharsets.UTF_8)));
      binary.reset();
    } else socket.request(1);
    return null;
  }

  @Override
  public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
    offer(new Disconnected());
    return null;
  }

  @Override
  public void onError(WebSocket socket, Throwable failure) {
    offer(new Disconnected());
  }
}
