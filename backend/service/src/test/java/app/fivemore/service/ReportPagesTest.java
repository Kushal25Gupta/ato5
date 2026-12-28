package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ReportPagesTest {
  @Test
  void embeddedJsonCannotCloseTheDataElement() {
    String json = "{\"label\":\"</script><script>example</script> · Zürich\"}";
    String embedded = ReportPages.embed("REPORT_SNAPSHOT_JSON", json);
    assertFalse(embedded.contains("<"));
    assertEquals(JsonMapper.shared().readTree(json), JsonMapper.shared().readTree(embedded));
  }
}
