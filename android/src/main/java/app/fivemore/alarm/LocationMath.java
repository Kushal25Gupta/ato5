package app.fivemore.alarm;

/** Great-circle distance and realistic walking-time calculation for home-to-pickup coordinates. */
final class LocationMath {
  private static final double EARTH_RADIUS_METERS = 6_371_000.0;
  private static final double DETOUR_FACTOR = 1.25;
  private static final double WALK_SPEED_MPS = 1.35;

  private LocationMath() {}

  static double parseCoord(String raw, double min, double max, String label) {
    if (raw == null || raw.trim().isEmpty()) {
      throw new IllegalArgumentException("Enter " + label + ".");
    }
    final double value;
    try {
      value = Double.parseDouble(raw.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid number for " + label + ".");
    }
    if (!Double.isFinite(value) || value < min || value > max) {
      throw new IllegalArgumentException(
          label + " must be between " + (int) min + " and " + (int) max + ".");
    }
    return value;
  }

  static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
    double dLat = Math.toRadians(lat2 - lat1);
    double dLon = Math.toRadians(lon2 - lon1);
    double a =
        Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0)
                * Math.sin(dLon / 2.0);
    return 2.0
        * EARTH_RADIUS_METERS
        * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
  }

  /** Estimate street walking minutes (1.25x detour at 1.35 m/s, bounded 1–180 min). */
  static int walkMinutes(double straightMeters) {
    if (!Double.isFinite(straightMeters) || straightMeters <= 0.0) return 1;
    long seconds = Math.round((straightMeters * DETOUR_FACTOR) / WALK_SPEED_MPS);
    int mins = (int) Math.max(1L, Math.round(seconds / 60.0));
    return Math.min(180, mins);
  }
}
