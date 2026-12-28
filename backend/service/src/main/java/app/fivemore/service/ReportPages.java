package app.fivemore.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Serve read-only snapshots in one response, including through authenticated preview proxies. */
@RestController
final class ReportPages {
  private static final String HTML = "text/html;charset=UTF-8";

  @GetMapping(value = "/forecast.html", produces = HTML)
  ResponseEntity<String> forecast() throws IOException {
    return page("forecast.html", "evaluation.json");
  }

  @GetMapping(value = "/ops.html", produces = HTML)
  ResponseEntity<String> operations() throws IOException {
    return page("ops.html", "benchmark.json");
  }

  private static ResponseEntity<String> page(String template, String snapshot) throws IOException {
    String source =
        new ClassPathResource("static/" + template).getContentAsString(StandardCharsets.UTF_8);
    String json =
        new ClassPathResource("static/" + snapshot).getContentAsString(StandardCharsets.UTF_8);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(embed(source, json));
  }

  static String embed(String source, String json) {
    // Even non-executable script elements terminate at a literal closing script tag.
    var mapper = JsonMapper.shared();
    String data = mapper.writeValueAsString(mapper.readTree(json)).replace("<", "\\u003c");
    return source.replace("REPORT_SNAPSHOT_JSON", data);
  }
}
