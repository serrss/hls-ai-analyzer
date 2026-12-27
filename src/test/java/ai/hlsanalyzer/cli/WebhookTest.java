package ai.hlsanalyzer.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.hlsanalyzer.analysis.AnalysisReport.WatchEvent;
import ai.hlsanalyzer.cli.Webhook.Kind;
import ai.hlsanalyzer.testutil.RawServer;
import ai.hlsanalyzer.testutil.TestServer;
import ai.hlsanalyzer.testutil.TimeLimit;
import ai.hlsanalyzer.validate.Severity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What {@code --webhook} sends, and what happens when nobody listens. Everything stays on 127.0.0.1. */
@Timeout(60)
class WebhookTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SECRET = "fake" + "-value-" + "c40d";
  private static final String PATH = "/hook/" + SECRET;

  private final List<String> problems = Collections.synchronizedList(new ArrayList<>());
  private TestServer server;

  @BeforeEach
  void start() throws IOException {
    server = TestServer.start();
    server.route(PATH, TestServer.text(200, "text/plain", "ok"));
  }

  @AfterEach
  void stop() {
    server.close();
  }

  private Webhook hook(Kind kind) {
    return new Webhook(server.uri(PATH), kind, problems::add, 1, Duration.ofSeconds(10));
  }

  private static WatchEvent event(Severity severity, String message, boolean over) {
    return new WatchEvent(Instant.parse("2026-01-01T00:00:00Z"), severity, "STREAM_STALLED", "360p", "https://example.com/a.m3u8", message, over, over ? 12.0 : null);
  }

  private static WatchEvent error(String message) {
    return event(Severity.ERROR, message, false);
  }

  private List<JsonNode> bodies() throws IOException {
    List<JsonNode> out = new ArrayList<>();
    for (TestServer.Request r : server.requests()) {
      assertEquals("POST", r.method());
      assertEquals("application/json", r.header("Content-Type"));
      out.add(JSON.readTree(r.body()));
    }
    return out;
  }

  private void assertNoSecret() {
    assertFalse(problems.toString().contains(SECRET) || problems.toString().contains("127.0.0.1"), problems.toString());
  }

  // ---------------------------------------------------------------- the address

  @Test
  void addresses() {
    assertEquals(URI.create("https://example.com/x"), Webhook.address("https://example.com/x", n -> null));
    assertEquals(URI.create("https://example.com/x"), Webhook.address("env:HOOK", Map.of("HOOK", " https://example.com/x\n")::get));
  }

  @ParameterizedTest
  @ValueSource(strings = {"example.com/SECRET", "ftp://example.com/SECRET", "file:///SECRET", "https:///SECRET", "https://exa mple.com/SECRET", "https://example.com/{SECRET}", "SECRET", ""})
  void wrongAddressesAreNotRepeated(String address) {
    for (String option : List.of(address, "env:HOOK")) {
      String message = assertThrows(IllegalArgumentException.class, () -> Webhook.address(option, n -> address)).getMessage();
      assertFalse(message.contains("SECRET"), message);
    }
  }

  @Test
  void aVariableThatIsMissing() {
    assertEquals("the environment variable HOOK is not set", assertThrows(IllegalArgumentException.class, () -> Webhook.address("env:HOOK", n -> null)).getMessage());
  }

  @ParameterizedTest
  @CsvSource({"https://hooks.slack.com/services/x, SLACK", "https://HOOKS.slack.com/services/x, SLACK", "https://discord.com/api/webhooks/1/x, DISCORD",
      "https://discordapp.com/api/webhooks/1/x, DISCORD", "https://discord.com/other, JSON", "https://hooks.slack.com.example.com/x, JSON", "http://127.0.0.1:9/x, JSON",
      "https://example.com, JSON"})
  void whoGetsWhat(URI address, Kind kind) {
    assertEquals(kind, Webhook.kind(address));
  }

  // ---------------------------------------------------------------- messages

  @Test
  void jsonForEverythingElse() throws IOException {
    try (Webhook w = hook(Kind.JSON)) {
      w.of("News").event(error("Nothing new for 12s."));
      w.of(null).event(event(Severity.WARNING, "It goes on.", true));
    }
    assertEquals(List.of(), problems);
    assertEquals(2, bodies().size());
    assertEquals(JSON.readTree("{\"stream\":\"News\",\"time\":\"2026-01-01T00:00:00Z\",\"severity\":\"ERROR\",\"code\":\"STREAM_STALLED\",\"playlist\":\"360p\","
        + "\"uri\":\"https://example.com/a.m3u8\",\"message\":\"Nothing new for 12s.\",\"over\":false}"), bodies().get(0));
    assertFalse(bodies().get(1).has("stream"));
    assertTrue(bodies().get(1).path("over").asBoolean());
  }

  @Test
  void hintsAreNotSent() throws IOException {
    try (Webhook w = hook(Kind.JSON)) {
      w.of(null).event(event(Severity.INFO, "x", false));
      w.of(null).event(event(Severity.INFO, "x", true));
    }
    assertEquals(List.of(), bodies());
  }

  @Test
  void slack() throws IOException {
    try (Webhook w = hook(Kind.SLACK)) {
      w.of("News").event(error("<!channel> <https://example.com|click>\n&"));
    }
    assertEquals(JSON.readTree("{\"text\":\"Error: STREAM_STALLED in News, 360p. &lt;!channel&gt; &lt;https://example.com|click&gt; &amp;\"}"), bodies().get(0));
  }

  @Test
  void discord() throws IOException {
    try (Webhook w = hook(Kind.DISCORD)) {
      w.of(null).event(event(Severity.WARNING, "@everyone", false));
    }
    assertEquals(JSON.readTree("{\"content\":\"Warning: STREAM_STALLED, 360p. @everyone\",\"allowed_mentions\":{\"parse\":[]}}"), bodies().get(0));
  }

  @Test
  void manyEventsInFewChatMessages() throws IOException {
    CountDownLatch go = new CountDownLatch(1);
    server.route(PATH, ex -> {
      try {
        go.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      TestServer.send(ex, 204, null, new byte[0]);
    });
    try (Webhook w = hook(Kind.DISCORD)) {
      for (int i = 0; i < 21; i++) {
        w.of(null).event(event(Severity.ERROR, i + " " + "x".repeat(5000), i == 20));
      }
      go.countDown();
    }
    List<String> texts = bodies().stream().map(b -> b.path("content").asText()).toList();
    assertTrue(texts.size() <= 6, texts.size() + " messages");
    assertTrue(texts.stream().allMatch(t -> t.length() <= 2000), "Discord takes no more");
    List<String> lines = texts.stream().flatMap(String::lines).toList();
    assertEquals(21, lines.size());
    assertTrue(lines.get(20).startsWith("Over: ") && lines.get(20).endsWith("..."), lines.get(20));
  }

  @Test
  void credentialsOfTheStreamAreHidden() throws IOException {
    for (Kind kind : Kind.values()) {
      try (Webhook w = hook(kind)) {
        w.of("https://example.com/a.m3u8?token=" + SECRET).event(new WatchEvent(Instant.EPOCH, Severity.ERROR, "C", "p", "https://example.com/a.m3u8?token=" + SECRET,
            "x.ts?token=" + SECRET, false, null));
      }
    }
    assertEquals(3, bodies().size());
    assertFalse(bodies().toString().contains(SECRET), bodies().toString());
  }

  // ---------------------------------------------------------------- receivers with problems

  @Test
  void itTriesAgain() throws IOException {
    server.route(PATH, TestServer.sequence(TestServer.text(500, "text/plain", ""), TestServer.text(429, "text/plain", ""), TestServer.text(200, "text/plain", "")));
    try (Webhook w = hook(Kind.JSON)) {
      w.of(null).event(error("x"));
    }
    assertEquals(3, bodies().size());
    assertEquals(1, bodies().stream().distinct().count());
    assertEquals(List.of(), problems);
  }

  @Test
  void anAddressThatIsGone() throws IOException {
    server.route(PATH, TestServer.text(404, "text/plain", SECRET));
    try (Webhook w = hook(Kind.JSON)) {
      for (int i = 0; i < 3; i++) {
        w.of(null).event(error("x"));
      }
    }
    assertEquals(3, bodies().size(), "it won't get better");
    assertEquals(List.of("--webhook: a message was not delivered: HTTP 404", "--webhook: 3 messages were not delivered"), problems);
  }

  @Test
  void redirectsAreNotFollowed() {
    server.route(PATH, TestServer.redirect(302, "/other"));
    try (Webhook w = hook(Kind.JSON)) {
      w.of(null).event(error("x"));
    }
    assertEquals(0, server.requests("/other").size());
    assertEquals(List.of("--webhook: a message was not delivered: HTTP 302"), problems);
  }

  @Test
  void nobodyListens() {
    server.close();
    try (Webhook w = hook(Kind.JSON)) {
      w.of(null).event(error("x"));
    }
    assertEquals(List.of("--webhook: a message was not delivered: the server can't be reached"), problems);
    assertNoSecret();
  }

  @Test
  void aReceiverThatHangs() {
    server.route(PATH, server.hang());
    assertTimeoutPreemptively(TimeLimit.seconds(8), () -> {
      Webhook w = new Webhook(server.uri(PATH), Kind.JSON, problems::add, 1, Duration.ofMillis(300));
      for (int i = 0; i < 1000; i++) {
        w.of(null).event(error("x" + i)); // doesn't wait
      }
      w.close();
    });
    assertEquals(2, problems.size(), problems.toString());
    assertTrue(problems.get(0).contains("not delivered in time"), problems.toString());
    assertTrue(problems.get(1).contains("left out, because too many came at once"), problems.toString());
    assertNoSecret();
  }

  /** the time limit was only for the head of an answer, so one that never ended kept all later messages back. */
  @Test
  void anAnswerThatNeverEnds() throws Exception {
    CountDownLatch second = new CountDownLatch(2);
    try (RawServer raw = RawServer.start(out -> {
      second.countDown();
      RawServer.write(out, RawServer.head(100) + "x");
    })) {
      Webhook w = new Webhook(raw.uri(PATH), Kind.JSON, problems::add, 1, Duration.ofMillis(300));
      w.of(null).event(error("1"));
      w.of(null).event(error("2"));
      assertTrue(second.await(25, TimeUnit.SECONDS), "nothing was sent after the first message");
      w.close();
    }
  }

  /** a stack trace was printed, and all messages were lost without a word. */
  @Test
  void aPortThatCantBe() {
    Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
    AtomicReference<Throwable> thrown = new AtomicReference<>();
    Thread.setDefaultUncaughtExceptionHandler((t, e) -> thrown.set(e));
    try {
      URI address = Webhook.address("http://127.0.0.1:99999" + PATH, n -> null);
      try (Webhook w = new Webhook(address, Kind.JSON, problems::add, 1, Duration.ofSeconds(5))) {
        w.of(null).event(error("x"));
      }
      assertNull(thrown.get());
      assertEquals(1, problems.size(), problems.toString());
    } catch (IllegalArgumentException e) {
      assertFalse(e.getMessage().contains(SECRET), "a usage error is fine, too");
    } finally {
      Thread.setDefaultUncaughtExceptionHandler(before);
    }
  }
}
