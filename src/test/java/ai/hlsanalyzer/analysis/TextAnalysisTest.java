package ai.hlsanalyzer.analysis;

import static ai.hlsanalyzer.testutil.Fixtures.codes;
import static ai.hlsanalyzer.testutil.Fixtures.lines;
import static ai.hlsanalyzer.testutil.Fixtures.single;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisOptions.Profile;
import ai.hlsanalyzer.analysis.TextAnalysis.Document;
import ai.hlsanalyzer.analysis.TextAnalysis.Link;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.Fetcher;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.testutil.AppleStream;
import ai.hlsanalyzer.testutil.DrmMedia;
import ai.hlsanalyzer.testutil.MapFetcher;
import ai.hlsanalyzer.validate.Finding;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** {@link TextAnalysis} must say what {@link Analyzer} says about the same playlists, except for what only a server can tell. */
class TextAnalysisTest {

  private static final String D = AppleStream.BASE;
  private static final URI MASTER = URI.create(D + "master.m3u8");
  private static final Instant NOW = Instant.parse("2026-03-01T12:00:00Z");

  private static final String MEDIA = lines("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXTINF:6,", "a.ts",
      "#EXT-X-ENDLIST");
  private static final String TWO_VARIANTS = lines("#EXTM3U", "#EXT-X-VERSION:3",
      "#EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS=\"avc1.4d401e,mp4a.40.2\",RESOLUTION=640x360", "low.m3u8",
      "#EXT-X-STREAM-INF:BANDWIDTH=3000000,CODECS=\"avc1.64001f,mp4a.40.2\",RESOLUTION=1280x720", "high.m3u8");

  private static URI uri(String name) {
    return URI.create(D + name);
  }

  private static AnalysisReport check(String master, Document... others) {
    return TextAnalysis.check(new Document(MASTER, master), List.of(others), Profile.NONE, NOW, "1.0");
  }

  /** Checks a stream in both ways and compares. Playlists that are not in {@code files} answer with HTTP 404. */
  private static AnalysisReport same(Map<String, String> files, String top, Profile profile) throws FetchException {
    MapFetcher net = new MapFetcher();
    files.forEach((name, text) -> net.ok(D + name, text));
    AnalysisReport expected = analyze(net, top, profile);

    List<Document> others = new ArrayList<>();
    for (Link l : TextAnalysis.links(files.get(top), uri(top))) {
      String text = files.get(l.uri().toString().replace(D, ""));
      others.add(new Document(l.uri(), l.uri(), text, text == null ? "HTTP 404" : null));
    }
    AnalysisReport r = TextAnalysis.check(new Document(uri(top), files.get(top)), others, profile, NOW, "1.0");
    assertEquals(expected.findings(), r.findings());
    assertEquals(expected.playlists(), r.playlists());
    assertEquals(expected.counts(), r.counts());
    assertEquals(expected.status(), r.status());
    assertEquals(expected.playlistType(), r.playlistType());
    assertEquals(expected.url(), r.url());
    assertEquals(expected.notes().stream().map(n -> n.replace(" (--profile apple)", "")).toList(), r.notes());
    return r;
  }

  private static AnalysisReport analyze(MapFetcher net, String top, Profile profile) throws FetchException {
    Fetcher fetcher = new Fetcher() {
      @Override
      public Response get(URI uri, String range, long maxBytes) throws FetchException {
        return net.get(uri, range, maxBytes);
      }

      @Override
      public Instant now() {
        return NOW;
      }
    };
    return new Analyzer(fetcher, new SegmentChecker(fetcher, null), new AnalysisOptions(AnalysisOptions.VariantMode.ALL, 0, 1, 0,
        profile), null).analyze(uri(top));
  }

  // ---------------------------------------------------------------- the same as with a server

  static List<Path> playlists() throws IOException {
    List<Path> out = new ArrayList<>();
    for (String dir : List.of("site/samples", "src/test/resources")) {
      try (Stream<Path> all = Files.walk(Path.of(dir))) {
        all.filter(p -> p.toString().endsWith(".m3u8")).sorted().forEach(out::add);
      }
    }
    return out;
  }

  @ParameterizedTest
  @MethodSource("playlists")
  void saysTheSameAsTheAnalyzer(Path playlist) throws Exception {
    Map<String, String> files = new HashMap<>();
    try (Stream<Path> folder = Files.list(playlist.getParent())) {
      for (Path p : folder.filter(p -> p.toString().endsWith(".m3u8")).toList()) {
        files.put(p.getFileName().toString(), Files.readString(p));
      }
    }
    for (Profile profile : Profile.values()) {
      same(files, playlist.getFileName().toString(), profile);
    }
  }

  @Test
  void playlistsThatDontFitTogether() throws Exception {
    AppleStream s = new AppleStream()
        .file("audio.m3u8", AppleStream.ranges(4, 64_000, 64_000).replace("DURATION:6", "DURATION:4"))
        .file("subs.m3u8", "<html>")
        .change("540.m3u8", "#EXT-X-ENDLIST", "#EXT-X-DISCONTINUITY\n#EXTINF:8,\nb.ts\n#EXTINF:8,\nc.ts\n#EXT-X-ENDLIST")
        .change("540.m3u8", "DURATION:6", "DURATION:8")
        .change("1080.m3u8", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-KEY:METHOD=AES-128,URI=\"key?id=1\"")
        .change("1080-high.m3u8", "BYTERANGE:", "BYTERANGE:1")
        .change("pictures-540.m3u8", "#EXT-X-I-FRAMES-ONLY\n", "");
    s.file("234.m3u8", s.text("master.m3u8"));
    List<String> found = codes(same(s.files(), "master.m3u8", Profile.APPLE).findings());
    for (String code : List.of("NOT_A_PLAYLIST_RESPONSE", "VARIANT_NOT_MEDIA_PLAYLIST", "IFRAME_PLAYLIST_NOT_IFRAMES_ONLY",
        "VARIANT_DURATION_MISMATCH", "VARIANT_DISCONTINUITIES_DIFFER", "VARIANT_TARGET_DURATIONS_DIFFER",
        "RENDITION_DURATION_MISMATCH", "SEC_VARIANTS_PARTLY_ENCRYPTED", "APPLE_TARGET_DURATIONS_DIFFER",
        "APPLE_BANDWIDTH_INACCURATE")) {
      assertTrue(found.contains(code), code + " is not in " + found);
    }
  }

  @ParameterizedTest
  @EnumSource(Profile.class)
  void oneLiveVariant(Profile profile) throws Exception {
    AppleStream s = new AppleStream().change("540.m3u8", "#EXT-X-PLAYLIST-TYPE:VOD\n", "").change("540.m3u8", "#EXT-X-ENDLIST\n", "");
    single(same(s.files(), "master.m3u8", profile).findings(), "VARIANTS_LIVE_MISMATCH");
  }

  /** The key is next to the playlist, so after the redirect it comes over http. */
  @Test
  void urisAreRelativeToWhereARedirectLeads() throws Exception {
    String media = MEDIA.replace("#EXTINF", "#EXT-X-KEY:METHOD=AES-128,URI=\"key?id=1\"\n#EXTINF");
    URI moved = URI.create("http://cdn.example.com/other/low.m3u8");
    AnalysisReport r = check(TWO_VARIANTS, new Document(uri("low.m3u8"), moved, media, null), new Document(uri("high.m3u8"), media));
    assertEquals(moved.toString(), single(r.findings(), "SEC_KEY_OVER_HTTP").source());
    assertEquals(moved.toString(), r.playlists().get(1).uri());

    MapFetcher net = new MapFetcher().ok(MASTER.toString(), TWO_VARIANTS).ok(D + "high.m3u8", media).respond(D + "low.m3u8",
        c -> new Response(c.uri(), moved, 200, media.getBytes(StandardCharsets.UTF_8), MapFetcher.M3U8, 1, false));
    assertEquals(analyze(net, "master.m3u8", Profile.NONE).findings().stream()
        .filter(f -> !f.code().equals("SEC_REDIRECT_TO_HTTP")).toList(), r.findings());
  }

  // ---------------------------------------------------------------- what the caller passes in

  @Test
  void playlistsThatWereNotGiven() {
    AnalysisReport r = check(TWO_VARIANTS, new Document(uri("high.m3u8"), MEDIA));
    assertEquals(List.of("1 of 2 media playlists were not loaded, so they were not checked."), r.notes());
    assertEquals(List.of("master", "variant"), r.playlists().stream().map(PlaylistReport::role).toList());
    assertEquals(List.of(), r.findings());
  }

  @Test
  void aPlaylistThatCouldNotBeLoaded() {
    AnalysisReport r = check(TWO_VARIANTS, new Document(uri("low.m3u8"), MEDIA),
        new Document(uri("high.m3u8"), uri("high.m3u8"), null, "HTTP 404"));
    Finding f = single(r.findings(), "PLAYLIST_UNREACHABLE");
    assertEquals("The variant playlist " + D + "high.m3u8 returned HTTP 404.", f.message());
    assertEquals(MASTER.toString(), f.source());
    assertEquals(6, f.line());
    assertEquals("HTTP 404", r.playlists().get(2).error());
    assertEquals(List.of(), r.notes());
  }

  @Test
  void somethingThatIsNotAPlaylist() throws Exception {
    AnalysisReport r = same(Map.of("page.m3u8", "<html>\nhttp://10.0.0.1/a.ts\n"), "page.m3u8", Profile.APPLE);
    assertEquals(AnalysisReport.Status.FAIL, r.status());
    assertEquals("not an HLS playlist (no #EXTM3U)", r.playlists().get(0).error());
  }

  @Test
  void variablesComeFromTheMasterPlaylist() {
    String media = MEDIA.replace("VERSION:3", "VERSION:11\n#EXT-X-DEFINE:IMPORT=\"cdn\"").replace("a.ts", "{$cdn}/a.ts");
    String master = TWO_VARIANTS.replace("VERSION:3", "VERSION:11\n#EXT-X-DEFINE:NAME=\"cdn\",VALUE=\"http://10.0.0.1\"");
    Document low = new Document(uri("low.m3u8"), media);
    assertEquals(List.of("SEC_MIXED_CONTENT", "SEC_PRIVATE_ADDRESS"), codes(check(master, low).findings()), "the value is used");
    assertEquals(List.of("UNDEFINED_VARIABLE"), codes(check(TWO_VARIANTS, low).findings()));
  }

  @Test
  void timeAndVersion() {
    Document d = new Document(uri("a.m3u8"), MEDIA.replace("a.ts", "a.ts?Expires=" + NOW.getEpochSecond()));
    AnalysisReport before = TextAnalysis.check(d, List.of(), Profile.NONE, NOW.minusSeconds(3600), "1.2.3");
    assertEquals(List.of(), before.findings());
    assertEquals("1.2.3", before.version());
    assertEquals(NOW.minusSeconds(3600), before.startedAt());
    assertEquals(List.of("SEC_TOKEN_EXPIRED"),
        codes(TextAnalysis.check(d, List.of(), Profile.NONE, NOW.plusSeconds(3600), "1.2.3").findings()));
  }

  // ---------------------------------------------------------------- links

  @Test
  void linksOfAMasterPlaylist() {
    String master = AppleStream.master(AppleStream.AUDIO, AppleStream.SUBTITLES, AppleStream.V540, AppleStream.V540, AppleStream.PICTURES);
    List<Link> links = TextAnalysis.links(master, URI.create("https://cdn.example.com/x/master.m3u8"));
    assertEquals(List.of("variant", "audio", "subtitles", "iframe"), links.stream().map(Link::role).toList(), "each playlist once");
    assertEquals(new Link("audio", "English (aac)", URI.create("https://cdn.example.com/x/audio.m3u8")), links.get(1));
  }

  @Test
  void nothingToLoad() {
    assertEquals(List.of(), TextAnalysis.links(MEDIA, MASTER));
    assertEquals(List.of(), TextAnalysis.links("", MASTER));
    assertEquals(List.of(), TextAnalysis.links(TWO_VARIANTS.replace("#EXTM3U", "<html>"), MASTER));
  }

  @Test
  void noMorePlaylistsThanTheAnalyzerLoads() {
    StringBuilder master = new StringBuilder("#EXTM3U\n");
    for (int i = 0; i <= Analyzer.MAX_PLAYLISTS; i++) {
      master.append("#EXT-X-STREAM-INF:BANDWIDTH=1000\n").append(i).append(".m3u8\n");
    }
    assertEquals(Analyzer.MAX_PLAYLISTS, TextAnalysis.links(master.toString(), MASTER).size());
  }

  @Test
  void drmSystemsAndKeysAreCheckedInBothWays() throws FetchException {
    String widevine = DrmMedia.widevineKey("SAMPLE-AES", DrmMedia.widevine("cbcs", DrmMedia.KEY_A));
    String media = lines("#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-TARGETDURATION:6", DrmMedia.fairPlayKey("SAMPLE-AES"), widevine,
        DrmMedia.playReadyKey("SAMPLE-AES", DrmMedia.playReady("AESCBC", DrmMedia.KEY_B)), "#EXT-X-MAP:URI=\"init.mp4\"",
        "#EXTINF:6,", "a.m4s", "#EXT-X-ENDLIST");
    AnalysisReport r = same(Map.of("master.m3u8", TWO_VARIANTS.replace("#EXT-X-VERSION:3",
            "#EXT-X-VERSION:6\n" + widevine.replace("EXT-X-KEY", "EXT-X-SESSION-KEY")), "low.m3u8", media, "high.m3u8", MEDIA),
        "master.m3u8", Profile.NONE);
    assertEquals(Arrays.asList(List.of("Widevine"), List.of("FairPlay", "PlayReady", "Widevine"), null),
        r.playlists().stream().map(PlaylistReport::drm).toList());
    Finding f = single(r.findings(), "DRM_KEY_IDS_DIFFER");
    assertEquals(D + "low.m3u8", f.source());
    assertEquals(6, f.line());
  }
}
