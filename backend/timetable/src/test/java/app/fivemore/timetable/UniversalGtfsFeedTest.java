package app.fivemore.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.fivemore.engine.Timetable.Stop;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UniversalGtfsFeedTest {
  @TempDir Path tempDir;

  @Test
  void geoDistanceAndWalkSecondsAreBounded() {
    double meters = Geo.haversineMeters(20.2593, 76.3724, 20.2638, 76.3724);
    assertTrue(meters > 480 && meters < 520, "expected ~500 m, got " + meters);
    int walk = Geo.walkSeconds(meters);
    assertTrue(walk >= 420 && walk <= 520, "expected ~463 s walk, got " + walk);
    assertEquals(60, Geo.walkSeconds(0));
    assertEquals(3600, Geo.walkSeconds(50_000));
  }

  @Test
  void loadsAnyTimezoneGtfsBuildsSpatialTransfersAndFindsCliff() throws IOException {
    Path zip = tempDir.resolve("fairview-sample.zip");
    try (var zos = new ZipOutputStream(Files.newOutputStream(zip))) {
      entry(
          zos,
          "agency.txt",
          "agency_id,agency_name,agency_url,agency_timezone\n"
              + "G1,Fairview Transit,https://example.invalid,Asia/Kolkata\n");
      entry(
          zos,
          "calendar.txt",
          "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
              + "WK,1,1,1,1,1,0,0,20270104,20270131\n");
      // S2 and S2B are ~150m apart so spatial transfer builder connects them automatically.
      entry(
          zos,
          "stops.txt",
          "stop_id,stop_name,stop_lat,stop_lon\n"
              + "S1,North Gate,20.2260,76.4010\n"
              + "S2,Central Rapid,20.2810,76.3920\n"
              + "S2B,Central Metro,20.2820,76.3930\n"
              + "S3,City Library,20.2950,76.3890\n");
      entry(
          zos,
          "trips.txt",
          "route_id,service_id,trip_id\n"
              + "R1,WK,T1\n"
              + "R1,WK,T2\n"
              + "R2,WK,M1\n"
              + "R2,WK,M2\n");
      entry(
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

    var feed = UniversalGtfsFeed.load("imp-cyber", "Fairview Demo", zip, null);
    assertEquals("Asia/Kolkata", feed.zone().getId());
    assertEquals(LocalDate.of(2027, 1, 5), feed.date());
    assertEquals(4, feed.stopPoints().size());

    var nearOrigin = feed.nearest(20.2265, 76.4012, 2, 5_000);
    assertFalse(nearOrigin.isEmpty());
    assertEquals("S1", nearOrigin.getFirst().id());

    var start = feed.date().atTime(7, 0).atZone(feed.zone()).toInstant();
    var profile =
        feed.profile(
            new Stop("S1"),
            new Stop("S3"),
            start,
            start.plusSeconds(6 * 3600),
            30,
            300,
            120);
    var cliff = profile.worstCliff().orElseThrow();
    // Leaving 07:05 catches T1 (07:10) -> M1 (07:32 -> 07:45); leaving 07:06 misses T1 and hits M2 (+33 min).
    assertEquals(33 * 60, cliff.penalty().toSeconds());
  }

  private static void entry(ZipOutputStream zos, String name, String text) throws IOException {
    zos.putNextEntry(new ZipEntry(name));
    zos.write(text.getBytes(StandardCharsets.UTF_8));
    zos.closeEntry();
  }
}
