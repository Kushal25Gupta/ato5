package app.fivemore.service;

import app.fivemore.service.ApiErrors.Failure;
import app.fivemore.timetable.Geo;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Polite, cached client for community-run Transitous (MOTIS 2) and optional self-hosted OSRM.
 *
 * <p>Requests one set of journey options per cache miss. Neither completeness nor actual operation
 * is implied. The operator must configure an appropriate deployment and User-Agent.
 */
final class TransitousClient {
  static final String SOURCES_URL = "https://transitous.org/sources/";
  private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;
  private static final int MAX_GEOCODE_CACHE = 256;
  private static final int MAX_PLAN_CACHE = 128;
  private static final Duration GEOCODE_TTL = Duration.ofHours(12);
  private static final Duration NOW_PLAN_TTL = Duration.ofSeconds(60);
  private static final Duration DATED_PLAN_TTL = Duration.ofMinutes(60);

  @FunctionalInterface
  interface Transport {
    String get(URI uri, String userAgent) throws IOException, InterruptedException;
  }

  record PlaceHit(
      String id,
      String name,
      String subtitle,
      String type,
      double lat,
      double lon,
      String country,
      String zone,
      List<String> modes) {}

  record LegData(
      String mode,
      String routeShortName,
      String routeLongName,
      String agencyName,
      String tripId,
      String fromName,
      String toName,
      Instant startTime,
      Instant endTime,
      long durationSeconds,
      double distanceMeters,
      boolean realTime) {}

  record ItineraryData(
      Instant startTime,
      Instant endTime,
      long durationSeconds,
      int transfers,
      List<LegData> legs) {}

  record RoadData(long durationSeconds, double distanceMeters, String source) {}

  record PlanData(
      List<ItineraryData> itineraries,
      RoadData road,
      boolean cached,
      Instant fetchedAt,
      String originZone) {}

  private record CacheEntry<T>(T value, Instant fetchedAt, Instant expiresAt) {}

  private final boolean enabled;
  private final String baseUrl;
  private final String userAgent;
  private final String osrmUrl;
  private final int dailyPlanLimit;
  private final Clock clock;
  private final Transport transport;
  private final JsonMapper json = JsonMapper.shared();
  private final Map<String, CacheEntry<List<PlaceHit>>> geocodeCache = lru(MAX_GEOCODE_CACHE);
  private final Map<String, CacheEntry<PlanData>> planCache = lru(MAX_PLAN_CACHE);
  private final Deque<Instant> recentPlans = new ArrayDeque<>();

  TransitousClient(
      boolean enabled,
      String baseUrl,
      String userAgent,
      String osrmUrl,
      int dailyPlanLimit,
      Clock clock,
      Transport transport) {
    this.enabled = enabled;
    this.baseUrl =
        trimSlash(baseUrl == null || baseUrl.isBlank() ? "https://api.transitous.org" : baseUrl);
    this.userAgent =
        userAgent == null || userAgent.isBlank()
            ? "ato5/0.13 (open-source local learning project; non-commercial)"
            : userAgent.strip();
    this.osrmUrl = osrmUrl == null || osrmUrl.isBlank() ? "" : trimSlash(osrmUrl);
    this.dailyPlanLimit = Math.max(1, dailyPlanLimit);
    this.clock = clock;
    this.transport = transport;
  }

  static Transport httpTransport() {
    HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    return (uri, ua) -> {
      HttpRequest req =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(20))
              .header("User-Agent", ua)
              .header("Accept", "application/json")
              .GET()
              .build();
      HttpResponse<InputStream> res = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream in = res.body()) {
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES)
          throw new IOException("Upstream response exceeded size limit.");
        if (res.statusCode() < 200 || res.statusCode() >= 300)
          throw new IOException("Upstream HTTP " + res.statusCode());
        return new String(bytes, StandardCharsets.UTF_8);
      }
    };
  }

  boolean enabled() {
    return enabled;
  }

  boolean hasOsrm() {
    return !osrmUrl.isEmpty();
  }

  synchronized int remainingBudget() {
    pruneBudget(clock.instant());
    return Math.max(0, dailyPlanLimit - recentPlans.size());
  }

  List<PlaceHit> geocode(String query, String lang) throws IOException, InterruptedException {
    requireEnabled();
    String clean = query == null ? "" : query.strip();
    if (clean.length() < 2 || clean.length() > 140)
      throw Failure.invalid("Type at least 2 characters for a city, town, station, or address.");
    String language =
        (lang == null || !lang.matches("[a-zA-Z]{2}")) ? "en" : lang.toLowerCase(Locale.ROOT);
    String key = language + ":" + clean.toLowerCase(Locale.ROOT);
    Instant now = clock.instant();
    synchronized (geocodeCache) {
      CacheEntry<List<PlaceHit>> hit = geocodeCache.get(key);
      if (hit != null && hit.expiresAt().isAfter(now)) return hit.value();
    }
    URI uri =
        URI.create(
            baseUrl + "/api/v1/geocode?text=" + encode(clean) + "&language=" + encode(language));
    String body = transport.get(uri, userAgent);
    List<PlaceHit> parsed = parsePlaces(body);
    synchronized (geocodeCache) {
      geocodeCache.put(key, new CacheEntry<>(parsed, now, now.plus(GEOCODE_TTL)));
    }
    return parsed;
  }

  PlanData plan(
      double fromLat,
      double fromLon,
      double toLat,
      double toLon,
      Instant startTime,
      int searchWindowSeconds,
      boolean datedQuery)
      throws IOException, InterruptedException {
    requireEnabled();
    if (!Geo.valid(fromLat, fromLon) || !Geo.valid(toLat, toLon))
      throw Failure.invalid("Provide valid origin and destination coordinates.");
    Instant now = clock.instant();
    // Cache exactly what the provider sees. A minute or a different entrance can change a trip.
    String from = String.format(Locale.ROOT, "%.6f,%.6f", fromLat, fromLon);
    String to = String.format(Locale.ROOT, "%.6f,%.6f", toLat, toLon);
    String key = from + "->" + to + "@" + startTime + ":" + searchWindowSeconds + ":" + datedQuery;
    synchronized (planCache) {
      CacheEntry<PlanData> hit = planCache.get(key);
      if (hit != null && hit.expiresAt().isAfter(now)) {
        return new PlanData(
            hit.value().itineraries(),
            hit.value().road(),
            true,
            hit.fetchedAt(),
            hit.value().originZone());
      }
    }
    synchronized (this) {
      pruneBudget(now);
      if (recentPlans.size() >= dailyPlanLimit) {
        throw new Failure(
            429,
            "BUDGET_REACHED",
            "Daily community Transitous request budget reached on this server. Wait for cached"
                + " routes or retry later.");
      }
      recentPlans.addLast(now);
    }

    String url =
        baseUrl
            + "/api/v5/plan?fromPlace="
            + encode(from)
            + "&toPlace="
            + encode(to)
            + "&time="
            + encode(startTime.toString())
            + "&timetableView=true&numItineraries=25&searchWindow="
            + searchWindowSeconds
            + "&directModes=CAR&maxDirectTime=7200";
    String body = transport.get(URI.create(url), userAgent);
    PlanData parsed = parsePlan(body, now);

    // Optional self-hosted OSRM override if configured by operator.
    RoadData road = parsed.road();
    if (!osrmUrl.isEmpty()) {
      RoadData osrm = fetchOsrm(fromLat, fromLon, toLat, toLon);
      if (osrm != null) road = osrm;
    }
    PlanData finalData = new PlanData(parsed.itineraries(), road, false, now, parsed.originZone());
    Duration ttl = datedQuery ? DATED_PLAN_TTL : NOW_PLAN_TTL;
    synchronized (planCache) {
      planCache.put(key, new CacheEntry<>(finalData, now, now.plus(ttl)));
    }
    return finalData;
  }

  private RoadData fetchOsrm(double fromLat, double fromLon, double toLat, double toLon) {
    try {
      String url =
          String.format(
              Locale.ROOT,
              "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=false",
              osrmUrl,
              fromLon,
              fromLat,
              toLon,
              toLat);
      String body = transport.get(URI.create(url), userAgent);
      JsonNode root = json.readTree(body);
      JsonNode routes = root.path("routes");
      if (routes.isArray() && !routes.isEmpty()) {
        JsonNode first = routes.get(0);
        long dur = Math.round(first.path("duration").asDouble(0));
        double dist = first.path("distance").asDouble(0);
        if (dur > 0 && dur <= 21600) return new RoadData(dur, dist, "OSRM");
      }
    } catch (Exception ignored) {
      /* Fall back cleanly to Transitous CAR routing if self-hosted OSRM is unreachable. */
    }
    return null;
  }

  private List<PlaceHit> parsePlaces(String body) {
    JsonNode arr = json.readTree(body);
    if (!arr.isArray()) return List.of();
    List<PlaceHit> out = new ArrayList<>();
    for (JsonNode n : arr) {
      String name = n.path("name").asString("").strip();
      if (name.isEmpty()) continue;
      double lat = n.path("lat").asDouble(Double.NaN);
      double lon = n.path("lon").asDouble(Double.NaN);
      if (!Geo.valid(lat, lon)) continue;
      String id = n.path("id").asString("");
      String type = n.path("type").asString("PLACE");
      String country = n.path("country").asString("");
      String tz = n.path("tz").asString("");
      LinkedHashSet<String> areaNames = new LinkedHashSet<>();
      JsonNode areas = n.path("areas");
      if (areas.isArray()) {
        // Prefer more specific areas first, then country/region.
        List<JsonNode> list = new ArrayList<>();
        areas.forEach(list::add);
        list.sort((a, b) ->
            Double.compare(b.path("adminLevel").asDouble(0), a.path("adminLevel").asDouble(0)));
        for (JsonNode a : list) {
          String an = a.path("name").asString("").strip();
          if (!an.isEmpty() && !an.equalsIgnoreCase(name)) {
            areaNames.add(an);
            if (areaNames.size() >= 3) break;
          }
        }
      }
      if (areaNames.isEmpty() && !country.isEmpty()) areaNames.add(country);
      List<String> modes = new ArrayList<>();
      JsonNode mNode = n.path("modes");
      if (mNode.isArray()) {
        for (JsonNode m : mNode) {
          String mv = m.asString("").strip();
          if (!mv.isEmpty()) modes.add(mv);
        }
      }
      out.add(
          new PlaceHit(
              id,
              name,
              String.join(", ", areaNames),
              type,
              lat,
              lon,
              country,
              tz,
              List.copyOf(modes)));
      if (out.size() >= 10) break;
    }
    return List.copyOf(out);
  }

  private PlanData parsePlan(String body, Instant fetchedAt) {
    JsonNode root = json.readTree(body);
    List<ItineraryData> itineraries = new ArrayList<>();
    JsonNode itinNodes = root.path("itineraries");
    if (!itinNodes.isArray()) throw new IllegalArgumentException("Missing itinerary list");
    String originZone = "";
    itinerary:
    for (JsonNode it : itinNodes) {
      Instant start = parseInstant(it.path("startTime").asString(""));
      Instant end = parseInstant(it.path("endTime").asString(""));
      if (start == null
          || end == null
          || !end.isAfter(start)
          || it.path("cancelled").asBoolean(false)) continue;
      long dur = Duration.between(start, end).toSeconds();
      int transfers = it.path("transfers").asInt(0);
      List<LegData> legs = new ArrayList<>();
      JsonNode legNodes = it.path("legs");
      Instant previous = start;
      if (legNodes.isArray()) {
        for (JsonNode l : legNodes) {
          Instant ls = parseInstant(l.path("startTime").asString(""));
          Instant le = parseInstant(l.path("endTime").asString(""));
          // A missing or cancelled transfer invalidates the whole journey, not just that leg.
          if (ls == null
              || le == null
              || ls.isBefore(previous)
              || le.isBefore(ls)
              || le.isAfter(end)
              || l.path("mode").asString("").isBlank()
              || l.path("cancelled").asBoolean(false)
              || l.path("from").path("cancelled").asBoolean(false)
              || l.path("to").path("cancelled").asBoolean(false)) continue itinerary;
          previous = le;
          legs.add(
              new LegData(
                  l.path("mode").asString("WALK").toUpperCase(Locale.ROOT),
                  l.path("routeShortName").asString("").strip(),
                  l.path("routeLongName").asString("").strip(),
                  l.path("agencyName").asString("").strip(),
                  l.path("tripId").asString("").strip(),
                  l.path("from").path("name").asString("").strip(),
                  l.path("to").path("name").asString("").strip(),
                  ls,
                  le,
                  Duration.between(ls, le).toSeconds(),
                  l.path("distance").asDouble(0.0),
                  l.path("realTime").asBoolean(false)));
        }
      }
      if (!legs.isEmpty()) {
        if (originZone.isEmpty()) originZone = legNodes.get(0).path("from").path("tz").asString("");
        itineraries.add(new ItineraryData(start, end, dur, transfers, List.copyOf(legs)));
      }
    }
    RoadData road = null;
    JsonNode directNodes = root.path("direct");
    if (directNodes.isArray()) {
      for (JsonNode d : directNodes) {
        JsonNode legs = d.path("legs");
        boolean isCar = false;
        double dist = 0.0;
        if (legs.isArray()) {
          for (JsonNode l : legs) {
            if ("CAR".equalsIgnoreCase(l.path("mode").asString(""))) isCar = true;
            dist += l.path("distance").asDouble(0.0);
          }
        }
        long dur = d.path("duration").asLong(0);
        if (isCar && dur > 0 && dur <= 21600) {
          if (road == null || dur < road.durationSeconds()) {
            road = new RoadData(dur, dist, "TRANSITOUS_CAR");
          }
        }
      }
    }
    return new PlanData(List.copyOf(itineraries), road, false, fetchedAt, originZone);
  }

  private void requireEnabled() {
    if (!enabled) {
      throw new Failure(
          503,
          "WORLD_DISABLED",
          "Worldwide Transitous lookups are disabled on this server. Restart with"
              + " ATO5_TRANSITOUS_ENABLED=true, or enter a manual schedule.");
    }
  }

  private void pruneBudget(Instant now) {
    Instant cutoff = now.minus(Duration.ofHours(24));
    while (!recentPlans.isEmpty() && recentPlans.peekFirst().isBefore(cutoff)) {
      recentPlans.removeFirst();
    }
  }

  private static Instant parseInstant(String raw) {
    if (raw == null || raw.isBlank()) return null;
    try {
      return Instant.parse(raw.strip());
    } catch (Exception e) {
      return null;
    }
  }

  private static String encode(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  private static String trimSlash(String s) {
    String clean = s.strip();
    while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
    return clean;
  }

  private static <T> Map<String, CacheEntry<T>> lru(int max) {
    return new LinkedHashMap<>(32, 0.75f, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<String, CacheEntry<T>> eldest) {
        return size() > max;
      }
    };
  }
}
