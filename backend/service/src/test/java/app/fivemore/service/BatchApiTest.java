package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.postgresql.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "ato5.batch", matches = "true")
class BatchApiTest {
  @Test
  void authenticatedSubmissionIsBoundedAndIdempotent() throws Exception {
    try (var db = new PostgreSQLContainer("postgres:17-alpine")) {
      db.start();
      var store = new SnapshotStore(db.getJdbcUrl(), db.getUsername(), db.getPassword()).batches();
      var work = new BatchWork(Path.of(System.getProperty("ato5.input", "../../.local-data")));
      var token = UUID.randomUUID().toString();
      var client = MockMvcBuilders.standaloneSetup(new BatchApi(token, store, work)).build();
      String path = "/v1/runs", body = "{\"workload\":\"nyc-week-v1\"}";
      var submit =
          post(path)
              .contentType("application/json")
              .content(body)
              .header("Idempotency-Key", "pilot")
              .header("Authorization", "Bearer " + token);
      var first = client.perform(submit).andReturn().getResponse();
      assertEquals(202, first.getStatus());
      var location = first.getHeader("Location");
      assertNotNull(location);
      assertEquals(
          location, client.perform(submit).andReturn().getResponse().getHeader("Location"));
      assertEquals(10, store.pending().size());
      var read =
          client
              .perform(get(location).header("Authorization", "Bearer " + token))
              .andReturn()
              .getResponse();
      assertEquals(200, read.getStatus());
      assertTrue(read.getContentAsString().contains("QUEUED"));
      assertEquals(403, client.perform(get(location)).andReturn().getResponse().getStatus());
      for (int i = 1; i < 8; i++) store.submit("local", "more" + i, work.digest(), work.keys());
      assertThrows(
          BatchStore.Full.class, () -> store.submit("local", "full", work.digest(), work.keys()));
      assertEquals(
          location, client.perform(submit).andReturn().getResponse().getHeader("Location"));
    }
  }
}
