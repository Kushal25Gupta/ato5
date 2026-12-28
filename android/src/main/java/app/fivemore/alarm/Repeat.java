package app.fivemore.alarm;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.StringJoiner;

/** User-approved pickup weekdays and wall time. Never inferred from a dated transit event. */
final class Repeat {
  static final int WEEKDAYS = 0x1f, DAILY = 0x7f;
  final int days;
  final LocalTime time;
  final ZoneId zone;
  final int leadMinutes;

  private Repeat(int days, LocalTime time, ZoneId zone, int leadMinutes) {
    if (days < 1 || days > DAILY || time.getSecond() != 0 || time.getNano() != 0
        || leadMinutes < 2 || leadMinutes > 540)
      throw new IllegalArgumentException("Invalid repeating alarm.");
    this.days = days;
    this.time = time;
    this.zone = zone;
    this.leadMinutes = leadMinutes;
  }

  static int bit(DayOfWeek day) {
    return 1 << (day.getValue() - 1);
  }

  static String describe(int days, Locale locale) {
    if (days == DAILY) return "Every day";
    StringJoiner result = new StringJoiner(", ");
    for (DayOfWeek day : DayOfWeek.values()) {
      if ((days & bit(day)) != 0) result.add(day.getDisplayName(TextStyle.SHORT, locale));
    }
    return result.toString();
  }

  /** The date picker sets a lower bound only if the user explicitly chose weekdays. */
  static Planner.Pickup manual(LocalDateTime start, ZoneId zone, int days) {
    if (days < 0 || days > DAILY) throw new IllegalArgumentException("Invalid pickup days.");
    LocalDateTime first = start;
    while (days != 0 && (days & bit(first.getDayOfWeek())) == 0) first = first.plusDays(1);
    return new Planner.Pickup("manual", 0, Planner.local(first, zone), zone, false);
  }

  static Repeat approved(Planner.Pickup event, int days, Instant firstWake) {
    if (!event.id.equals("manual") || event.cancelled)
      throw new IllegalArgumentException("Only manual pickups can repeat.");
    LocalDateTime local = event.time.atZone(event.zone).toLocalDateTime();
    if ((days & bit(local.getDayOfWeek())) == 0 || !Planner.local(local, event.zone).equals(event.time))
      throw new IllegalArgumentException("Review the first pickup again.");
    int leadMinutes = Math.toIntExact(Duration.between(firstWake, event.time).toMinutes());
    return new Repeat(days, local.toLocalTime(), event.zone, leadMinutes);
  }

  /** Search by pickup date, not wake date or a fixed 24-hour period. Skip DST gaps and overlaps. */
  long nextWake(long now) {
    long leadSeconds = 60L * leadMinutes;
    Instant after = Instant.ofEpochMilli(now).plusSeconds(leadSeconds);
    LocalDate date = after.atZone(zone).toLocalDate();
    // Allow a weekly selection to miss a transition date. Never loop on corrupt zone data.
    for (int i = 0; i <= 21; i++, date = date.plusDays(1)) {
      if ((days & bit(date.getDayOfWeek())) == 0) continue;
      LocalDateTime pickup = date.atTime(time);
      if (zone.getRules().getValidOffsets(pickup).size() != 1) continue;
      Instant candidate = Planner.local(pickup, zone);
      if (candidate.isAfter(after)) return candidate.minusSeconds(leadSeconds).toEpochMilli();
    }
    throw new IllegalStateException("No valid upcoming pickup. Review the repeat days.");
  }

  /** Optional tail on the existing atomic journal. EOF at the old boundary means one-off. */
  static Repeat read(DataInputStream in) throws IOException {
    int mask = in.read();
    if (mask == -1) return null;
    return new Repeat(mask, LocalTime.parse(in.readUTF()), ZoneId.of(in.readUTF()), in.readUnsignedShort());
  }

  void write(DataOutputStream out) throws IOException {
    out.writeByte(days);
    out.writeUTF(time.toString());
    out.writeUTF(zone.getId());
    out.writeShort(leadMinutes);
  }
}
