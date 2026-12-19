package ai.hlsanalyzer.testutil;

import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.Analyzer;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.validate.Finding;
import java.net.URI;
import java.util.List;

/** A master playlist with content steering, its variants and its steering server, all in memory. */
public final class SteeredStream {

  public static final String MASTER = "https://example.com/video/master.m3u8";
  public static final String SERVER = "https://steer.example.com/manifest";
  public static final String MEDIA = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXT-X-ENDLIST\n";

  private final MapFetcher net = new MapFetcher();
  private final StringBuilder lines = new StringBuilder("#EXTM3U\n");
  private String address = MASTER;

  /** With EXT-X-CONTENT-STEERING and the manifest {@code json} on the usual server. */
  public static SteeredStream with(String json) {
    SteeredStream s = new SteeredStream().line("#EXT-X-CONTENT-STEERING:SERVER-URI=\"" + SERVER + "\"");
    s.net.ok(SERVER, json);
    return s;
  }

  public SteeredStream at(String master) {
    address = master;
    return this;
  }

  public SteeredStream line(String line) {
    lines.append(line).append('\n');
    return this;
  }

  /** A variant whose playlist can be loaded. */
  public SteeredStream variant(String pathway, String uri, String attributes) {
    line("#EXT-X-STREAM-INF:BANDWIDTH=1280000,CODECS=\"avc1.4d401f\",PATHWAY-ID=\"" + pathway + "\""
        + (attributes.isEmpty() ? "" : "," + attributes));
    line(uri);
    return serves(uri);
  }

  public SteeredStream serves(String uri) {
    net.ok(Uris.resolve(URI.create(address), uri).toString(), MEDIA);
    return this;
  }

  public MapFetcher net() {
    return net;
  }

  public List<Finding> findings(AnalysisOptions.VariantMode variants) throws Exception {
    net.ok(address, lines.toString());
    return new Analyzer(net, new SegmentChecker(net, null), new AnalysisOptions(variants, 0), null)
        .analyze(URI.create(address)).findings();
  }

  /** Only what is about steering. */
  public List<Finding> findings() throws Exception {
    return findings(AnalysisOptions.VariantMode.ALL).stream().filter(f -> f.code().startsWith("STEERING_")).toList();
  }
}
