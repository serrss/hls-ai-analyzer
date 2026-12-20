package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.play.Ladder;
import ai.hlsanalyzer.play.Ladder.Piece;
import ai.hlsanalyzer.play.Ladder.Quality;
import ai.hlsanalyzer.play.Network;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.IntToDoubleFunction;

/** Streams and connections for the simulated player. */
public final class Ladders {

  public static final String BASE = "https://cdn.example.com/v/";

  private Ladders() {}

  public static Ladder ladder(int first, Quality... qualities) {
    return new Ladder(List.of(qualities), first, List.of(), 0, false, false);
  }

  /** @param share how much of the declared bandwidth each segment needs */
  public static Quality quality(String name, double kbps, double segment, double length, IntToDoubleFunction share) {
    List<Piece> pieces = new ArrayList<>();
    for (int i = 0; i * segment < length - 1e-6; i++) {
      pieces.add(new Piece(i * segment, segment, kbps * 125 * segment * share.applyAsDouble(i)));
    }
    return new Quality(name, kbps, pieces);
  }

  public static Network steady(double kbps, double latency) {
    return new Network("steady", List.of(new Network.Span(60, kbps)), latency);
  }

  /** @param wild whether segments may be far above the declared bandwidth, and cut at any time */
  public static Ladder random(Random r, boolean wild) {
    List<Quality> all = new ArrayList<>();
    double kbps = 100 + r.nextInt(900);
    double segment = 1 + r.nextInt(19) / 2.0;
    double length = 10 + r.nextInt(170);
    for (int q = 1 + r.nextInt(6); q > 0; q--) {
      List<Piece> pieces = new ArrayList<>();
      for (double at = 0; at < length && pieces.size() < 100; ) {
        double seconds = wild && r.nextInt(3) == 0 ? 0.5 + r.nextInt(100) / 10.0 : segment;
        double share = wild && r.nextInt(8) == 0 ? r.nextDouble() * 6 : 0.3 + r.nextDouble() * 0.69;
        pieces.add(new Piece(at, seconds, kbps * 125 * seconds * share));
        at += seconds;
      }
      all.add(new Quality("q" + all.size(), kbps, pieces));
      kbps *= 1.2 + r.nextDouble() * 2;
    }
    return ladder(r.nextInt(all.size()), all.toArray(Quality[]::new));
  }

  public static Network randomNetwork(Random r) {
    List<Network.Span> spans = new ArrayList<>();
    for (int n = 1 + r.nextInt(8); n > 0; n--) {
      spans.add(new Network.Span(0.1 + r.nextInt(400) / 10.0, r.nextInt(5) == 0 ? 0 : Math.round(Math.exp(4 + r.nextDouble() * 6))));
    }
    return new Network("random", spans, r.nextInt(4) == 0 ? 0 : r.nextInt(60) / 100.0);
  }

  // ---------------------------------------------------------------- playlists

  public static Document document(String name, String... lines) {
    return new Document(URI.create(BASE + name), Fixtures.lines(lines));
  }

  /** @param attributes what follows BANDWIDTH, such as {@code RESOLUTION=640x360} */
  public static String variant(long bandwidth, String attributes, String uri) {
    return "#EXT-X-STREAM-INF:BANDWIDTH=" + bandwidth + (attributes.isEmpty() ? "" : "," + attributes) + "\n" + uri;
  }

  public static String sound(String group, String uri) {
    return "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"" + group + "\",NAME=\"" + group + "\",DEFAULT=YES" + (uri == null ? "" : ",URI=\"" + uri + "\"");
  }

  /** A media playlist whose segments have the same length and size. @param bytes negative when the playlist doesn't say */
  public static Document media(String name, int count, double seconds, long bytes) {
    List<String> lines = new ArrayList<>(List.of("#EXTM3U", "#EXT-X-VERSION:4", "#EXT-X-TARGETDURATION:" + (int) Math.ceil(seconds)));
    for (int i = 0; i < count; i++) {
      lines.add(String.format(Locale.ROOT, "#EXTINF:%.3f,", seconds));
      if (bytes >= 0) {
        lines.add("#EXT-X-BYTERANGE:" + bytes + "@0");
      }
      lines.add(name.replace(".m3u8", "") + "-" + i + ".ts");
    }
    lines.add("#EXT-X-ENDLIST");
    return document(name, lines.toArray(String[]::new));
  }
}
