package app.fivemore.timetable;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Great-circle distance, walking-time estimation, and nearest-stop spatial lookup. */
public final class Geo {
  private static final double EARTH_RADIUS_METERS = 6_371_000.0;
  private static final double DETOUR_FACTOR = 1.25;
  private static final double WALK_SPEED_MPS = 1.35;

  private Geo() {}

  public record StopPoint(String id, String name, double lat, double lon) {}

  public record NearbyStop(
      String id, String name, double lat, double lon, int distanceMeters, int walkSeconds) {}

  public static boolean valid(double lat, double lon) {
    return Double.isFinite(lat)
        && Double.isFinite(lon)
        && lat >= -90.0
        && lat <= 90.0
        && lon >= -180.0
        && lon <= 180.0;
  }

  public static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
    double dLat = Math.toRadians(lat2 - lat1);
    double dLon = Math.toRadians(lon2 - lon1);
    double a =
        Math.sin(dLat / 2) * Math.sin(dLat / 2)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2)
                * Math.sin(dLon / 2);
    return 2.0 * EARTH_RADIUS_METERS * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
  }

  /** Estimate street walking seconds (1.25x grid detour at 1.35 m/s, bounded 60–3600 s). */
  public static int walkSeconds(double straightMeters) {
    if (!Double.isFinite(straightMeters) || straightMeters <= 0.0) return 60;
    long raw = Math.round((straightMeters * DETOUR_FACTOR) / WALK_SPEED_MPS);
    return (int) Math.max(60L, Math.min(3600L, raw));
  }

  public static List<NearbyStop> nearest(
      Collection<StopPoint> stops, double lat, double lon, int limit, double maxMeters) {
    if (!valid(lat, lon)) throw new IllegalArgumentException("Invalid latitude or longitude");
    int cap = Math.max(1, Math.min(limit, 25));
    return stops.stream()
        .filter(s -> valid(s.lat(), s.lon()))
        .map(
            s -> {
              double dist = haversineMeters(lat, lon, s.lat(), s.lon());
              return new NearbyStop(
                  s.id(),
                  s.name(),
                  s.lat(),
                  s.lon(),
                  (int) Math.round(dist),
                  walkSeconds(dist));
            })
        .filter(s -> s.distanceMeters() <= maxMeters)
        .sorted(
            Comparator.comparingInt(NearbyStop::distanceMeters)
                .thenComparing(NearbyStop::name))
        .limit(cap)
        .toList();
  }
}
