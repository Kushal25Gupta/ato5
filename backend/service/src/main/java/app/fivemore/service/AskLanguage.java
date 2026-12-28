package app.fivemore.service;

import app.fivemore.service.AskApi.Route;
import app.fivemore.service.AskModel.Call;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Station;
import java.text.Normalizer;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Binds explicit station names, clock times and minutes to the question, not to model guesses. */
final class AskLanguage {
  private static final Pattern CLOCK =
      Pattern.compile("(?i)(?<![\\d:])([01]?\\d|2[0-3]):([0-5]\\d)(?:\\s*(am|pm))?(?![\\d:a-z])");
  private static final Pattern MINUTES =
      Pattern.compile("(?i)(?<![\\d.\\-])([0-9]{1,3})\\s*(?:m|min|mins|minutes?)\\b");
  private static final Pattern DELAY = Pattern.compile("\\b(delay(?:ed)?|late|behind)\\b");
  private static final Pattern DEADLINE =
      Pattern.compile("\\b(by|deadline|no later than|arrive at|reach by|make it for)\\b");
  private static final Pattern CLIFF =
      Pattern.compile(
          "\\b(cliffs?|worst minute|biggest jump|costliest minute|most expensive minute)\\b");
  private static final Pattern UNSUPPORTED =
      Pattern.compile(
          "\\b(live (?!near |by )|tomorrow|today|yesterday|tonight|real time|next"
              + " week|weekend|monday|tuesday|wednesday|thursday|friday|saturday|sunday|before|cancelled|canceled|cancel|book|alarm)\\b|\\d{4}"
              + " \\d{2} \\d{2}");
  private static final String HELP =
      "Ask about an arrival deadline, a train delay or the biggest cliff. Use the route form for"
          + " other trips.";

  private AskLanguage() {}

  private record Mention(City city, Station stop, int start, int end) {}

  private static String normalize(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFD)
        .toLowerCase(Locale.ROOT)
        .replaceAll("\\p{M}+", "")
        .replaceAll("[^\\p{L}\\p{N}]+", " ")
        .strip();
  }

  // Prefer the longest name where aliases overlap (e.g. East Hampton and Southampton).
  private static List<Mention> mentions(String text, List<City> cities) {
    String padded = " " + text + " ";
    var hits = new ArrayList<Mention>();
    for (var city : cities) {
      for (var station : city.stops()) {
        var aliases = new ArrayList<>(List.of(station.name().split(" / ")));
        aliases.add(station.name());
        if (city.id().equals("zurich") && station.role().equals("destination"))
          aliases.add("Paradeplatz");
        if (city.id().equals("delhi") && station.role().equals("destination"))
          aliases.add("Noida Sector 18");
        for (var alias : aliases) {
          var name = normalize(alias);
          int pos = padded.indexOf(" " + name + " ");
          if (pos != -1) hits.add(new Mention(city, station, pos, pos + name.length()));
        }
      }
    }
    hits.sort(
        Comparator.comparingInt(Mention::start)
            .thenComparing(Comparator.comparingInt(Mention::end).reversed()));
    var distinct = new ArrayList<Mention>();
    for (var hit : hits) {
      if (distinct.isEmpty() || hit.start >= distinct.getLast().end) distinct.add(hit);
      else if (hit.start == distinct.getLast().start && !hit.stop.equals(distinct.getLast().stop))
        throw ApiErrors.Failure.invalid(
            "Choose the stations in the route form to remove ambiguity.");
    }
    return distinct;
  }

  static Call interpret(String question, Route current, List<City> cities, Call proposal) {
    String text = normalize(question);
    if (proposal != null && proposal.name().equals("clarify"))
      throw ApiErrors.Failure.invalid(HELP);
    if (UNSUPPORTED.matcher(text).find() || text.endsWith(" live"))
      throw ApiErrors.Failure.invalid(
          "Only the displayed timetable date is supported. Use an inclusive deadline like ‘arrive"
              + " by 9:30’. No live travel or alarm changes.");
    var hits = mentions(text, cities);
    String city = current.city(), origin = current.origin(), destination = current.destination();
    if (hits.size() == 2 && hits.getFirst().city.equals(hits.getLast().city)) {
      city = hits.getFirst().city.id();
      origin = hits.getFirst().stop.id();
      destination = hits.getLast().stop.id();
    } else if (!hits.isEmpty()
        || text.matches(".*\\b(from|near|towards|via)\\b.*")
        || text.matches(
            ".*\\bto (?!reach |arrive |leave |get there |be there |sleep |work |go |make it |the"
                + " destination ).*")) {
      throw ApiErrors.Failure.invalid(
          "Name both listed stations in travel order, or leave both out to use the selected"
              + " route.");
    }
    var clock = CLOCK.matcher(question);
    String time = null;
    if (clock.find()) {
      int hour = Integer.parseInt(clock.group(1));
      if (clock.group(3) != null) {
        if (hour < 1 || hour > 12) throw ApiErrors.Failure.invalid(HELP);
        hour = hour % 12 + (clock.group(3).equalsIgnoreCase("pm") ? 12 : 0);
      }
      time = LocalTime.of(hour, Integer.parseInt(clock.group(2))).toString();
      if (clock.find()) throw ApiErrors.Failure.invalid("Ask about one time at a time.");
    }
    var amount = MINUTES.matcher(question);
    Integer minutes = amount.find() ? Integer.valueOf(amount.group(1)) : null;
    if (minutes != null && (amount.find() || minutes < 1 || minutes > 240))
      throw ApiErrors.Failure.invalid("Specify one delay of 1 to 240 whole minutes.");
    String intent;
    if (minutes != null && time != null && DELAY.matcher(text).find()) intent = "delay_train";
    else if (time != null
        && minutes == null
        && DEADLINE.matcher(text).find()
        && !text.matches(".*\\b(delay|delayed|train|depart by|leave by)\\b.*"))
      intent = "latest_departure";
    else if (time == null && minutes == null && CLIFF.matcher(text).find())
      intent = "biggest_cliff";
    else if (proposal != null
        && time != null
        && minutes == null
        && proposal.name().equals("latest_departure")
        && !text.matches(".*\\b(delay|delayed|train|depart by|leave by)\\b.*"))
      intent = "latest_departure";
    else if (proposal != null
        && time == null
        && minutes == null
        && proposal.name().equals("biggest_cliff")) intent = "biggest_cliff";
    else throw ApiErrors.Failure.invalid(HELP);
    Call bound = new Call(intent, city, origin, destination, time, minutes);
    if (proposal != null && !bound.equals(proposal))
      throw ApiErrors.Failure.invalid(
          "I couldn’t verify the route or time. Check the stations and use a time like 09:30.");
    return bound;
  }
}
