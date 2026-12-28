package app.fivemore.alarm;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Device-independent, single active alarm. All callers serialize through Coordinator. */
final class Planner {
  enum Mode {
    SLEEP_LOVER,
    BALANCED,
    NEVER_LATE,
    MANUAL
  }

  static final class Pickup {
    final String id;
    final long revision;
    final Instant time;
    final ZoneId zone;
    final boolean cancelled;

    Pickup(String id, long revision, Instant time, ZoneId zone, boolean cancelled) {
      if (id == null || id.isEmpty() || revision < 0 || (!cancelled && time == null))
        throw new IllegalArgumentException("Invalid pickup");
      this.id = id;
      this.revision = revision;
      this.time = time;
      this.zone = Objects.requireNonNull(zone);
      this.cancelled = cancelled;
    }
  }

  static Instant local(LocalDateTime date, ZoneId zone) {
    List<ZoneOffset> offsets = zone.getRules().getValidOffsets(date);
    if (offsets.size() != 1)
      throw new IllegalArgumentException(
          "Skipped or repeated local time. Choose a different time.");
    return date.toInstant(offsets.get(0));
  }

  private static void check(int value, int low, int high) {
    if (value < low || value > high)
      throw new IllegalArgumentException("Expected " + low + "–" + high + " minutes.");
  }

  static Instant wake(Pickup event, int prep, int walk, int buffer, int minimum) {
    if (event.cancelled) throw new IllegalArgumentException("Cancelled pickup");
    check(prep, 1, 240);
    check(minimum, 1, 240);
    check(walk, 0, 180);
    check(buffer, 1, 120);
    return event.time.minusSeconds(60L * (Math.max(prep, minimum) + walk + buffer));
  }

  static Integer suggest(Mode mode, List<Integer> history, int minimum) {
    if (mode == Mode.MANUAL || history.size() < 10) return null;
    check(minimum, 1, 240);
    List<Integer> values = new ArrayList<>(history);
    for (int value : values) check(value, 1, 240);
    Collections.sort(values);
    int n = values.size();
    int minutes;
    if (mode == Mode.SLEEP_LOVER) minutes = (values.get((n - 1) / 2) + values.get(n / 2) + 1) / 2;
    else minutes = values.get((int) Math.ceil(n * (mode == Mode.BALANCED ? 0.75 : 0.90)) - 1);
    return Math.max(minutes, minimum);
  }

  interface Clock {
    boolean install(String token, long at);

    void cancel(String token);
  }

  interface Store {
    State load();

    void save(State next);
  }

  static final class State {
    String token = "", event = "", cleanup = "", note = "";
    long wake;
    Repeat repeat;
    final Map<String, Long> seen = new HashMap<>();

    void clear() {
      cleanup = token;
      token = "";
      event = "";
      wake = 0;
      repeat = null;
    }

    boolean active() {
      return !token.isEmpty();
    }
  }

  private final Clock clock;
  private final Store storage;

  Planner(Clock clock, Store storage) {
    this.clock = clock;
    this.storage = storage;
  }

  // On either side of a crash there is one authoritative token. The journal points
  // to the uncommitted candidate before promotion, or to the superseded token after it.
  private void cleanup(State state) {
    if (state.cleanup.isEmpty()) return;
    clock.cancel(state.cleanup);
    state.cleanup = "";
    storage.save(state);
  }

  String confirm(Pickup event, int prep, int walk, int buffer, int minimum, long now) {
    return confirm(event, prep, walk, buffer, minimum, now, 0);
  }

  String confirm(Pickup event, int prep, int walk, int buffer, int minimum, long now, int days) {
    if (days != 0 && event.cancelled) throw new IllegalArgumentException("A cancellation cannot repeat.");
    State state = storage.load();
    cleanup(state);
    boolean linked = !event.id.equals("manual");
    if (linked && event.revision <= state.seen.getOrDefault(event.id, -1L))
      return "Duplicate or older calendar update ignored.";
    if (linked && !state.seen.containsKey(event.id) && state.seen.size() >= 256)
      return "Unlink calendar imports before adding more pickups.";
    if (event.cancelled) {
      if (!linked) throw new IllegalArgumentException("Not a calendar pickup");
      state.seen.put(event.id, event.revision);
      boolean matches = event.id.equals(state.event);
      if (matches) state.clear();
      storage.save(state);
      cleanup(state);
      return matches
          ? "Calendar alarm cancelled."
          : "Cancellation recorded. No matching alarm was changed.";
    }
    Instant firstWake = wake(event, prep, walk, buffer, minimum);
    long at = firstWake.toEpochMilli();
    if (at <= now) return "Wake time has passed. No change made.";
    Repeat repeat = days == 0 ? null : Repeat.approved(event, days, firstWake);
    String token = UUID.randomUUID().toString();
    state.cleanup = token;
    storage.save(state);
    if (!clock.install(token, at)) {
      cleanup(state);
      return "Not scheduled. Check notification and exact alarm access, then review again. Check any previous alarm.";
    }
    state.cleanup = state.token;
    state.token = token;
    state.event = event.id;
    state.wake = at;
    state.repeat = repeat;
    state.note = "";
    if (linked) state.seen.put(event.id, event.revision);
    storage.save(state);
    cleanup(state);
    return repeat == null
        ? "Alarm requested. Check Your alarm for device confirmation."
        : "Repeating alarm requested. Check Tonight for the next wake-up. Turn off alarm stops all repeats.";
  }

  String cancel(boolean calendarOnly) {
    State state = storage.load();
    cleanup(state);
    if (calendarOnly) state.seen.clear();
    if (!calendarOnly || !state.event.equals("manual")) {
      state.clear();
      state.note = "";
    }
    storage.save(state);
    cleanup(state);
    return calendarOnly ? "Calendar imports forgotten. No access retained." : "Alarm cancelled.";
  }

  boolean fire(String token, long now) {
    State state = storage.load();
    if (!state.active() || !state.token.equals(token) || now < state.wake) return false;
    if (state.repeat != null) {
      advance(state, now);
      return true;
    }
    String leftover = state.cleanup;
    state.clear();
    state.cleanup = leftover;
    state.note = "Alarm delivered to the app.";
    storage.save(state);
    return true;
  }

  // Consume the old token before requesting its successor. A crash here leaves a recoverable,
  // explicitly unprotected wake, not a second playable copy of the current occurrence.
  private void advance(State state, long now) {
    if (state.cleanup.isEmpty()) state.cleanup = state.token;
    state.wake = state.repeat.nextWake(now);
    state.token = UUID.randomUUID().toString();
    String pending = "Next repeat not confirmed. Check access and restore. Keep a backup.";
    state.note = pending;
    storage.save(state);
    try {
      cleanup(state);
      restore(state);
    } catch (RuntimeException failure) {
      // A failure installing tomorrow must not silence today's already consumed delivery.
      // The journal still contains the failure note and approved successor.
      state.note = pending;
    }
  }

  private void restore(State state) {
    state.note = clock.install(state.token, state.wake) ? ""
        : "Not protected. Check notification and exact alarm access, then restore. Keep a backup.";
    storage.save(state);
  }

  String recover(long now) {
    State state = storage.load();
    cleanup(state);
    if (!state.active()) return "No active alarm.";
    if (state.wake > now) restore(state);
    else if (state.repeat != null) advance(state, now);
    else {
      state.note = "Wake time passed. Check the device; no new alarm scheduled.";
      storage.save(state);
    }
    return state.note.isEmpty() ? "Restore requested. Check device status." : state.note;
  }
}
