package app.fivemore.timetable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.fivemore.engine.EarliestArrivalRouter.Journey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleFeedTest {
  private static final LocalDate DAY = LocalDate.of(2027, 1, 6);
  @TempDir Path dir;

  private static void entry(ZipOutputStream zip, String name, String data) throws IOException {
    zip.putNextEntry(new ZipEntry(name + ".txt"));
    zip.write(data.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  private Path archive(String stops, String rows, String frequency) throws IOException {
    var path = dir.resolve("sample.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
      entry(zip, "agency", "\uFEFFagency_timezone\r\nAmerica/New_York\r\n");
      entry(
          zip,
          "calendar",
          "service_id,tuesday,wednesday,start_date,end_date\n"
              + "removed,0,1,20270101,20270107\n"
              + "old,1,0,20270101,20270107\n");
      entry(
          zip,
          "calendar_dates",
          "service_id,date,exception_type\nremoved,20270106,2\nadded,20270106,1\n");
      entry(zip, "stops", "stop_id,stop_name\n" + stops);
      entry(zip, "trips", "trip_id,service_id,route_id\nx,added,L\ny,removed,L\nz,old,L\n");
      entry(
          zip,
          "stop_times",
          "trip_id,stop_id,stop_sequence,arrival_time,departure_time,pickup_type,drop_off_type\n"
              + rows);
      if (frequency != null)
        entry(zip, "frequencies", "trip_id,exact_times\nx," + frequency + "\n");
    }
    return path;
  }

  private static final String STOPS = "a,\"North, \"\"A\"\"\"\nb,South\n";
  private static final String ROWS =
      "x,b,2,08:05:00,08:05:00,0,1\n"
          + "x,a,1,08:00:00,08:00:00,1,0\n"
          + "y,a,1,07:00:00,07:00:00,,\n"
          + "y,b,2,07:10:00,07:10:00,,\n"
          + "z,a,1,31:10:00,31:10:00,,\n"
          + "z,b,2,31:20:00,31:20:00,,\n";

  @Test
  void handlesExceptionsQuotedCsvServiceDayAndRestrictions() throws IOException {
    var f = ScheduleFeed.read(archive(STOPS, ROWS, null), "demo", DAY, Set.of());
    assertEquals("North, \"A\"", f.names().get("a"));
    assertEquals(2, f.rides().size());
    var overnight = f.rides().getFirst();
    assertEquals(Instant.parse("2027-01-06T12:10:00Z"), overnight.departure());
    assertEquals("demo:2027-01-05:z", overnight.tripId());
    assertEquals("demo:a", overnight.from().id());
    var day = f.rides().getLast();
    assertEquals("demo:2027-01-06:x", day.tripId());
    assertTrue(!day.pickupAllowed() && !day.dropOffAllowed());
    assertEquals(64, f.digest().length());
  }

  @Test
  void rejectsInexactFrequencyF08() throws IOException {
    var file = archive(STOPS, ROWS, "0");
    var ex = assertThrows(IOException.class, () -> ScheduleFeed.read(file, "demo", DAY, Set.of()));
    assertTrue(ex.getMessage().contains("Frequency"));
  }

  @Test
  void rejectsBrokenStopsCalendarsAndBadSequences() throws IOException {
    for (String rows :
        List.of(
            ROWS.replace("x,b,2", "x,c,2"),
            ROWS.replace("x,b,2", "x,b,1"),
            ROWS.replace("08:05:00", "07:59:00"))) {
      Path path = archive(STOPS, rows, null);
      assertThrows(IOException.class, () -> ScheduleFeed.read(path, "demo", DAY, Set.of()));
    }
    Path path = archive(STOPS, ROWS, null);
    assertThrows(
        IOException.class, () -> ScheduleFeed.read(path, "demo", DAY.plusWeeks(1), Set.of()));
  }

  @Test
  void handlesDaylightSavingByCountingFromLocalNoon() {
    assertEquals(
        Instant.parse("2027-03-14T11:00:00Z"),
        ScheduleFeed.zero(LocalDate.of(2027, 3, 14)).plusSeconds(ScheduleFeed.seconds("07:00:00")));
    assertEquals(
        Instant.parse("2027-11-07T12:00:00Z"),
        ScheduleFeed.zero(LocalDate.of(2027, 11, 7)).plusSeconds(ScheduleFeed.seconds("07:00:00")));
    assertThrows(IllegalArgumentException.class, () -> ScheduleFeed.seconds("07:66:00"));
  }

  @Test
  void invalidCsvFailsClosed() {
    assertThrows(IllegalArgumentException.class, () -> GtfsZip.csv("a,\"broken"));
    assertEquals(List.of("x", "y,z", ""), GtfsZip.csv("x,\"y,z\","));
  }

  @Test
  void pennFallbackStillAllowsRailChanges() throws IOException {
    var stops = "171,Port Washington\n102,Jamaica\n237,Penn Station\n";
    var rows =
        "x,171,1,07:10:00,07:10:00,,\n"
            + "x,102,2,07:20:00,07:20:00,,\n"
            + "z,102,1,31:23:00,31:23:00,,\n"
            + "z,237,2,31:40:00,31:40:00,,\n";
    var study = NycStudy.load(DAY, archive(stops, rows, null), null);
    var p = study.profile(NycStudy.PORT, NycStudy.PENN);
    assertEquals(120, p.samples().size());
    assertEquals(1, p.counts(1).lostService());
    assertThrows(IllegalStateException.class, () -> study.profile(NycStudy.PORT, NycStudy.TIMES));
  }

  @Test
  void usesBothHubsWithTheirOwnInclusiveWalkTimes() throws IOException {
    String stops = "171,Port Washington\n102,Jamaica\n237,Penn Station\n349,Grand Central\n";
    String rows =
        "x,171,1,07:10:00,07:10:00,,\nx,237,2,07:30:00,07:30:00,,\n"
            + "z,102,1,31:10:00,31:10:00,,\nz,349,2,31:30:00,31:30:00,,\n";
    var rail = archive(stops, rows, null);
    var subway = dir.resolve("metro.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(subway))) {
      entry(zip, "agency", "agency_timezone\nAmerica/New_York\n");
      entry(zip, "calendar_dates", "service_id,date,exception_type\nwd,20270106,1\n");
      entry(
          zip,
          "stops",
          "stop_id,stop_name\n"
              + "128N,34 St-Penn Station\n"
              + "127N,Times Sq-42 St\n"
              + "723S,Grand Central-42 St\n"
              + "724S,5 Av\n"
              + "725S,Times Sq-42 St\n"
              + "901N,Grand Central-42 St\n"
              + "902N,Times Sq-42 St\n");
      entry(zip, "trips", "trip_id,service_id,route_id\nx,wd,2\ny,wd,7\nz,wd,GS\n");
      entry(
          zip,
          "stop_times",
          "trip_id,stop_id,stop_sequence,arrival_time,departure_time\n"
              + "x,128N,1,07:35:00,07:35:00\n"
              + "x,127N,2,07:36:30,07:36:30\n"
              + "y,723S,1,07:40:00,07:40:00\n"
              + "y,724S,2,07:41:00,07:41:00\n"
              + "y,725S,3,07:42:00,07:42:00\n"
              + "z,901N,1,07:39:00,07:39:00\n"
              + "z,902N,2,07:40:00,07:40:00\n");
    }
    var study = NycStudy.load(DAY, rail, subway);
    var penn = (Journey) study.profile(NycStudy.PORT, NycStudy.TIMES).samples().getFirst().result();
    var grand =
        (Journey) study.profile(NycStudy.JAMAICA, NycStudy.TIMES).samples().getFirst().result();
    assertEquals(Instant.parse("2027-01-06T12:41:30Z"), penn.arrival());
    assertEquals(Instant.parse("2027-01-06T12:47:00Z"), grand.arrival());
    assertEquals(3, grand.rides().size());
  }
}
