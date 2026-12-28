package app.fivemore.service;

import java.io.IOException;
import java.util.List;

/** Narrow language boundary. A provider can propose one read-only operation, never a journey. */
interface AskModel {
  record Call(
      String name, String city, String origin, String destination, String time, Integer minutes) {}

  @FunctionalInterface
  interface Speaker {
    String explain(List<String> verifiedSentences) throws IOException, InterruptedException;
  }

  record Selection(Call call, Speaker speaker) {}

  Selection select(String question, AskApi.Route current, List<SimulationApi.City> cities)
      throws IOException, InterruptedException;
}
