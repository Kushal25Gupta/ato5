package app.fivemore.alarm;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Simulated clock and durable store. Does not claim Android actually rang. */
public final class PlannerTest {
  private static final ZoneId ZONE = ZoneId.of("Europe/Zurich");
  private static final long NOW = Instant.parse("2030-01-14T20:00:00Z").toEpochMilli();

  static class Fake implements Planner.Clock, Planner.Store {
    final Map<String, Long> installed = new HashMap<>();
    Planner.State committed = new Planner.State();
    boolean denied, crash;
    int attempts;

    public boolean install(String token, long at) {
      attempts++;
      if (denied) return false;
      installed.put(token, at);
      if (crash) throw new IllegalStateException("interrupt before persistence");
      return true;
    }

    public void cancel(String token) {
      installed.remove(token);
    }

    public Planner.State load() {
      Planner.State s = new Planner.State();
      s.seen.putAll(committed.seen);
      s.token = committed.token;
      s.wake = committed.wake;
      s.repeat = committed.repeat;
      s.event = committed.event;
      s.note = committed.note;
      s.cleanup = committed.cleanup;
      return s;
    }

    public void save(Planner.State s) {
      committed = s;
      committed = load();
    }
  }

  static Planner.Pickup sample(String file) throws Exception {
    try (InputStream input = Files.newInputStream(Paths.get("examples", file + ".ics"))) {
      return PickupCalendar.parse(input);
    }
  }

  static void eq(Object a, Object b) {
    if (!Objects.equals(a, b)) throw new AssertionError(a + " != " + b);
  }

  static void rejected(Runnable r) {
    try {
      r.run();
      throw new AssertionError("Expected invalid input");
    } catch (IllegalArgumentException expected) {
    }
  }

  static void f12() throws Exception {
    Planner.Pickup pickup = sample("01-confirmed");
    List<Integer> history = Arrays.asList(12, 13, 14, 15, 15, 15, 17, 20, 25, 32);
    int[] prep = {15, 20, 25, 18};
    int[] minutes = {37, 32, 27, 34};
    int i = 0;
    for (Planner.Mode mode : Planner.Mode.values()) {
      Integer suggested = Planner.suggest(mode, history, 10);
      if (mode == Planner.Mode.MANUAL) eq(suggested, null);
      else eq(suggested, prep[i]);
      eq(Planner.suggest(mode, history.subList(0, 9), 10), null);
      eq(
          Planner.wake(pickup, prep[i], 3, 5, 10).atZone(ZONE).toLocalDateTime(),
          LocalDateTime.of(2030, 1, 15, 7, minutes[i++]));
    }
    eq(Planner.suggest(Planner.Mode.SLEEP_LOVER, history, 22), 22);
    eq(Planner.wake(pickup, 5, 3, 5, 20), Planner.wake(pickup, 20, 3, 5, 10));
    rejected(() -> Planner.wake(pickup, 20, 0, 0, 10));
    rejected(() -> Planner.wake(pickup, 20, -1, 5, 10));
  }

  static void f13() throws Exception {
    Fake f = new Fake();
    Planner p = new Planner(f, f);
    Planner.Pickup a = sample("01-confirmed"), b = sample("02-delayed"), c = sample("03-cancelled");
    p.confirm(a, 20, 3, 5, 10, NOW);
    String old = f.load().token;
    p.confirm(b, 20, 3, 5, 10, NOW);
    p.confirm(b, 20, 3, 5, 10, NOW);
    p.confirm(a, 20, 3, 5, 10, NOW);
    eq(f.attempts, 2);
    eq(f.installed.size(), 1);
    eq(f.installed.containsKey(old), false);
    eq(f.load().wake, Instant.parse("2030-01-15T06:47:00Z").toEpochMilli());
    eq(p.fire(old, f.load().wake), false);
    p.confirm(c, 0, 0, 0, 0, NOW);
    p.confirm(b, 20, 3, 5, 10, NOW);
    eq(f.installed.size(), 0);
    p.cancel(true);
    eq(f.load().seen.size(), 0);
    Planner.Pickup manual = new Planner.Pickup("manual", 0, a.time, ZONE, false);
    p.confirm(manual, 20, 3, 5, 10, NOW);
    p.confirm(c, 0, 0, 0, 0, NOW);
    p.cancel(true);
    eq(f.installed.size(), 1);
    p.cancel(false);
    eq(f.installed.size(), 0);
  }

  static void f14() throws Exception {
    Fake f = new Fake();
    Planner p = new Planner(f, f);
    Planner.Pickup a = sample("01-confirmed"), b = sample("02-delayed");
    p.confirm(a, 20, 3, 5, 10, NOW);
    String old = f.load().token;
    f.denied = true;
    p.confirm(b, 20, 3, 5, 10, NOW);
    eq(f.load().token, old);
    eq(f.installed.size(), 1);
    f.denied = false;
    f.crash = true;
    try {
      p.confirm(b, 20, 3, 5, 10, NOW);
      throw new AssertionError();
    } catch (IllegalStateException expected) {
    }
    eq(f.installed.size(), 2);
    eq(f.load().token, old);
    f.crash = false;
    p = new Planner(f, f);
    p.recover(NOW);
    eq(f.installed.size(), 1);
    eq(f.load().token, old);
    f.installed.clear();
    f.denied = true;
    p.recover(NOW);
    eq(f.load().note.isEmpty(), false);
    eq(f.installed.size(), 0);
    f.denied = false;
    p.recover(NOW);
    eq(f.installed.get(old), f.load().wake);
    long at = f.load().wake;
    eq(p.fire(old, at - 1), false);
    eq(p.fire(old, at), true);
    eq(p.fire(old, at), false);
    Planner.Pickup midnight =
        new Planner.Pickup(
            "manual", 0, Planner.local(LocalDateTime.of(2030, 1, 15, 0, 10), ZONE), ZONE, false);
    eq(
        Planner.wake(midnight, 20, 3, 5, 10).atZone(ZONE).toLocalDateTime(),
        LocalDateTime.of(2030, 1, 14, 23, 42));
    rejected(() -> Planner.local(LocalDateTime.of(2030, 3, 31, 2, 30), ZONE));
    rejected(() -> Planner.local(LocalDateTime.of(2030, 10, 27, 2, 30), ZONE));
    p.confirm(midnight, 20, 3, 5, 10, NOW);
    long fixed = f.load().wake;
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"));
    p.recover(NOW);
    eq(f.load().wake, fixed);
    f.installed.clear();
    p.recover(fixed + 1);
    eq(f.installed.size(), 0);
    eq(f.load().note.isEmpty(), false);
  }

  public static void main(String[] args) throws Exception {
    f12();
    System.out.println("F12: allowances, percentiles, minimum and buffer passed");
    f13();
    System.out.println("F13: change, duplicate, reorder, cancel and unlink passed");
    f14();
    System.out.println(
        "F14: simulated failures, restore, single delivery, DST and midnight passed");
  }
}
