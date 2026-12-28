package app.fivemore.service;

import app.fivemore.engine.ConnectionScanRouter;
import app.fivemore.engine.DepartureProfile;
import app.fivemore.engine.EarliestArrivalRouter.Request;
import app.fivemore.engine.Timetable;
import app.fivemore.engine.Timetable.Connection;
import app.fivemore.engine.Timetable.Stop;
import app.fivemore.engine.Timetable.Transfer;
import app.fivemore.service.SimulationApi.City;
import app.fivemore.service.SimulationApi.Station;
import app.fivemore.timetable.NycStudy.Source;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record Pilot(
    City city,
    Source source,
    Map<String, String> labels,
    Timetable timetable,
    ConnectionScanRouter router) {
  private record Input(
      String city,
      String date,
      String zone,
      String sha256,
      String version,
      Map<String, String> labels,
      String origin,
      String destination,
      List<JsonNode> walks,
      List<JsonNode> rides,
      String note) {
    Stop stop(String id) {
      if (labels.get(id) == null || labels.get(id).isBlank())
        throw new IllegalArgumentException("Unlabelled stop");
      return new Stop(id);
    }
  }

  static Instant epoch(LocalDate date, ZoneId zone) {
    return date.atTime(12, 0).atZone(zone).toInstant().minusSeconds(43200);
  }

  private static int seconds(JsonNode n) {
    if (!n.isIntegralNumber() || n.asLong() < 0 || n.asLong() > 172800)
      throw new IllegalArgumentException("Invalid seconds");
    return n.asInt();
  }

  static Pilot read(String id, byte[] payload) {
    var in = JsonMapper.shared().readValue(payload, Input.class);
    String zoneName =
        switch (id) {
          case "delhi" -> "Asia/Kolkata";
          case "tokyo" -> "Asia/Tokyo";
          case "zurich" -> "Europe/Zurich";
          default -> throw new IllegalArgumentException("Unknown pilot");
        };
    if (!id.equals(in.city)
        || !zoneName.equals(in.zone)
        || !in.sha256.matches("[0-9a-f]{64}")
        || in.version.isBlank()
        || in.note.isBlank()
        || in.origin.equals(in.destination)
        || in.walks.isEmpty()
        || in.rides.isEmpty()) throw new IllegalArgumentException("Invalid pilot manifest");
    var zone = ZoneId.of(zoneName);
    var day = LocalDate.parse(in.date);
    var zero = epoch(day, zone);
    var rides = new ArrayList<Connection>();
    for (var row : in.rides) {
      if (!row.isArray() || row.size() != 5) throw new IllegalArgumentException("Invalid ride");
      rides.add(
          new Connection(
              row.get(0).asString(),
              in.stop(row.get(1).asString()),
              in.stop(row.get(2).asString()),
              zero.plusSeconds(seconds(row.get(3))),
              zero.plusSeconds(seconds(row.get(4))),
              true,
              true));
    }
    var walks = new ArrayList<Transfer>();
    for (var row : in.walks) {
      if (!row.isArray() || row.size() != 3) throw new IllegalArgumentException("Invalid walk");
      walks.add(
          new Transfer(
              in.stop(row.get(0).asString()),
              in.stop(row.get(1).asString()),
              Duration.ofSeconds(seconds(row.get(2)))));
    }
    var origin = in.stop(in.origin);
    var destination = in.stop(in.destination);
    var start = day.atTime(7, 0).atZone(zone).toInstant();
    double[] originGeo =
        switch (id) {
          case "delhi" -> new double[] {28.4593, 77.0724};
          case "tokyo" -> new double[] {35.6836, 139.8644};
          case "zurich" -> new double[] {47.5003, 8.7238};
          default -> null;
        };
    double[] destGeo =
        switch (id) {
          case "delhi" -> new double[] {28.5708, 77.3261};
          case "tokyo" -> new double[] {35.6961, 139.7937};
          case "zurich" -> new double[] {47.3697, 8.5389};
          default -> null;
        };
    Double centerLat = originGeo != null ? (originGeo[0] + destGeo[0]) / 2.0 : null;
    Double centerLon = originGeo != null ? (originGeo[1] + destGeo[1]) / 2.0 : null;
    var city =
        new City(
            id,
            SimulationApi.NAMES.get(id),
            in.date,
            in.zone,
            SimulationApi.format(start, zone),
            120,
            600,
            300,
            (int) walks.getFirst().duration().toSeconds(),
            List.of(
                new Station(
                    in.origin,
                    in.labels.get(in.origin),
                    "origin",
                    originGeo != null ? originGeo[0] : null,
                    originGeo != null ? originGeo[1] : null),
                new Station(
                    in.destination,
                    in.labels.get(in.destination),
                    "destination",
                    destGeo != null ? destGeo[0] : null,
                    destGeo != null ? destGeo[1] : null)),
            in.note,
            centerLat,
            centerLon,
            originGeo != null,
            false);
    var table = new Timetable(rides, walks);
    var pilot =
        new Pilot(
            city,
            new Source(id, in.version, in.sha256),
            Map.copyOf(in.labels),
            table,
            new ConnectionScanRouter(table));
    if (pilot
            .profile(origin, destination, start, start.plusSeconds(21600), 120, 600, 300)
            .counts(1)
            .comparable()
        != 119) throw new IllegalArgumentException("Incomplete preset");
    return pilot;
  }

  String name(Stop stop) {
    return labels.get(stop.id());
  }

  DepartureProfile profile(
      Stop from, Stop to, Instant start, Instant end, int minutes, int access, int egress) {
    return DepartureProfile.simulate(
        router,
        new Request(from, to, start, end, Duration.ofSeconds(access), Duration.ofSeconds(egress)),
        minutes);
  }
}
