package app.fivemore.timetable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipFile;

/** Local GTFS ZIP reader. Only requested entries are read, never extracted to disk. */
final class GtfsZip implements AutoCloseable {
  private final ZipFile zip;
  private final String digest;

  GtfsZip(Path path) throws IOException {
    if (Files.size(path) > 100_000_000L) throw new IOException("Feed exceeds 100 MB");
    try (var in = Files.newInputStream(path)) {
      var sha = MessageDigest.getInstance("SHA-256");
      var buf = new byte[65536];
      for (int n; (n = in.read(buf)) != -1; ) sha.update(buf, 0, n);
      digest = HexFormat.of().formatHex(sha.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    zip = new ZipFile(path.toFile());
    long total = 0;
    var names = new HashSet<String>();
    for (var entry : java.util.Collections.list(zip.entries())) {
      if (!names.add(entry.getName())
          || entry.getSize() < 0
          || entry.getSize() > 200_000_000L
          || (total += entry.getSize()) > 300_000_000L) {
        zip.close();
        throw new IOException("Duplicate or oversized GTFS entry: " + entry.getName());
      }
    }
  }

  String digest() {
    return digest;
  }

  boolean has(String name) {
    return zip.getEntry(name + ".txt") != null;
  }

  @Override
  public void close() throws IOException {
    zip.close();
  }

  record Row(List<String> header, List<String> fields) {
    String get(String field) {
      int i = header.indexOf(field);
      return i < 0 ? "" : fields.get(i).strip();
    }

    String require(String field) {
      String s = get(field);
      if (s.isEmpty()) throw new IllegalArgumentException("Missing " + field);
      return s;
    }
  }

  void rows(String name, Consumer<Row> consume) throws IOException {
    var entry = zip.getEntry(name + ".txt");
    if (entry == null) throw new IOException("Missing " + name + ".txt");
    int line = 1;
    try (var reader =
        new BufferedReader(
            new InputStreamReader(
                zip.getInputStream(entry), StandardCharsets.UTF_8.newDecoder()))) {
      var first = reader.readLine();
      if (first == null) throw new IOException("Empty " + name);
      var header = csv(first.replaceFirst("^\uFEFF", "")).stream().map(String::strip).toList();
      if (new HashSet<>(header).size() != header.size())
        throw new IllegalArgumentException("Duplicate column");
      for (String raw; (raw = reader.readLine()) != null; ) {
        line++;
        if (raw.isBlank()) continue;
        var fields = csv(raw);
        if (fields.size() != header.size()) throw new IllegalArgumentException("Wrong field count");
        consume.accept(new Row(header, fields));
      }
    } catch (RuntimeException e) {
      throw new IOException(name + ".txt:" + line + ": " + e.getMessage(), e);
    }
  }

  // GTFS fields cannot contain line breaks. Commas and doubled quotes are legal inside quotes.
  static List<String> csv(String line) {
    if (line.indexOf('"') < 0) return List.of(line.split(",", -1));
    var fields = new ArrayList<String>();
    int i = 0;
    while (true) {
      if (i < line.length() && line.charAt(i) == '"') {
        i++;
        var value = new StringBuilder();
        while (true) {
          int end = line.indexOf('"', i);
          if (end < 0) throw new IllegalArgumentException("Unclosed quote");
          value.append(line, i, end);
          i = end + 1;
          if (i == line.length() || line.charAt(i) != '"') break;
          value.append('"');
          i++;
        }
        fields.add(value.toString());
      } else {
        int end = line.indexOf(',', i);
        if (end < 0) end = line.length();
        String value = line.substring(i, end);
        if (value.indexOf('"') >= 0) throw new IllegalArgumentException("Unexpected quote");
        fields.add(value);
        i = end;
      }
      if (i == line.length()) return fields;
      if (line.charAt(i++) != ',') throw new IllegalArgumentException("Missing delimiter");
    }
  }
}
