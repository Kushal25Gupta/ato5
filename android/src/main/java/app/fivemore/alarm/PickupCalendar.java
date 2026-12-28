package app.fivemore.alarm;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Strict, single-event pickup exchange profile, not a general-purpose calendar reader. */
final class PickupCalendar {
  private static final int MAX_BYTES = 32768;
  private static final DateTimeFormatter DATE_TIME =
      DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
          .withResolverStyle(ResolverStyle.STRICT);

  private PickupCalendar() {}

  /** The caller owns the selected stream. No external references are resolved. */
  static Planner.Pickup parse(InputStream input) throws IOException {
    String[] lines = read(input).split("\n", -1);
    int end = lines.length;
    if (lines[end - 1].isEmpty()) end--;
    require(
        end >= 4
            && lines[0].equals("BEGIN:VCALENDAR")
            && lines[end - 2].equals("END:VEVENT")
            && lines[end - 1].equals("END:VCALENDAR"));

    boolean event = false;
    Set<String> seen = new HashSet<>();
    String uid = null;
    String status = null;
    String method = null;
    long sequence = -1;
    ZonedDateTime start = null;
    ZonedDateTime finish = null;
    for (int i = 1; i < end - 2; i++) {
      String line = lines[i];
      if (line.equals("BEGIN:VEVENT")) {
        require(!event && seen.contains("VERSION"));
        event = true;
        continue;
      }
      int colon = line.indexOf(':');
      require(colon > 0 && colon < line.length() - 1 && line.length() <= 2048);
      String key = line.substring(0, colon);
      String value = line.substring(colon + 1);
      int parameter = key.indexOf(';');
      String name = parameter < 0 ? key : key.substring(0, parameter);
      require(seen.add(name));
      if (!event) {
        switch (key) {
          case "VERSION":
            require(value.equals("2.0"));
            break;
          case "PRODID":
            break;
          case "CALSCALE":
            require(value.equals("GREGORIAN"));
            break;
          case "METHOD":
            require(value.equals("PUBLISH") || value.equals("REQUEST") || value.equals("CANCEL"));
            method = value;
            break;
          default:
            throw invalid();
        }
        continue;
      }
      if (name.equals("DTSTART") || name.equals("DTEND")) {
        ZonedDateTime date = dateTime(key.substring(name.length()), value);
        if (name.equals("DTSTART")) start = date;
        else finish = date;
        continue;
      }
      switch (key) {
        case "UID":
          require(value.matches("[A-Za-z0-9._@+:/=-]{1,255}"));
          uid = value;
          break;
        case "SEQUENCE":
          require(value.matches("[0-9]{1,10}"));
          sequence = Long.parseLong(value);
          require(sequence <= Integer.MAX_VALUE);
          break;
        case "STATUS":
          require(value.equals("CONFIRMED") || value.equals("CANCELLED"));
          status = value;
          break;
        case "DTSTAMP":
        case "CREATED":
        case "LAST-MODIFIED":
          dateTime("", value);
          break;
        case "SUMMARY":
        case "DESCRIPTION":
        case "LOCATION":
          break; // Ignored entirely: neither persisted nor used as scheduling instructions.
        default:
          throw invalid(); // Includes recurrence, extra components and attachments.
      }
    }
    require(event && uid != null && status != null && sequence >= 0);
    boolean cancelled = status.equals("CANCELLED");
    require(method == null || method.equals("PUBLISH") || method.equals("CANCEL") == cancelled);
    require(cancelled || start != null);
    require(finish == null || (start != null && finish.isAfter(start)));
    return new Planner.Pickup(
        id(uid),
        sequence,
        cancelled ? null : start.toInstant(),
        start == null ? ZoneOffset.UTC : start.getZone(),
        cancelled);
  }

  private static ZonedDateTime dateTime(String parameters, String value) {
    try {
      ZoneId zone;
      if (parameters.isEmpty()) {
        require(value.endsWith("Z"));
        value = value.substring(0, value.length() - 1);
        zone = ZoneOffset.UTC;
      } else {
        require(parameters.startsWith(";TZID="));
        String id = parameters.substring(6);
        require(
            id.equals("UTC") || (id.contains("/") && ZoneId.getAvailableZoneIds().contains(id)));
        zone = ZoneId.of(id);
      }
      require(value.matches("[0-9]{8}T[0-9]{6}"));
      LocalDateTime local = LocalDateTime.parse(value, DATE_TIME);
      // atZone alone silently adjusts a gap or chooses one side of an overlap.
      require(zone.getRules().getValidOffsets(local).size() == 1);
      return local.atZone(zone);
    } catch (DateTimeException e) {
      throw invalid();
    }
  }

  private static String read(InputStream input) throws IOException {
    byte[] buffer = new byte[MAX_BYTES + 1];
    int size = 0;
    while (size < buffer.length) {
      int count = input.read(buffer, size, buffer.length - size);
      if (count == -1) break;
      require(count > 0);
      size += count;
    }
    require(size <= MAX_BYTES);
    try {
      String text =
          StandardCharsets.UTF_8
              .newDecoder()
              .decode(ByteBuffer.wrap(buffer, 0, size))
              .toString()
              .replace("\r\n", "\n");
      for (int i = 0; i < text.length(); i++) {
        char c = text.charAt(i);
        require(c == '\n' || (!Character.isISOControl(c) && c != '\u2028' && c != '\u2029'));
      }
      return text;
    } catch (CharacterCodingException e) {
      throw invalid();
    }
  }

  private static String id(String uid) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(uid.getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder("cal:");
      for (byte b : hash) {
        result
            .append(Character.forDigit((b & 255) >>> 4, 16))
            .append(Character.forDigit(b & 15, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void require(boolean valid) {
    if (!valid) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Unsupported pickup calendar");
  }
}
