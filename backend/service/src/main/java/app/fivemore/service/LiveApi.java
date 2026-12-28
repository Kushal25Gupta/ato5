package app.fivemore.service;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Discover voice without opening a provider connection. Only same-origin upgrades can start one.
 */
@RestController
@RequestMapping("/v1/ask/live")
final class LiveApi {
  record Status(boolean enabled, String mode) {}

  private final LiveGemini gemini;
  private final Status status;
  private final Semaphore slots = new Semaphore(2);

  LiveApi(
      LiveGemini gemini,
      @Value("${ato5.ask.provider}") String provider,
      @Value("${ato5.ask.live.enabled:false}") boolean enabled) {
    this.gemini = gemini;
    status = new Status(enabled && !provider.equals("local") && gemini.target() != null, provider);
  }

  Status status() {
    return status;
  }

  @GetMapping
  Status handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
    // An ordinary HTTP client can also send Upgrade: h2c; only WebSocket is a voice turn.
    if (!"websocket".equalsIgnoreCase(request.getHeader("Upgrade"))) return status();
    upgrade(request, response);
    return null;
  }

  private void upgrade(HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    if (!status.enabled()) {
      response.setStatus(404);
      return;
    }
    // Compare against the actual HTTP authority, never an arbitrary forwarding header. Reject
    // missing, duplicate or opaque Origin values. No browser-provided model, tokens or parameters.
    var origin = request.getScheme() + "://" + request.getHeader("Host");
    if (!"GET".equals(request.getMethod())
        || !"websocket".equalsIgnoreCase(request.getHeader("Upgrade"))
        || request.getQueryString() != null
        || !Collections.list(request.getHeaders("Origin")).equals(List.of(origin))) {
      response.setStatus(403);
      return;
    }
    var container = request.getServletContext().getAttribute(ServerContainer.class.getName());
    if (!(container instanceof ServerContainer sockets)) {
      response.setStatus(503);
      return;
    }
    var factory =
        new ServerEndpointConfig.Configurator() {
          @Override
          public <T> T getEndpointInstance(Class<T> type) {
            return type.cast(new LiveTurn(gemini, slots));
          }
        };
    var endpoint =
        ServerEndpointConfig.Builder.create(LiveTurn.class, "/v1/ask/live")
            .configurator(factory)
            .build();
    try {
      sockets.upgradeHttpToWebSocket(request, response, endpoint, Map.of());
    } catch (DeploymentException unavailable) {
      response.setStatus(503);
    }
  }
}
