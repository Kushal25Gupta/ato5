package app.fivemore.alarm;

final class LocationMathTest {
  public static void main(String[] args) {
    double meters = LocationMath.haversineMeters(20.2660, 76.3800, 20.2690, 76.3810);
    if (meters < 320.0 || meters > 380.0) {
      throw new AssertionError("Expected ~348m, got " + meters);
    }
    int mins = LocationMath.walkMinutes(meters);
    if (mins < 4 || mins > 7) {
      throw new AssertionError("Expected 5-6 walk minutes, got " + mins);
    }
    if (LocationMath.walkMinutes(0) != 1 || LocationMath.walkMinutes(100_000) != 180) {
      throw new AssertionError("Walk minute clamping failed");
    }
    boolean threw = false;
    try {
      LocationMath.parseCoord("95.0", -90.0, 90.0, "Home latitude");
    } catch (IllegalArgumentException expected) {
      threw = true;
    }
    if (!threw) throw new AssertionError("Out-of-range latitude must fail");
    System.out.println("LocationMathTest passed");
  }
}
