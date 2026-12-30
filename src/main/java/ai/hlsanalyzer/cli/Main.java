package ai.hlsanalyzer.cli;

import ai.hlsanalyzer.Version;
import ai.hlsanalyzer.ai.AiException;
import ai.hlsanalyzer.ai.AiExplainer;
import ai.hlsanalyzer.ai.Explainers;
import ai.hlsanalyzer.ai.ReviewGuard;
import ai.hlsanalyzer.analysis.AnalysisOptions;
import ai.hlsanalyzer.analysis.AnalysisReport;
import ai.hlsanalyzer.analysis.MoreChecks;
import ai.hlsanalyzer.analysis.Overview;
import ai.hlsanalyzer.analysis.StreamList;
import ai.hlsanalyzer.config.AiProvider;
import ai.hlsanalyzer.config.Settings;
import ai.hlsanalyzer.fetch.CrossOrigin;
import ai.hlsanalyzer.fetch.FetchException;
import ai.hlsanalyzer.fetch.RequestHeaders;
import ai.hlsanalyzer.mcp.AnalyzerTools;
import ai.hlsanalyzer.mcp.McpServer;
import ai.hlsanalyzer.packager.Packagers;
import ai.hlsanalyzer.play.Network;
import ai.hlsanalyzer.players.Players;
import ai.hlsanalyzer.playlist.Uris;
import ai.hlsanalyzer.probe.Ffmpeg;
import ai.hlsanalyzer.probe.Ffprobe;
import ai.hlsanalyzer.probe.LoudnessMeter;
import ai.hlsanalyzer.probe.QualityMeter;
import ai.hlsanalyzer.probe.SegmentChecker;
import ai.hlsanalyzer.report.ReportRenderer;
import ai.hlsanalyzer.report.Sanitize;
import ai.hlsanalyzer.security.Secrets;
import ai.hlsanalyzer.validate.Baseline;
import ai.hlsanalyzer.validate.CheckCatalog;
import ai.hlsanalyzer.validate.Examples;
import ai.hlsanalyzer.validate.Fixer;
import ai.hlsanalyzer.validate.IgnoreRules;
import ai.hlsanalyzer.validate.Severity;
import ai.hlsanalyzer.watch.RecordedStream;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(
    name = "hls-analyzer",
    mixinStandardHelpOptions = true,
    versionProvider = Main.VersionProvider.class,
    sortOptions = false,
    usageHelpAutoWidth = true,
    description = {
        "Checks an HLS stream against RFC 8216 and explains the problems in plain language.",
        "",
        "Validates the playlist and, for a master playlist, every variant, rendition and I-frame playlist; "
            + "downloads and probes segments with ffprobe; then (optionally) asks an AI model (OpenAI, "
            + "Claude, Gemini or a local one) to prioritize and explain the findings.",
        ""},
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
        "0:No findings at or above --fail-on",
        "1:Findings at or above --fail-on",
        "2:Invalid usage or configuration",
        "3:The playlist, or one of --streams, could not be fetched",
        "4:Unexpected error"},
    footerHeading = "%nEnvironment:%n",
    footer = {
        "  OPENAI_API_KEY, ANTHROPIC_API_KEY, GEMINI_API_KEY",
        "                     API key for the AI review; the first one set picks the provider",
        "  HLS_AI_PROVIDER    openai, anthropic, gemini or ollama, like --ai-provider",
        "  <PROVIDER>_MODEL   model, like --model (e.g. ANTHROPIC_MODEL)",
        "  <PROVIDER>_BASE_URL",
        "                     API base URL, for gateways and OpenAI-compatible servers",
        "  OPENAI_PROJECT_ID  optional OpenAI project id",
        "  HLS_HEADERS        request headers, one per line, like --header but not visible in the process list",
        "  NO_COLOR           disable colored output"})
public final class Main implements Callable<Integer> {

  static final int EXIT_OK = 0;
  static final int EXIT_FINDINGS = 1;
  static final int EXIT_USAGE = 2;
  static final int EXIT_FETCH = 3;
  static final int EXIT_ERROR = 4;

  private static final int MAX_CONNECTIONS = 10;

  @Parameters(index = "0", arity = "0..1", paramLabel = "URL", description = "Playlist URL (http, https or file:), "
      + "a local file path, or a recording of a player's requests (a .har file, as browsers export it).")
  String input;

  @Option(names = "--streams", paramLabel = "FILE",
      description = "Check all streams of a list in one run, instead of URL: a text file with one URL or path per line and a "
          + "name behind it if you like, or an M3U channel list. - reads it from stdin.")
  String streams;

  @Option(names = {"-f", "--format"}, defaultValue = "text", paramLabel = "FORMAT",
      description = "Output format: ${COMPLETION-CANDIDATES} (default: ${DEFAULT-VALUE}).")
  ReportRenderer.Format format;

  @Option(names = {"-o", "--output"}, paramLabel = "FILE", description = "Write the report to FILE instead of stdout.")
  Path output;

  @Option(names = "--json", paramLabel = "FILE",
      description = "Also write the full JSON report to FILE (whatever --format is).")
  Path jsonOutput;

  @Option(names = "--sarif", paramLabel = "FILE",
      description = "Also write a SARIF report to FILE, e.g. for GitHub code scanning.")
  Path sarifOutput;

  @Option(names = "--junit", paramLabel = "FILE",
      description = "Also write JUnit XML to FILE, which GitLab, Jenkins and other CI systems show as test results.")
  Path junitOutput;

  @Option(names = "--html", paramLabel = "FILE", description = "Also write a self-contained HTML report to FILE.")
  Path htmlOutput;

  @Option(names = "--ignore", paramLabel = "CODE",
      description = "Leave findings with this code out of the report, the AI review and the exit code. Repeatable, "
          + "comma-separated, and SEC_* ignores every code that starts with SEC_.")
  List<String> ignore = new ArrayList<>();

  @Option(names = "--fix", paramLabel = "DIR",
      description = "Write corrected copies of the playlists to DIR, where a mistake has only one sensible correction. The "
          + "originals stay as they are, and so do the findings in the report.")
  Path fix;

  @Option(names = "--compare", paramLabel = "URL",
      description = "Also say what is different from this stream: the one in production, the one before a change, or the same "
          + "one from another CDN. Differences don't change the exit code.")
  String compare;

  @Option(names = "--baseline", paramLabel = "FILE",
      description = "Report only what's new since this earlier JSON report (--json FILE).")
  Path baseline;

  @Option(names = {"-H", "--header"}, paramLabel = "'NAME: VALUE'",
      description = "Send this header, e.g. an Authorization or Cookie header, to the host of the URL and to no other "
          + "host. Repeatable.")
  List<String> headers = new ArrayList<>();

  @Option(names = "--redact",
      description = "Replace tokens, signatures and passwords in URLs with REDACTED in every report.")
  boolean redact;

  @Option(names = "--no-ai", description = "Skip the AI review; run deterministic checks only.")
  boolean noAi;

  @Option(names = "--ai-provider", paramLabel = "NAME",
      description = "Who does the AI review: openai, anthropic (Claude), gemini or ollama (local). "
          + "Default: the first with an API key.")
  String aiProvider;

  @Option(names = "--model", paramLabel = "MODEL", description = "Model for the AI review.")
  String model;

  @Option(names = "--variants", defaultValue = "all", paramLabel = "MODE",
      description = "Which media playlists of a master playlist to check: ${COMPLETION-CANDIDATES} "
          + "(default: ${DEFAULT-VALUE}).")
  AnalysisOptions.VariantMode variants;

  @Option(names = "--segments", defaultValue = "1", paramLabel = "N",
      description = "Segments to download and probe per media playlist; 0 disables (default: ${DEFAULT-VALUE}).")
  int segments;

  @Option(names = "--sample", defaultValue = "first", paramLabel = "HOW",
      description = "Which segments to probe: ${COMPLETION-CANDIDATES} (first N, or N spread from first to last; "
          + "default: ${DEFAULT-VALUE}).")
  SegmentChecker.Sample sample;

  @Option(names = "--interstitials", defaultValue = "" + AnalysisOptions.DEFAULT_INTERSTITIALS, paramLabel = "N",
      description = "Interstitials (scheduled ads) to load, which sends requests to the ad server; 0 disables (default: "
          + "${DEFAULT-VALUE}).")
  int interstitials;

  @Option(names = "--profile", defaultValue = "none", paramLabel = "NAME",
      description = "Check more than the RFC. apple: Apple's HLS authoring specification, for iPhone, iPad, Apple TV, Mac and "
          + "Vision Pro. cmaf: segments must follow CMAF, which is checked anyway when they say that they do (default: ${DEFAULT-VALUE}).")
  AnalysisOptions.Profile profile;

  @Option(names = "--watch", paramLabel = "DURATION",
      description = "Also watch a live playlist for DURATION (e.g. 90s, 5m) and check that it updates correctly.")
  String watch;

  @Option(names = "--events", paramLabel = "FILE",
      description = "With --watch: write what happens to FILE while it does, one JSON object per line, for a dashboard or an "
          + "alert. Adds to a file that exists.")
  Path events;

  @Option(names = "--metrics", paramLabel = "FILE",
      description = "With --watch: write numbers about the playlists to FILE after each reload, in the text format of "
          + "Prometheus. Its node exporter reads files that end in .prom.")
  Path metrics;

  @Option(names = "--webhook", paramLabel = "URL",
      description = "With --watch: send each warning and error to URL when it begins and when it is over. Slack and Discord "
          + "get a message, other addresses the JSON of --events. env:NAME takes the URL from an environment variable.")
  String webhook;

  @Option(names = "--stream", paramLabel = "TEXT",
      description = "With a .har file that has several streams: check the one with TEXT in its URL (default: the one with "
          + "the most requests that isn't an ad in another one).")
  String stream;

  @Option(names = {"-j", "--jobs"}, defaultValue = "4", paramLabel = "N",
      description = "Media playlists to check in parallel, or streams with --streams (default: ${DEFAULT-VALUE}).")
  int jobs;

  @Option(names = "--fail-on", defaultValue = "error", paramLabel = "LEVEL",
      description = "Exit with code 1 when a finding is at least this severe: ${COMPLETION-CANDIDATES} "
          + "(default: ${DEFAULT-VALUE}).")
  Severity failOn;

  @Option(names = "--timeout", defaultValue = "15", paramLabel = "SECONDS",
      description = "Network timeout per request (default: ${DEFAULT-VALUE}).")
  int timeoutSeconds;

  @Option(names = "--config", paramLabel = "FILE", description = "Properties file with AI settings.")
  Path config;

  @Option(names = "--ffprobe", defaultValue = "ffprobe", paramLabel = "PATH",
      description = "ffprobe executable (default: ${DEFAULT-VALUE}).")
  String ffprobePath;

  @Option(names = "--content", description = "Also decode the checked segments with ffmpeg: black, frozen or silent "
      + "parts, broken data, and qualities that don't show the same picture at the same time. Best with --segments 5 "
      + "--sample spread.")
  boolean content;

  @Option(names = "--quality", description = "Also compare how the qualities look, with ffmpeg: which step of the ladder costs more "
      + "bandwidth and looks no better. Uses VMAF, or SSIM when ffmpeg was built without it. Best with --segments 5 --sample spread.")
  boolean quality;

  @Option(names = "--loudness", description = "Also measure how loud the ads are, compared with the program, with ffmpeg. Loads up to 10 "
      + "minutes of sound from the program, and up to 5 ad breaks.")
  boolean loudness;

  @Option(names = "--subtitles", description = "Also read the text of all subtitles: is it in the right language, complete, not garbled, and "
      + "slow enough to read? Loads up to 300 files of each language.")
  boolean subtitles;

  @Option(names = "--origin", paramLabel = "URL", description = "Also ask the servers whether a web page may load the stream: the address of "
      + "the page with the player, such as https://www.example.com. Browsers block a stream whose servers don't allow it (CORS).")
  String origin;

  @Option(names = "--players", paramLabel = "NAMES", description = "Also say in which players the stream plays, by their documentation: all, or "
      + "some of hls.js, shaka, video.js, apple, android, cast, webos and tizen, separated by commas. A TV can have its oldest model year, such as "
      + "tizen:2019. It is an error when a player named here can't play the stream.")
  String players;

  @Option(names = "--packager", paramLabel = "NAMES", defaultValue = "auto", description = "Whose settings the report shows for what it found: ffmpeg, "
      + "shaka-packager, bento4 or mediaconvert, or several, separated by commas. auto looks for the name in the stream, none shows no settings "
      + "(default: ${DEFAULT-VALUE})")
  String packager;

  @Option(names = "--ffmpeg", defaultValue = "ffmpeg", paramLabel = "PATH",
      description = "ffmpeg executable for --content, --quality and --loudness (default: ${DEFAULT-VALUE}).")
  String ffmpegPath;

  @Option(names = "--simulate", paramLabel = "CONNECTIONS", description = "Also simulate how the stream plays on these "
      + "connections, separated by commas: 3g, 4g, wifi, train, elevator, or a speed such as 5mbps, 5mbps/100ms (with latency) or "
      + "5mbps*30s+0*10s (changing). Asks the server for the size of each segment in the first 3 minutes.")
  String simulate;

  @Option(names = "--list-checks", description = "List every check and exit.")
  boolean listChecks;

  @Option(names = "--explain", paramLabel = "CODE", description = "Describe one check and exit.")
  String explain;

  @Option(names = "--mcp",
      description = "Run as an MCP server on stdin and stdout, so that AI assistants can call the analyzer. Takes no URL.")
  boolean mcp;

  @Option(names = {"-q", "--quiet"}, description = "Don't print progress to stderr.")
  boolean quiet;

  @CommandLine.Spec
  CommandLine.Model.CommandSpec spec;

  /** Environment, injectable for tests. */
  Map<String, String> env = System.getenv();
  Path workingDir = Path.of("").toAbsolutePath();
  InputStream stdin = System.in;
  OutputStream stdout = System.out;

  public static void main(String[] args) {
    CommandLine cl = commandLine(new Main());
    if (!terminal()) {
      // Reports in files and pipes are UTF-8, whatever the system's own encoding is. Windows and minimal containers have another.
      cl.setOut(new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true));
      cl.setErr(new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true));
    }
    // Decoding takes minutes. It mustn't go on when the user has stopped the analyzer.
    Runtime.getRuntime().addShutdownHook(new Thread(() -> ProcessHandle.current().descendants().forEach(ProcessHandle::destroyForcibly), "children"));
    System.exit(cl.execute(args));
  }

  /** Since Java 22, there can be a console although the output goes to a file. */
  private static boolean terminal() {
    Console console = System.console();
    if (console == null) {
      return false;
    }
    try {
      return (Boolean) Console.class.getMethod("isTerminal").invoke(console);
    } catch (ReflectiveOperationException e) {
      return true; // before Java 22
    }
  }

  static CommandLine commandLine(Main main) {
    CommandLine cl = new CommandLine(main);
    cl.setCaseInsensitiveEnumValuesAllowed(true);
    cl.setOverwrittenOptionsAllowed(true); // the last one wins, so a script can append to its defaults
    cl.setExecutionExceptionHandler((ex, commandLine, parseResult) -> {
      commandLine.getErr().println("hls-analyzer: unexpected error: " + Sanitize.text(String.valueOf(ex)));
      return EXIT_ERROR;
    });
    CommandLine.IParameterExceptionHandler standard = cl.getParameterExceptionHandler();
    cl.setParameterExceptionHandler((ex, args) -> {
      if (!(ex instanceof CommandLine.UnmatchedArgumentException unmatched)) {
        return standard.handleParseException(ex, args);
      }
      // Not the arguments themselves: without quotes, part of a header value ends up here.
      String unknown = unmatched.getUnmatched().stream().map(a -> a.replaceFirst("=.*", ""))
          .filter(a -> a.matches("--[a-z][a-z-]*|-[A-Za-z]")).collect(java.util.stream.Collectors.joining(", "));
      cl.getErr().println("hls-analyzer: " + (unknown.isEmpty()
          ? "too many arguments; give one URL, and put quotes around values with spaces, such as -H 'Name: value'"
          : "unknown option " + unknown) + " (--help shows the options)");
      return EXIT_USAGE;
    });
    return cl;
  }

  private Monitoring monitoring;

  @Override
  public Integer call() {
    try {
      return check();
    } finally {
      if (monitoring != null) {
        try {
          monitoring.close();
        } catch (IOException e) {
          // each line was written on its own, so nothing is lost
        }
      }
    }
  }

  private int check() {
    PrintWriter err = spec.commandLine().getErr();
    PrintWriter out = spec.commandLine().getOut();
    if (listChecks) {
      printChecks(out);
      return EXIT_OK;
    }
    if (explain != null) {
      return explain(explain, useColor(), out, err);
    }
    if (mcp) {
      return serve(err);
    }
    if (input == null && streams == null) {
      err.println("hls-analyzer: give a playlist URL or path (--help shows the options)");
      return EXIT_USAGE;
    }
    if (streams != null && (input != null || compare != null || stream != null)) {
      err.println("hls-analyzer: --streams doesn't go with " + (input != null ? "a URL: put it into the list" : compare != null
          ? "--compare, which is about one stream" : "--stream, which is about one recording"));
      return EXIT_USAGE;
    }
    IgnoreRules ignored;
    try {
      ignored = IgnoreRules.parse(ignore);
    } catch (IllegalArgumentException e) {
      err.println("hls-analyzer: --ignore: " + Sanitize.text(e.getMessage()) + " (--list-checks shows the codes)");
      return EXIT_USAGE;
    }
    if ((content || quality) && segments == 0) {
      err.println("hls-analyzer: " + (content ? "--content" : "--quality") + " needs segments to decode, so it doesn't go with --segments 0");
      return EXIT_USAGE;
    }
    Baseline known = null;
    Baseline.Streams knownOfList = null;
    if (baseline != null) {
      try {
        if (streams == null) {
          known = Baseline.read(baseline);
        } else {
          knownOfList = Baseline.Streams.read(baseline);
        }
      } catch (IOException e) {
        err.println("hls-analyzer: --baseline: cannot use " + baseline + ": " + Sanitize.text(firstLine(e)));
        return EXIT_USAGE;
      }
    }
    if (segments < 0 || interstitials < 0 || timeoutSeconds <= 0 || jobs < 1 || jobs > 32) {
      err.println("hls-analyzer: --segments and --interstitials must be >= 0, --timeout > 0 and --jobs between 1 and 32");
      return EXIT_USAGE;
    }
    Duration watchFor = null;
    if (watch != null) {
      watchFor = parseDuration(watch);
      if (watchFor == null) {
        err.println("hls-analyzer: --watch expects a duration such as 90s, 5m or 120");
        return EXIT_USAGE;
      }
    }
    String monitored = events != null ? "--events" : metrics != null ? "--metrics" : webhook != null ? "--webhook" : null;
    if (monitored != null && watchFor == null) {
      err.println("hls-analyzer: " + monitored + " goes with --watch: it is about what happens over time");
      return EXIT_USAGE;
    }
    List<Network> networks = new ArrayList<>();
    if (simulate != null) {
      try {
        for (String n : simulate.split(",", -1)) {
          networks.add(Network.parse(n));
        }
      } catch (IllegalArgumentException e) {
        err.println("hls-analyzer: --simulate: " + Sanitize.text(e.getMessage()));
        return EXIT_USAGE;
      }
      if (networks.size() > MAX_CONNECTIONS) {
        err.println("hls-analyzer: --simulate takes at most " + MAX_CONNECTIONS + " connections");
        return EXIT_USAGE;
      }
    }

    Duration timeout = Duration.ofSeconds(timeoutSeconds);
    Ffprobe ffprobe = new Ffprobe(ffprobePath, Duration.ofSeconds(Math.max(30, timeoutSeconds)));
    boolean probe = segments > 0 && ffprobe.available();
    Ffmpeg ffmpeg = new Ffmpeg(ffmpegPath, Duration.ofSeconds(Math.max(60, timeoutSeconds)));
    Ffmpeg decoder = content && probe && ffmpeg.available() ? ffmpeg : null;
    if (content && decoder == null) {
      err.println("hls-analyzer: --content needs " + (probe ? "ffmpeg, which was not found (--ffmpeg"
          : "ffprobe, which was not found (--ffprobe") + " PATH says where it is)");
      return EXIT_USAGE;
    }
    QualityMeter meter = quality && probe ? QualityMeter.of(ffmpegPath, Duration.ofSeconds(Math.max(120, timeoutSeconds))) : null;
    if (quality && meter == null) {
      err.println("hls-analyzer: --quality needs " + (probe ? "ffmpeg with the filter libvmaf or ssim, which was not found (--ffmpeg"
          : "ffprobe, which was not found (--ffprobe") + " PATH says where it is)");
      return EXIT_USAGE;
    }
    LoudnessMeter ear = loudness ? new LoudnessMeter(ffmpegPath, Duration.ofSeconds(Math.max(120, timeoutSeconds))) : null;
    if (ear != null && !ear.available()) {
      err.println("hls-analyzer: --loudness needs ffmpeg with the filter ebur128, which was not found (--ffmpeg PATH says where it is)");
      return EXIT_USAGE;
    }
    String page = null;
    if (origin != null) {
      try {
        page = CrossOrigin.ofPage(origin);
      } catch (IllegalArgumentException e) {
        err.println("hls-analyzer: --origin expects the address of a web page, such as https://www.example.com");
        return EXIT_USAGE;
      }
    }
    List<Players.Wanted> wanted = null;
    if (players != null) {
      try {
        wanted = Players.wanted(players);
      } catch (IllegalArgumentException e) {
        err.println("hls-analyzer: --players: " + Sanitize.text(e.getMessage()));
        return EXIT_USAGE;
      }
    }
    Packagers.Wanted programs;
    try {
      programs = Packagers.wanted(packager);
    } catch (IllegalArgumentException e) {
      err.println("hls-analyzer: --packager: " + Sanitize.text(e.getMessage()));
      return EXIT_USAGE;
    }
    Consumer<String> progress = quiet ? s -> { } : s -> err.println("· " + Sanitize.text(clean(s)));
    // In a list, the streams are what runs in parallel.
    int parallel = streams == null ? jobs : Math.min(jobs, 2);
    StreamCheck check = new StreamCheck(timeout, new AnalysisOptions(variants, segments, parallel, interstitials, profile), sample,
        probe ? ffprobe : null, decoder, meter, watchFor, networks, streams == null ? Math.max(jobs, 8) : 4,
        new MoreChecks(page, ear, subtitles, interstitials, wanted, parallel), ignored, programs, workingDir);
    if (monitored != null) {
      String option = null;
      try {
        Consumer<String> problem = m -> err.println("hls-analyzer: " + Sanitize.text(m));
        option = "--webhook";
        URI address = webhook == null ? null : Webhook.address(webhook, System::getenv);
        option = "--metrics: cannot write " + metrics;
        MetricsFile numbers = metrics == null ? null : new MetricsFile(metrics, problem);
        if (numbers != null) {
          // A service manager or Ctrl+C ends a long watch, and the file must not say that it goes on.
          Runtime.getRuntime().addShutdownHook(new Thread(numbers::close, "metrics"));
        }
        option = "--events: cannot write " + events;
        EventLog log = events == null ? null : new EventLog(events, redact, problem);
        monitoring = new Monitoring(log, numbers, address == null ? null : new Webhook(address, problem));
      } catch (IOException | IllegalArgumentException e) {
        err.println("hls-analyzer: " + option + ": " + Sanitize.text(firstLine(e)));
        return EXIT_USAGE;
      }
    }
    if (streams != null) {
      return list(check, knownOfList, progress, out, err);
    }

    URI uri;
    try {
      uri = Uris.ofInput(input, workingDir);
    } catch (IllegalArgumentException e) {
      err.println("hls-analyzer: not a valid URL or path: " + Sanitize.text(clean(input)));
      return EXIT_USAGE;
    }

    URI referenceUri = null;
    if (compare != null) {
      try {
        referenceUri = Uris.ofInput(compare, workingDir);
      } catch (IllegalArgumentException e) {
        err.println("hls-analyzer: --compare: not a valid URL or path: " + Sanitize.text(clean(compare)));
        return EXIT_USAGE;
      }
      if (RecordedStream.isRecording(referenceUri)) {
        err.println("hls-analyzer: --compare needs the URL or path of a playlist, not a recording");
        return EXIT_USAGE;
      }
    }

    RecordedStream recorded = null;
    if (RecordedStream.isRecording(uri)) {
      String live = watchFor != null ? "--watch" : !headers.isEmpty() ? "--header" : origin != null ? "--origin" : loudness ? "--loudness" : null;
      if (live != null) {
        err.println("hls-analyzer: " + live + " doesn't go with a recording: nothing is requested from the network"
            + (watchFor != null ? ", and recorded reloads are always checked" : ""));
        return EXIT_USAGE;
      }
      try {
        recorded = RecordedStream.open(uri, stream);
      } catch (IOException e) {
        err.println("hls-analyzer: cannot use " + Sanitize.text(clean(input)) + ": " + Sanitize.text(firstLine(e)));
        return EXIT_USAGE;
      } catch (FetchException e) {
        err.println("hls-analyzer: " + Sanitize.text(clean(e.getMessage())));
        return EXIT_FETCH;
      }
      uri = recorded.uri();
    } else if (stream != null) {
      err.println("hls-analyzer: --stream only goes with a recording (a .har file)");
      return EXIT_USAGE;
    }

    RequestHeaders ownHeaders;
    try {
      List<String> lines = new ArrayList<>(recorded != null ? List.of() : env.getOrDefault("HLS_HEADERS", "").lines().toList());
      lines.addAll(headers);
      ownHeaders = RequestHeaders.parse(lines, uri);
    } catch (IllegalArgumentException e) {
      err.println("hls-analyzer: --header: " + e.getMessage());
      return EXIT_USAGE;
    }

    Settings settings = null;
    try {
      settings = noAi ? null : Settings.resolve(env, config, aiProvider, model);
    } catch (IOException e) {
      err.println("hls-analyzer: cannot read config file " + config + ": " + e.getMessage());
      return EXIT_USAGE;
    } catch (Settings.InvalidSettingsException e) {
      err.println("hls-analyzer: " + e.getMessage());
      return EXIT_USAGE;
    }

    AnalysisReport report;
    try {
      report = check.run(new StreamCheck.Target(uri, recorded, referenceUri, ownHeaders, fix, known), progress,
          monitoring == null ? null : monitoring.of(null, uri.toString()));
    } catch (FetchException e) {
      err.println("hls-analyzer: could not fetch " + Sanitize.text(clean(e.uri() + ": " + e.getMessage())));
      return EXIT_FETCH;
    } catch (StreamCheck.NotWritten e) {
      err.println("hls-analyzer: --fix: " + Sanitize.text(clean(firstLine(e.getCause()))));
      return EXIT_USAGE;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return EXIT_ERROR;
    }
    if (!noAi) {
      report = addAiReview(report, settings, timeout, err);
    }
    if (redact) {
      report = report.redacted();
    }

    AnalysisReport finished = report;
    return finish(r -> r.render(finished), report.hasAtLeast(failOn) ? EXIT_FINDINGS : EXIT_OK, out, err);
  }

  /** {@code --streams}: every stream of a list, and one report about all. */
  private int list(StreamCheck check, Baseline.Streams known, Consumer<String> progress, PrintWriter out, PrintWriter err) {
    StreamList list;
    try {
      boolean piped = streams.equals("-");
      Path file = piped ? null : workingDir.resolve(streams);
      String text = new String(piped ? stdin.readAllBytes() : Files.readAllBytes(file), StandardCharsets.UTF_8);
      list = StreamList.parse(text, piped ? workingDir : file.toAbsolutePath().getParent());
    } catch (IOException | IllegalArgumentException e) {
      String why = e instanceof IOException io ? "cannot read " + streams + ": " + firstLine(io) : streams + ": " + e.getMessage();
      err.println("hls-analyzer: --streams: " + Sanitize.text(clean(why)));
      return EXIT_USAGE;
    }
    List<String> lines = new ArrayList<>(env.getOrDefault("HLS_HEADERS", "").lines().filter(l -> !l.isBlank()).toList());
    lines.addAll(headers);
    if (!lines.isEmpty()) {
      List<URI> hosts = list.streams().stream().map(StreamList.Entry::uri).filter(u -> !RecordedStream.isRecording(u)).toList();
      try {
        for (URI u : hosts) {
          RequestHeaders.parse(lines, u);
        }
      } catch (IllegalArgumentException e) {
        err.println("hls-analyzer: --header: " + e.getMessage());
        return EXIT_USAGE;
      }
      if (hosts.stream().map(u -> u.getScheme() + "://" + u.getHost() + ":" + u.getPort()).map(String::toLowerCase).distinct().count() > 1) {
        err.println("hls-analyzer: --header goes to one host, and the streams in the list are on several. Make a list for each host");
        return EXIT_USAGE;
      }
    }
    Overview overview;
    try {
      overview = new ListCheck(check, lines, fix, known, progress, monitoring).run(list, jobs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return EXIT_ERROR;
    }
    Overview finished = redact ? overview.redacted() : overview;
    return finish(r -> r.render(finished), overview.hasAtLeast(failOn) ? EXIT_FINDINGS : overview.totals().notLoaded() > 0 ? EXIT_FETCH
        : EXIT_OK, out, err);
  }

  /** Writes the report in all formats that were asked for, and returns the exit code. */
  private int finish(Function<ReportRenderer, String> report, int exit, PrintWriter out, PrintWriter err) {
    if (!writeExtra(jsonOutput, ReportRenderer.Format.JSON, report, err)
        || !writeExtra(sarifOutput, ReportRenderer.Format.SARIF, report, err)
        || !writeExtra(junitOutput, ReportRenderer.Format.JUNIT, report, err)
        || !writeExtra(htmlOutput, ReportRenderer.Format.HTML, report, err)) {
      return EXIT_ERROR;
    }
    String rendered = report.apply(ReportRenderer.of(format, useColor(), workingDir, failOn));
    if (output != null) {
      try {
        write(output, rendered);
        if (!quiet) {
          err.println("· Report written to " + output);
        }
      } catch (IOException e) {
        err.println("hls-analyzer: cannot write " + output + ": " + e.getMessage());
        return EXIT_ERROR;
      }
    } else {
      out.print(rendered);
      out.flush();
    }
    return exit;
  }

  private int serve(PrintWriter err) {
    if (input != null || streams != null || !headers.isEmpty() || timeoutSeconds <= 0) {
      err.println("hls-analyzer: --mcp takes no URL and no --header: the assistant gives the URL with each call");
      return EXIT_USAGE;
    }
    try {
      new McpServer(new AnalyzerTools(workingDir, ffprobePath, ffmpegPath, Duration.ofSeconds(timeoutSeconds)), AnalyzerTools.INSTRUCTIONS,
          stdout).run(stdin, MCP_GRACE_SECONDS);
      return EXIT_OK;
    } catch (IOException e) {
      err.println("hls-analyzer: cannot read stdin: " + Sanitize.text(firstLine(e)));
      return EXIT_ERROR;
    }
  }

  /** For calls that still run when the client closes the connection. */
  private static final int MCP_GRACE_SECONDS = 2;

  /** Reasoning models think before they answer, and local models can be slow. */
  private static final Duration AI_TIMEOUT = Duration.ofMinutes(3);

  private AnalysisReport addAiReview(AnalysisReport report, Settings settings, Duration timeout, PrintWriter err) {
    List<String> notes = new ArrayList<>(report.notes());
    if (!settings.ready()) {
      notes.add("AI review skipped: set " + (settings.provider() == AiProvider.OPENAI
          ? "OPENAI_API_KEY, ANTHROPIC_API_KEY or GEMINI_API_KEY" : settings.provider().env("API_KEY")) + " (or use a --config file), or pass --no-ai.");
      return report.withAi(null, List.copyOf(notes));
    }
    if (report.findings().isEmpty() && report.comparison() == null) {
      // Asked about a stream without problems, models tend to make some up.
      notes.add("AI review skipped: the checks found nothing to explain.");
      return report.withAi(null, List.copyOf(notes));
    }
    AiExplainer explainer = Explainers.create(settings, AI_TIMEOUT.compareTo(timeout) > 0 ? AI_TIMEOUT : timeout);
    if (!quiet) {
      err.println("· Asking " + explainer.model() + " to review the findings");
    }
    try {
      ReviewGuard.Held held = ReviewGuard.hold(explainer.explain(report), report);
      if (!held.silent().isEmpty()) {
        notes.add("The AI review doesn't mention these errors: " + String.join(", ", held.silent()));
      }
      return report.withAi(held.review(), List.copyOf(notes));
    } catch (AiException e) {
      notes.add("AI review failed: " + e.getMessage());
      return report.withAi(null, List.copyOf(notes));
    }
  }

  /** Unlike {@code Files.writeString}, this replaces broken Unicode (a model may send it) instead of failing. */
  private static void write(Path file, String text) throws IOException {
    Files.write(file, text.getBytes(StandardCharsets.UTF_8));
  }

  /** Writes one of the additional report files; false when that failed. */
  private boolean writeExtra(Path file, ReportRenderer.Format as, Function<ReportRenderer, String> report, PrintWriter err) {
    if (file == null) {
      return true;
    }
    try {
      write(file, report.apply(ReportRenderer.of(as, false, workingDir, failOn)));
      return true;
    } catch (IOException e) {
      err.println("hls-analyzer: cannot write " + file + ": " + e.getMessage());
      return false;
    }
  }

  private static void printChecks(PrintWriter out) {
    String section = null;
    for (CheckCatalog.Check c : CheckCatalog.get().all()) {
      if (!c.section().equals(section)) {
        out.println((section == null ? "" : System.lineSeparator()) + c.section());
        section = c.section();
      }
      out.printf("  %-44s %s%n", c.code(), c.severity());
    }
    out.println(System.lineSeparator() + CheckCatalog.get().all().size() + " checks. --explain CODE describes one.");
  }

  private static int explain(String code, boolean color, PrintWriter out, PrintWriter err) {
    CheckCatalog.Check c = CheckCatalog.get().find(code.strip().toUpperCase(java.util.Locale.ROOT)).orElse(null);
    if (c == null) {
      err.println("hls-analyzer: no check is called '" + Sanitize.text(code) + "' (--list-checks shows them all)");
      return EXIT_USAGE;
    }
    out.println(c.code() + "  " + c.severity() + (c.reference() == null ? "" : "  " + c.reference()));
    out.println(c.description());
    if (Fixer.CODES.contains(c.code())) {
      out.println("--fix DIR can correct this where only one correction makes sense.");
    }
    Examples.of(c.code()).ifPresent(e -> {
      out.println();
      for (Examples.Line l : e.lines()) {
        String line = "  " + l.mark() + " " + l.text();
        out.println(!color || l.mark() == ' ' ? line : (l.mark() == '-' ? "\u001B[31m" : "\u001B[32m") + line + "\u001B[0m");
      }
      out.println();
    });
    Map<String, String> settings = Packagers.settings(c.code());
    if (!settings.isEmpty()) {
      out.println("What to change");
      settings.forEach((program, text) -> out.println("  " + program + ": " + text.replace("`", "")));
      out.println();
    }
    out.println(c.url());
    return EXIT_OK;
  }

  /** Jackson puts the position, and parts of the file, on the lines after the first. */
  private static String firstLine(Exception e) {
    String message = e instanceof java.nio.file.NoSuchFileException ? "no such file" : String.valueOf(e.getMessage());
    return message.lines().findFirst().orElse(message);
  }

  private String clean(String text) {
    return redact ? Secrets.redact(text) : text;
  }

  private boolean useColor() {
    return format == ReportRenderer.Format.TEXT && output == null && terminal()
        && env.get("NO_COLOR") == null;
  }

  private static final Pattern DURATION = Pattern.compile("(\\d{1,6})\\s*(ms|s|m|h)?");

  static Duration parseDuration(String text) {
    Matcher m = DURATION.matcher(text.trim().toLowerCase());
    if (!m.matches()) {
      return null;
    }
    long n = Long.parseLong(m.group(1));
    String unit = m.group(2) == null ? "s" : m.group(2);
    Duration d = switch (unit) {
      case "ms" -> Duration.ofMillis(n);
      case "m" -> Duration.ofMinutes(n);
      case "h" -> Duration.ofHours(n);
      default -> Duration.ofSeconds(n);
    };
    return d.isZero() ? null : d;
  }

  static final class VersionProvider implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      return new String[] {"hls-analyzer " + Version.get()};
    }
  }
}
