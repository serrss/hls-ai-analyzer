package ai.hlsanalyzer.security;

import ai.hlsanalyzer.fetch.NetworkPolicy;
import ai.hlsanalyzer.fetch.Response;
import ai.hlsanalyzer.playlist.DateRange;
import ai.hlsanalyzer.playlist.IFrameVariant;
import ai.hlsanalyzer.playlist.Key;
import ai.hlsanalyzer.playlist.MediaSegment;
import ai.hlsanalyzer.playlist.Playlist;
import ai.hlsanalyzer.playlist.Tag;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.playlist.Variant;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Security checks: can the stream be read, replaced or replayed by someone who shouldn't, and does
 * it expose secrets? They are passive. They only look at playlists and responses the analysis
 * fetches anyway, and never send an extra request or try anything against the server.
 *
 * <p>None is an ERROR: a stream with these problems may still play, and the default
 * {@code --fail-on error} keeps its meaning. No message ever contains a credential it found.
 */
public final class SecurityValidator {

  private static final String RFC = "RFC 8216 §10";
  private static final Duration CERTIFICATE_WARNING = Duration.ofDays(14);
  private static final Duration LONG_LIVED = Duration.ofDays(7);
  /** Clock differences between this machine and a CDN don't count as an expired token. */
  private static final Duration CLOCK_SKEW = Duration.ofMinutes(5);

  private static final Set<String> URI_TAGS = Set.of("EXT-X-MEDIA", "EXT-X-MAP", "EXT-X-PART", "EXT-X-PRELOAD-HINT",
      "EXT-X-RENDITION-REPORT", "EXT-X-SESSION-DATA");
  private static final Set<String> KEY_TAGS = Set.of("EXT-X-KEY", "EXT-X-SESSION-KEY");
  /** Schemes that make a player or a server-side tool read local files, open sockets or run code. */
  private static final Pattern DANGEROUS_SCHEME = Pattern.compile(
      "(file|ftp|gopher|smb|javascript|vbscript|concat|concatf|subfile|crypto|pipe|fd|tcp|udp|unix|rtp):.*",
      Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  /** {@code scheme://user:password@} or {@code //user@}. */
  private static final Pattern USER_INFO = Pattern.compile("^\\s*(?:[A-Za-z][A-Za-z0-9+.\\-]*:)?//[^/?#\\s\"<>]+@");

  private static final Map<String, Pattern> SECRET_FORMATS = secretFormats();
  /** Parameters that are long-lived secrets, as opposed to the per-viewer tokens CDNs sign. */
  private static final Pattern SECRET_PARAM = Pattern.compile("(?<![A-Za-z0-9_\\-])(api[_-]?key|x-api-key|client_secret"
      + "|private_key|secret[_-]?key|secret|password|passwd|pwd)=[^&;#\\s\"'<>,]{4,}", Pattern.CASE_INSENSITIVE);

  private SecurityValidator() {}

  private static Map<String, Pattern> secretFormats() {
    Map<String, Pattern> m = new LinkedHashMap<>();
    m.put("a private key", Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY"));
    m.put("a Google API key", Pattern.compile("(?<![A-Za-z0-9_\\-])AIza[A-Za-z0-9_\\-]{35}"));
    m.put("a GitHub token", Pattern.compile("(?<![A-Za-z0-9_])gh[pousr]_[A-Za-z0-9]{36}"));
    m.put("a Slack token", Pattern.compile("(?<![A-Za-z0-9_])xox[abprs]-[A-Za-z0-9\\-]{10}"));
    m.put("a Stripe secret key", Pattern.compile("(?<![A-Za-z0-9_])[sr]k_live_[A-Za-z0-9]{16}"));
    m.put("an AI provider's API key", Pattern.compile("(?<![A-Za-z0-9_\\-])sk-(ant|proj)-[A-Za-z0-9_\\-]{20}"));
    return m;
  }

  /** A URI written in a playlist. {@code resolved} is null when it isn't a valid URI. */
  private record Ref(String raw, URI resolved, int line, boolean key) {}

  // ---------------------------------------------------------------- one playlist

  public static List<Finding> playlist(Playlist p, Instant now) {
    List<Finding> out = new ArrayList<>();
    String source = p.uri() == null ? "(input)" : p.uri().toString();
    boolean remote = isHttp(p.uri());
    boolean publicPlaylist = remote && !NetworkPolicy.isInternalHost(p.uri().getHost());
    List<Ref> refs = refs(p);

    if (publicPlaylist && scheme(p.uri()).equals("http")) {
      out.add(warning("SEC_PLAYLIST_OVER_HTTP", "The playlist is served over plain http, so anyone on the network path "
          + "can read it or replace what it plays. Serve it over https.", source, null, null));
    }
    if (scheme(p.uri()).equals("https")) {
      group(refs, r -> !r.key() && scheme(r.resolved()).equals("http"), out, (n, line) -> warning("SEC_MIXED_CONTENT",
          n + " URI(s) in this https playlist use plain http. Browsers block them as mixed content, and anyone on "
              + "the network path can replace the media.", source, line, null));
    }
    if (publicPlaylist) {
      group(refs, r -> isHttp(r.resolved()) && NetworkPolicy.isInternalHost(r.resolved().getHost()), out,
          (n, line) -> warning("SEC_PRIVATE_ADDRESS", n + " URI(s) in this public playlist point at a private, "
              + "loopback or internal host. Viewers can't reach it, and the playlist reveals internal names or "
              + "addresses.", source, line, null));
    }
    if (remote) {
      group(refs, r -> DANGEROUS_SCHEME.matcher(r.raw().strip()).matches(), out, (n, line) -> warning("SEC_DANGEROUS_SCHEME",
          n + " URI(s) use a scheme such as file:, concat: or javascript:. Attackers plant these in playlists to make "
              + "players and media servers read local files or reach internal services.", source, line, RFC));
    }
    // Only what the playlist itself says: relative URIs inherit a password from the playlist's own URL.
    group(refs, r -> USER_INFO.matcher(r.raw()).find(), out, (n, line) -> warning(
        "SEC_PASSWORD_IN_URL", n + " URI(s) contain a user name or password (user:password@host), which every viewer "
            + "can read.", source, line, null));
    checkSecrets(p, source, out);
    checkTokens(refs, source, now, out);
    checkKeys(p, refs, source, out);
    return out;
  }

  private static List<Ref> refs(Playlist p) {
    List<Ref> out = new ArrayList<>();
    for (Variant v : p.variants()) {
      if (v.uri() != null) {
        out.add(new Ref(v.uri(), v.resolvedUri(), v.uriLine() == null ? v.line() : v.uriLine(), false));
      }
    }
    for (IFrameVariant v : p.iFrameVariants()) {
      v.attributes().get("URI").ifPresent(u -> out.add(new Ref(u, v.resolvedUri(), v.line(), false)));
    }
    for (MediaSegment s : p.segments()) {
      if (s.uri() != null) {
        out.add(new Ref(s.uri(), s.resolvedUri(), s.line(), false));
      }
    }
    for (Tag t : p.tags()) {
      boolean key = KEY_TAGS.contains(t.name());
      if (key || URI_TAGS.contains(t.name())) {
        t.attributes().get("URI").ifPresent(u -> out.add(new Ref(u, Uris.resolve(p.uri(), u), t.line(), key)));
      } else if (t.name().equals("EXT-X-CONTENT-STEERING")) { // its answer decides which CDN players use
        t.attributes().get("SERVER-URI").ifPresent(u -> out.add(new Ref(u, Uris.resolve(p.uri(), u), t.line(), false)));
      }
    }
    for (DateRange r : DateRange.of(p)) {
      for (String name : List.of("X-ASSET-URI", "X-ASSET-LIST")) {
        if (r.isInterstitial() && r.has(name)) {
          out.add(new Ref(r.get(name), Uris.resolve(p.uri(), r.get(name)), r.line(), false));
        }
      }
    }
    return out;
  }

  private static void checkSecrets(Playlist p, String source, List<Finding> out) {
    List<String> lines = p.lines();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      String what = null;
      for (Map.Entry<String, Pattern> e : SECRET_FORMATS.entrySet()) {
        if (e.getValue().matcher(line).find()) {
          what = e.getKey();
          break;
        }
      }
      if (what == null && SECRET_PARAM.matcher(line).find()) {
        what = "a secret (an API key, client secret or password parameter)";
      }
      if (what != null) {
        // One is enough: the same parameter is usually repeated on every segment.
        out.add(warning("SEC_SECRET_IN_PLAYLIST", "This line contains what looks like " + what + ". Everyone who can "
            + "play the stream can read it. Remove it and replace the secret.", source, i + 1, null));
        return;
      }
    }
  }

  private static void checkTokens(List<Ref> refs, String source, Instant now, List<Finding> out) {
    group(refs, r -> TokenExpiry.of(r.raw()).filter(t -> t.isBefore(now.minus(CLOCK_SKEW))).isPresent(), out,
        (n, line) -> warning("SEC_TOKEN_EXPIRED", n + " signed URI(s) have a token that has already expired, so the "
            + "requests should be refused. Is this playlist cached for longer than its tokens live?", source, line,
            null));
    group(refs, r -> TokenExpiry.of(r.raw()).filter(t -> t.isAfter(now.plus(LONG_LIVED))).isPresent(), out,
        (n, line) -> new Finding(Severity.INFO, "SEC_TOKEN_LONG_LIVED", n + " signed URI(s) stay valid for more than "
            + LONG_LIVED.toDays() + " days. Whoever copies one can share the stream until then.", source, line, null));
  }

  private static void checkKeys(Playlist p, List<Ref> refs, String source, List<Finding> out) {
    Set<Integer> clearKeyLines = p.tags().stream()
        .filter(t -> KEY_TAGS.contains(t.name()) && isIdentityKey(new Key(t.attributes(), t.line())))
        .map(Tag::line).collect(Collectors.toSet());
    List<Ref> keys = refs.stream().filter(r -> r.key() && clearKeyLines.contains(r.line())).toList();
    group(keys, r -> scheme(r.resolved()).equals("http") && !NetworkPolicy.isInternalHost(r.resolved().getHost()), out,
        (n, line) -> warning("SEC_KEY_OVER_HTTP", n + " decryption key(s) are delivered over plain http. Anyone on the "
            + "network path can read them and decrypt the stream.", source, line, RFC));
    group(keys, r -> r.raw().regionMatches(true, 0, "data:", 0, 5), out, (n, line) -> warning("SEC_KEY_IN_PLAYLIST",
        n + " decryption key(s) are embedded in the playlist as a data: URI, so the encryption protects nothing.",
        source, line, RFC));

    long encrypted = p.segments().stream().filter(MediaSegment::encrypted).count();
    long clear = p.segments().stream().filter(s -> !s.encrypted() && !s.gap()).count();
    if (encrypted > 0 && clear > 0) {
      Integer line = p.segments().stream().filter(s -> !s.encrypted() && !s.gap()).findFirst()
          .map(MediaSegment::line).orElse(null);
      out.add(new Finding(Severity.INFO, "SEC_PARTLY_ENCRYPTED", clear + " of " + (clear + encrypted) + " segments are "
          + "not encrypted. That is normal for ads; check that it's not your content.", source, line, null));
    }

    // Packagers often repeat the key tag before every segment, so compare what the tags say.
    Map<String, Integer> uses = new LinkedHashMap<>();
    Map<String, Integer> firstLine = new LinkedHashMap<>();
    for (MediaSegment s : p.segments()) {
      if (s.encrypted() && "AES-128".equals(s.key().method()) && s.key().attributes().has("IV")) {
        String keyAndIv = s.key().attributes().get("URI").orElse("") + " "
            + s.key().attributes().get("IV").orElse("").toLowerCase(Locale.ROOT);
        uses.merge(keyAndIv, 1, Integer::sum);
        firstLine.putIfAbsent(keyAndIv, s.key().line());
      }
    }
    uses.entrySet().stream().filter(e -> e.getValue() > 1).findFirst().ifPresent(e -> out.add(new Finding(Severity.INFO,
        "SEC_KEY_IV_REUSED", e.getValue() + " segments share one key and one IV. Segments that begin with the same bytes "
        + "then begin with the same ciphertext. Leave IV out (the media sequence number is used instead) or change it "
        + "per segment.", source, firstLine.get(e.getKey()), "RFC 8216 §5.2")));
  }

  /** A key that is delivered in the clear by its URI, unlike DRM systems that have their own KEYFORMAT. */
  private static boolean isIdentityKey(Key k) {
    return k.method() != null && !"NONE".equals(k.method())
        && k.attributes().get("KEYFORMAT").map("identity"::equals).orElse(true);
  }

  // ---------------------------------------------------------------- responses

  /** Same as the three-argument version for a request without {@code --header}. */
  public static List<Finding> response(Response r, Instant now) {
    return response(r, now, false);
  }

  /**
   * Checks the transport of a playlist or key response.
   *
   * @param ownHeaders whether the request carried headers from {@code --header}; then a response
   *                   doesn't show what everyone else would get
   */
  public static List<Finding> response(Response r, Instant now, boolean ownHeaders) {
    List<Finding> out = new ArrayList<>();
    String source = r.finalUri().toString();
    String host = r.finalUri().getHost();
    if (scheme(r.requested()).equals("https") && scheme(r.finalUri()).equals("http")) {
      out.add(warning("SEC_REDIRECT_TO_HTTP", "The https URL redirects to plain http (" + host + "), which undoes the "
          + "protection of https.", r.requested().toString(), null, null));
    }
    if (r.certificateExpires() != null && r.certificateExpires().isBefore(now.plus(CERTIFICATE_WARNING))) {
      long days = Math.max(0, ChronoUnit.DAYS.between(now, r.certificateExpires()));
      out.add(warning("SEC_CERT_EXPIRES_SOON", "The TLS certificate of " + host + " expires on "
          + r.certificateExpires().atZone(ZoneOffset.UTC).toLocalDate() + " (in " + days + " day(s)). Players stop "
          + "loading the stream when it does.", source, null, null));
    }
    if ("*".equals(strip(r.header("access-control-allow-origin")))
        && "true".equalsIgnoreCase(strip(r.header("access-control-allow-credentials")))) {
      out.add(warning("SEC_CORS_WILDCARD_CREDENTIALS", "The server sends Access-Control-Allow-Origin: * together with "
          + "Access-Control-Allow-Credentials: true. Browsers reject that combination when the player sends cookies; "
          + "name the allowed origins instead.", source, null, null));
    }
    for (String cookie : r.headers("set-cookie")) {
      String name = cookie.split("[=;]", 2)[0].strip();
      String lower = cookie.toLowerCase(Locale.ROOT);
      boolean secure = lower.matches("(?s).*;\\s*secure\\s*(;.*)?");
      boolean httpOnly = lower.matches("(?s).*;\\s*httponly\\s*(;.*)?");
      if ((name.startsWith("CloudFront-") || Secrets.isCredential(name)) && !(secure && httpOnly)) {
        out.add(warning("SEC_COOKIE_NOT_PROTECTED", "The access cookie " + name + " is set without "
            + (secure ? "HttpOnly" : httpOnly ? "Secure" : "Secure and HttpOnly") + ", so scripts on the page or the "
            + "network can read it.", source, null, null));
      }
    }
    if (r.ok() && !ownHeaders && TokenExpiry.of(r.requested().toString()).filter(t -> t.isBefore(now.minus(CLOCK_SKEW))).isPresent()) {
      out.add(warning("SEC_TOKEN_NOT_ENFORCED", "The token in this URL has expired, but the server still returned the "
          + "content. Check that the CDN validates tokens.", source, null, null));
    }
    return out;
  }

  /** Same as the two-argument version for a request without {@code --header}. */
  public static List<Finding> key(Response r) {
    return key(r, false);
  }

  /**
   * Checks how an AES-128 key was delivered. Without {@code --header} the analyzer sends no cookies
   * or credentials, so a key it can download is available to everyone.
   */
  public static List<Finding> key(Response r, boolean ownHeaders) {
    List<Finding> out = new ArrayList<>();
    if (!isHttp(r.finalUri()) || NetworkPolicy.isInternalHost(r.finalUri().getHost())) {
      return out;
    }
    String source = r.finalUri().toString();
    URI asked = r.requested();
    boolean mayCarryToken = asked.getRawQuery() != null || (asked.getRawPath() != null
        && (asked.getRawPath().contains("=") || !Secrets.redact(asked.getRawPath()).equals(asked.getRawPath())));
    if (!mayCarryToken && !ownHeaders) {
      out.add(warning("SEC_KEY_PUBLIC", "The decryption key can be downloaded without a token or cookie, so anyone who "
          + "finds the playlist can decrypt the stream.", source, null, RFC));
    }
    String cache = String.join(",", r.headers("cache-control")).toLowerCase(Locale.ROOT);
    if (!cache.contains("no-store") && !cache.contains("private") && !cache.contains("no-cache")) {
      out.add(new Finding(Severity.INFO, "SEC_KEY_CACHEABLE", "The decryption key is served without Cache-Control: "
          + "no-store, so shared caches may keep it and hand it to others.", source, null, RFC));
    }
    return out;
  }

  // ---------------------------------------------------------------- variants together

  /** Finds streams that protect some variants and leave others open. */
  public static List<Finding> variants(List<Playlist> variants, String masterSource) {
    Predicate<Playlist> encrypted = p -> p.segments().stream().anyMatch(MediaSegment::encrypted);
    long protectedCount = variants.stream().filter(p -> !p.segments().isEmpty()).filter(encrypted).count();
    long clear = variants.stream().filter(p -> !p.segments().isEmpty()).filter(encrypted.negate()).count();
    return protectedCount == 0 || clear == 0 ? List.of() : List.of(warning("SEC_VARIANTS_PARTLY_ENCRYPTED",
        clear + " of " + (clear + protectedCount) + " variants are not encrypted while the others are, so the "
            + "protection can be avoided by choosing another variant.", masterSource, null, null));
  }

  // ---------------------------------------------------------------- helpers

  private interface Report {
    Finding of(int count, int firstLine);
  }

  /** One finding for every matching reference together, pointing at the first. */
  private static void group(List<Ref> refs, Predicate<Ref> match, List<Finding> out, Report report) {
    List<Ref> hits = refs.stream().filter(match).toList();
    if (!hits.isEmpty()) {
      out.add(report.of(hits.size(), hits.stream().mapToInt(Ref::line).min().orElseThrow()));
    }
  }

  private static Finding warning(String code, String message, String source, Integer line, String reference) {
    return new Finding(Severity.WARNING, code, message, source, line, reference);
  }

  private static String scheme(URI uri) {
    return uri == null || uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
  }

  private static boolean isHttp(URI uri) {
    String s = scheme(uri);
    return (s.equals("http") || s.equals("https")) && uri.getHost() != null;
  }

  private static String strip(String s) {
    return s == null ? null : s.strip();
  }
}
