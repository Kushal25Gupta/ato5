package app.fivemore.alarm;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;

public final class PickupCalendarTest {
  private static final String START = "DTSTART;TZID=Europe/Zurich:20300115T080000\n";
  private static final String EVENT =
      "BEGIN:VCALENDAR\nVERSION:2.0\nBEGIN:VEVENT\n"
          + "UID:route@example.invalid\nSEQUENCE:0\nSTATUS:CONFIRMED\n"
          + START
          + "END:VEVENT\nEND:VCALENDAR\n";

  public static void main(String[] args) throws IOException {
    Planner.Pickup first = parse(EVENT.replace("\n", "\r\n"));
    check(first.id.matches("cal:[0-9a-f]{64}"));
    check(first.revision == 0 && !first.cancelled);
    check(first.time.equals(Instant.parse("2030-01-15T07:00:00Z")));
    check(first.zone.equals(ZoneId.of("Europe/Zurich")));
    Planner.Pickup next =
        parse(
            EVENT
                .replace("SEQUENCE:0", "SEQUENCE:1")
                .replace(START, "DTSTART:20300115T071500Z\nSUMMARY:Ignored: text\n"));
    check(next.id.equals(first.id) && next.revision == 1);
    check(next.time.equals(Instant.parse("2030-01-15T07:15:00Z")));
    check(!parse(EVENT.replace("route", "Route")).id.equals(first.id));
    String cancelled = EVENT.replace("CONFIRMED", "CANCELLED").replace("SEQUENCE:0", "SEQUENCE:2");
    for (String text : new String[] {cancelled, cancelled.replace(START, "")}) {
      Planner.Pickup removed = parse(text);
      check(removed.id.equals(first.id) && removed.revision == 2);
      check(removed.cancelled && removed.time == null);
    }
    for (String field :
        new String[] {
          "UID:route@example.invalid\n",
          "STATUS:CONFIRMED\n",
          "SEQUENCE:0\n",
          "VERSION:2.0\n",
          START,
          "END:VEVENT\n"
        }) {
      reject(EVENT.replace(field, ""));
      reject(EVENT.replace(field, field + field));
    }
    for (String extra :
        new String[] {
          "RRULE:FREQ=DAILY",
          "RDATE:20300116T070000Z",
          "EXDATE:20300115T070000Z",
          "RECURRENCE-ID:20300115T070000Z",
          "BEGIN:VALARM",
          "ATTACH:https://example.invalid/",
          "END:VEVENT\nBEGIN:VEVENT",
          "uid:other",
          "DTSTART:20300115T070000Z",
          " STATUS:CANCELLED",
          "SUMMARY:text\rSTATUS:CANCELLED",
          "SUMMARY:text\u0000",
          "DTEND:20300115T060000Z"
        }) {
      reject(EVENT.replace(START, START + extra + "\n"));
    }
    for (String date :
        new String[] {
          "20300331T023000",
          "20301027T023000",
          "20300229T080000",
          "20300115T080000Z",
          "20300115",
          "20300115T240000"
        }) {
      reject(EVENT.replace("20300115T080000", date));
    }
    reject(EVENT.replace("Europe/Zurich", "Unknown/City"));
    reject(EVENT.replace(";TZID=Europe/Zurich", ""));
    reject(EVENT.replace("CONFIRMED", "TENTATIVE"));
    reject(EVENT.replace("BEGIN:VEVENT", "METHOD:CANCEL\nBEGIN:VEVENT"));
    reject(EVENT.replace("route", "route\\nSTATUS:CANCELLED"));
    reject(EVENT.replace("SEQUENCE:0", "SEQUENCE:-1"));
    reject(EVENT.replace("SEQUENCE:0", "SEQUENCE:2147483648"));
    reject(EVENT + EVENT);
    byte[] malformed = EVENT.getBytes(StandardCharsets.UTF_8);
    malformed[EVENT.indexOf("route")] = (byte) 0xff;
    reject(new ByteArrayInputStream(malformed));
    byte[] huge = new byte[100000];
    Arrays.fill(huge, (byte) 'a');
    ByteArrayInputStream stream = new ByteArrayInputStream(huge);
    reject(stream);
    check(stream.available() == huge.length - 32769);
    try {
      PickupCalendar.parse(
          new InputStream() {
            @Override
            public int read() throws IOException {
              throw new IOException("read failed");
            }
          });
      throw new AssertionError("Missing IO failure");
    } catch (IOException expected) {
      check("read failed".equals(expected.getMessage()));
    }
    System.out.println("PickupCalendarTest passed");
  }

  private static Planner.Pickup parse(String text) throws IOException {
    return PickupCalendar.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static void reject(String text) throws IOException {
    reject(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static void reject(InputStream input) throws IOException {
    try {
      PickupCalendar.parse(input);
      throw new AssertionError("Accepted invalid input");
    } catch (IllegalArgumentException expected) {
      // Expected for unsupported calendar data, as distinct from a stream failure.
    }
  }

  private static void check(boolean condition) {
    if (!condition) throw new AssertionError();
  }
}
