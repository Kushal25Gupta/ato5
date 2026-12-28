package app.fivemore.service;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Ato5 {
  public static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("snapshot")) {
      SnapshotStore.command(args);
      return;
    }
    if (args.length > 0 && args[0].equals("replay")) {
      ReplayArchive.command(args);
      return;
    }
    if (args.length > 0 && args[0].equals("delivery")) {
      ReplayDelivery.command(args);
      return;
    }
    if (args.length > 0 && args[0].equals("batch")) {
      BatchCommand.run(args);
      return;
    }
    SpringApplication.run(Ato5.class, args);
  }
}
