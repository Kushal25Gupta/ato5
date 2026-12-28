package app.fivemore.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

class BatchWorkTest {
  @Test
  void noEmptyPlanWhenSnapshotsMissing(@TempDir Path dir) {
    assertThrows(IOException.class, () -> new BatchWork(dir));
  }

  @Test
  @EnabledIfSystemProperty(named = "ato5.frozenNyc", matches = ".+")
  void frozenWeekRegression() throws Exception {
    var work = new BatchWork(Path.of(System.getProperty("ato5.frozenNyc")));
    assertEquals("409e999f64006731a17a691228def7410e569ed415bb16b93093a076ad06672b", work.digest());
    assertEquals(10, work.keys().size());
    assertThrows(IllegalArgumentException.class, () -> work.compute("2027-01-09:LI:171"));
    for (int i = 0; i < 10; i++) {
      String key = "2027-01-0" + (4 + i / 2) + (i % 2 == 0 ? ":LI:102" : ":LI:171");
      assertEquals(key, work.keys().get(i));
      var result = work.compute(key);
      assertEquals(240, result.solved());
      assertEquals(0, result.unresolved());
      assertEquals(230, result.comparable());
      assertEquals(i % 2 == 0 ? 30 : 173, result.free());
      if (key.equals("2027-01-06:LI:171")) {
        assertEquals(
            "c159e6528c20bbcaf834a20894061a0b579b8d99c3cd310d7a02d57b4d926e77", result.digest());
      }
    }
    var full = BatchWork.longIslandWeek(Path.of(System.getProperty("ato5.frozenNyc")));
    assertEquals(864, full.keys().size());
    assertEquals(
        "c159e6528c20bbcaf834a20894061a0b579b8d99c3cd310d7a02d57b4d926e77",
        full.compute("2027-01-06:LI:171").digest());
  }
}
