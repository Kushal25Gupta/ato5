package app.fivemore.alarm;

import static app.fivemore.alarm.PlannerTest.eq;
import static app.fivemore.alarm.PlannerTest.rejected;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.TimeZone;

/** Host checks only: all times are explicit; no Android alarms or real clocks. */
public final class RepeatTest {
  private static final ZoneId ZONE = ZoneId.of("Europe/Zurich");
  private static final long NOW = at("2030-01-14T20:00:00Z");

  private static long at(String stamp) {
    return Instant.parse(stamp).toEpochMilli();
  }

  private static Planner.Pickup manual(String start, int days) {
    return Repeat.manual(LocalDateTime.parse(start), ZONE, days);
  }

  private static Planner plan(PlannerTest.Fake fake, String start, int days) {
    Planner p = new Planner(fake, fake);
    p.confirm(manual(start, days), 5, 3, 5, 20, NOW, days);
    return p;
  }

  private static void only(PlannerTest.Fake fake, String expected) {
    eq(fake.installed.size(), 1);
    eq(fake.installed.get(fake.load().token), at(expected));
    eq(fake.load().wake, at(expected));
  }

  private static void deliveryAndStop() {
    PlannerTest.Fake fake = new PlannerTest.Fake();
    Planner p = plan(fake, "2030-01-18T08:00", Repeat.WEEKDAYS); // Friday
    only(fake, "2030-01-18T06:32:00Z");
    String friday = fake.load().token;
    long due = fake.load().wake;
    eq(p.fire(friday, due - 1), false);
    eq(p.fire(friday, due), true);
    eq(p.fire(friday, due), false);
    only(fake, "2030-01-21T06:32:00Z"); // Monday, not Saturday
    String monday = fake.load().token;
    p.cancel(true); // Unlinking calendar imports never disables a manual repeat.
    only(fake, "2030-01-21T06:32:00Z");
    p.cancel(false);
    p.recover(due);
    eq(fake.installed.size(), 0);
    eq(fake.load().repeat, null);
    eq(p.fire(monday, at("2030-01-21T06:32:00Z")), false);
  }

  private static void midnightAndRecovery() {
    PlannerTest.Fake fake = new PlannerTest.Fake();
    int mondayFriday = 0x11;
    Planner p = plan(fake, "2030-01-15T00:10", mondayFriday); // Tuesday start, Friday pickup
    only(fake, "2030-01-17T22:42:00Z"); // Thursday wake
    String old = fake.load().token;
    long due = fake.load().wake;
    fake.installed.clear();
    TimeZone initial = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
      p = new Planner(fake, fake);
      p.recover(NOW);
      only(fake, "2030-01-17T22:42:00Z");
      eq(fake.load().token, old);
      p.recover(due + 1); // Missed a wake before pickup; choose the Monday pickup next.
      only(fake, "2030-01-20T22:42:00Z");
      eq(p.fire(old, due + 2), false);
      p.recover(at("2030-02-05T11:00:00Z")); // Offline for several weeks
      only(fake, "2030-02-07T22:42:00Z");
    } finally {
      TimeZone.setDefault(initial);
    }
  }

  private static void dstTransitions() {
    verifyNext("2030-03-30T08:00", Repeat.DAILY, "2030-03-31T05:32:00Z"); // 23 hours
    verifyNext("2030-10-26T08:00", Repeat.DAILY, "2030-10-27T06:32:00Z"); // 25 hours
    verifyNext("2030-03-30T02:30", Repeat.DAILY, "2030-04-01T00:02:00Z"); // gap
    verifyNext("2030-10-26T02:30", Repeat.DAILY, "2030-10-28T01:02:00Z"); // overlap
    verifyNext("2030-03-24T02:30", 0x40, "2030-04-07T00:02:00Z"); // Sundays only
    rejected(() -> manual("2030-03-31T02:30", Repeat.DAILY));
    rejected(() -> manual("2030-10-27T02:30", Repeat.DAILY));
    rejected(() -> manual("2030-01-15T08:00", 128));
    rejected(() -> manual("2030-01-15T08:00", -1));
  }

  private static void verifyNext(String first, int days, String expected) {
    PlannerTest.Fake fake = new PlannerTest.Fake();
    Planner p = plan(fake, first, days);
    eq(p.fire(fake.load().token, fake.load().wake), true);
    only(fake, expected);
  }

  private static void unavailableClock() {
    PlannerTest.Fake fake = new PlannerTest.Fake();
    fake.denied = true;
    Planner p = plan(fake, "2030-01-15T08:00", Repeat.DAILY);
    eq(fake.load().active(), false);
    eq(fake.load().repeat, null);
    fake.denied = false;
    p = plan(fake, "2030-01-15T08:00", Repeat.DAILY);
    String first = fake.load().token;
    fake.denied = true;
    p.confirm(manual("2030-01-17T09:00", 0), 20, 3, 5, 10, NOW);
    only(fake, "2030-01-15T06:32:00Z"); // Failed replacement retains the approved series.
    eq(p.fire(first, fake.load().wake), true); // Still allow today's playback.
    eq(fake.installed.size(), 0);
    eq(fake.load().note.contains("Not protected"), true);
    eq(fake.load().repeat.days, Repeat.DAILY);
    fake.denied = false;
    p.recover(at("2030-01-15T07:00:00Z"));
    only(fake, "2030-01-16T06:32:00Z");
    fake.crash = true;
    String second = fake.load().token;
    eq(p.fire(second, fake.load().wake), true);
    eq(fake.load().note.isEmpty(), false);
    fake.crash = false;
    p = new Planner(fake, fake);
    p.recover(at("2030-01-16T07:00:00Z"));
    only(fake, "2030-01-17T06:32:00Z");
    eq(p.fire(second, fake.load().wake), false);
  }

  private static void noCalendarOrImplicitRepeat() throws Exception {
    PlannerTest.Fake fake = new PlannerTest.Fake();
    Planner p = plan(fake, "2030-01-15T09:00", Repeat.DAILY);
    Planner.Pickup dated = PlannerTest.sample("01-confirmed");
    Planner.Pickup cancelled = PlannerTest.sample("03-cancelled");
    rejected(() -> p.confirm(dated, 20, 3, 5, 10, NOW, Repeat.DAILY));
    rejected(() -> p.confirm(cancelled, 0, 0, 0, 0, NOW, Repeat.DAILY));
    rejected(() -> p.confirm(manual("2030-01-15T08:00", 0), 20, 3, 5, 10, NOW, 1));
    only(fake, "2030-01-15T07:32:00Z");
    p.confirm(dated, 20, 3, 5, 10, NOW);
    only(fake, "2030-01-15T06:32:00Z");
    eq(fake.load().repeat, null);
    fake.installed.clear();
    p.recover(at("2030-01-16T06:32:00Z"));
    eq(fake.installed.size(), 0);
    eq(fake.load().wake, at("2030-01-15T06:32:00Z"));
    p.confirm(manual("2030-01-17T08:00", 0), 20, 3, 5, 10, NOW);
    eq(p.fire(fake.load().token, fake.load().wake), true);
    eq(fake.load().active(), false);
  }

  private static Repeat read(byte[] bytes) throws Exception {
    return Repeat.read(new DataInputStream(new ByteArrayInputStream(bytes)));
  }

  private static void journalTail() throws Exception {
    eq(read(new byte[0]), null); // Existing journal from a one-off installation
    PlannerTest.Fake fake = new PlannerTest.Fake();
    plan(fake, "2030-01-18T08:00", Repeat.WEEKDAYS);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    fake.load().repeat.write(new DataOutputStream(bytes));
    Repeat saved = read(bytes.toByteArray());
    eq(saved.days, Repeat.WEEKDAYS);
    eq(saved.zone, ZONE);
    eq(saved.leadMinutes, 28);
    eq(saved.nextWake(fake.load().wake), at("2030-01-21T06:32:00Z"));
    try {
      read(Arrays.copyOf(bytes.toByteArray(), bytes.size() - 1));
      throw new AssertionError("Truncated repeat accepted");
    } catch (EOFException expected) {
    }
  }

  public static void main(String[] args) throws Exception {
    deliveryAndStop();
    midnightAndRecovery();
    dstTransitions();
    unavailableClock();
    noCalendarOrImplicitRepeat();
    journalTail();
    System.out.println("RepeatTest: delivery, weekdays, DST, recovery, access loss, one-offs and journal passed");
  }
}
