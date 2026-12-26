// Puts the command together for /command. It knows nothing about the page, so that each combination can be tried with the
// program itself, see site/tools/compose.test.mjs.
const JAR = "https://github.com/serrss/hls-ai-analyzer/releases/latest/download/hls-analyzer.jar";
const KEYS = { anthropic: "ANTHROPIC_API_KEY", openai: "OPENAI_API_KEY", gemini: "GEMINI_API_KEY" };

/** What the page starts with. The addresses are empty until somebody types one. */
export const DEFAULTS = { where: "terminal", what: "one", target: "", players: "", origin: false, page: "", apple: false, content: false, quality: false, subtitles: false, loudness: false, slow: false, live: "", compare: false, other: "", fix: false, login: false, ai: "", fail: "error" };
export const TARGETS = { one: "https://example.com/master.m3u8", list: "channels.txt", files: "out/master.m3u8", har: "session.har" };
/** Options that are inputs of the GitHub Action. The others go into its args. */
const INPUTS = { "--profile": "profile", "--fail-on": "fail-on" };
const OTHER = "https://staging.example.com/master.m3u8", PAGE = "https://www.example.com";

const LIST = `# one stream per line, with a name behind it if you like
https://example.com/news/master.m3u8    News
https://example.com/sports/master.m3u8  Sports
`;

/** Why a choice doesn't go with the others, or "" when it does. */
export function obstacle(option, { what, where }) {
  const har = what === "har", list = what === "list", files = what === "files", chat = where === "assistant";
  switch (option) {
    case "list": return chat ? "An assistant checks one stream at a time" : "";
    case "content": case "quality": return har ? "A recording has no video in it" : "";
    case "loudness": return har ? "A recording has no sound in it" : "";
    case "live": return files ? "Files don't change by themselves" : har ? "Reloads in a recording are always checked" : "";
    case "compare": return list ? "For one stream at a time" : har ? "A recording can't be compared" : "";
    case "fix": return where !== "terminal" ? "Only in a terminal" : "";
    case "origin": return files || har ? "Nothing is loaded from a server" : "";
    case "login": return files || har ? "Nothing is loaded from a server" : chat ? "The assistant would see the token" : "";
    case "ai": return list ? "For one stream at a time" : chat ? "The assistant explains the findings itself" : "";
    case "ollama": return where !== "terminal" ? "Only in a terminal" : "";
    case "fail": return chat ? "For commands and CI jobs" : "";
    default: return "";
  }
}

/** The choice without what doesn't go together. */
export function settle(choice) {
  const c = { ...DEFAULTS, ...choice };
  if (obstacle(c.what, c)) c.what = DEFAULTS.what;
  for (const o of ["origin", "content", "quality", "loudness", "live", "compare", "fix", "login", "ai", "fail"]) if (obstacle(o, c)) c[o] = DEFAULTS[o];
  if (obstacle(c.ai, c)) c.ai = "";
  return c;
}

/** What somebody typed. An address gets no characters that don't belong into one, such as spaces and the ${{ }} of GitHub. */
const word = (text, otherwise) => {
  const t = text.replace(/\p{Cc}/gu, "").trim();
  return (/^[a-z][a-z0-9+.-]*:\/\//i.test(t) ? t.replace(/[\s"<>\\^`{|}]/g, encodeURIComponent) : t) || otherwise;
};
/** The address of a web page. It has to be one for the program, too. */
const pageAt = (text) => { const t = text.replace(/\p{Cc}/gu, "").trim(); return word(!t || /^https?:\/\//i.test(t) ? t : `https://${t}`, PAGE); };
/** For a shell: in quotes when it has to be. A "-" at the beginning would be an option. */
const quoted = (w) => /^[\w./:=@%+,-]+$/.test(w) ? w : `'${w.replaceAll("'", "'\\''")}'`;
const path = (w) => w.startsWith("-") ? `./${w}` : w;
/** For the args of the action, which knows quotes but no backslashes. */
const inArgs = (w) => /[\s"']/.test(w) ? w.replace(/"+|[^"]+/g, (p) => p[0] === '"' ? `'${p}'` : `"${p}"`) : w;
const LOGIN = "export HLS_HEADERS='Authorization: Bearer ...'";

/**
 * @returns files  what to copy, each with a name and a text
 *          parts  the options in it, each with what it does
 *          needs  what else it takes
 */
export function compose(choice) {
  const c = settle(choice), target = path(word(c.target, TARGETS[c.what])), other = path(word(c.other, OTHER)), page = pageAt(c.page);
  if (c.where === "assistant") return assistant(c, target, other, page);
  const parts = [], options = []; // each option is a list of words
  const add = (words, text) => {
    const input = c.where === "github" && INPUTS[words[0]];
    options.push(words);
    parts.push({ code: input ? `${input}: ${words[1]}` : words.join(" "), text });
  };

  if (c.players) add(["--players", c.players], c.players === "all" ? "Lists where the stream plays, by the documentation of eight players. For TVs, it says from which model year." : `It's an error when one of these can't play the stream, by its documentation.${c.players.includes(":") ? " The year is that of the oldest TV that has to play it." : ""}`);
  if (c.origin) add(["--origin", page], "Asks the servers like a browser does for this page, and finds what it would block.");
  if (c.apple) add(["--profile", "apple"], "Also checks Apple's specification for iPhone, iPad, Apple TV and Mac.");
  if (c.content) add(["--content", "--segments", "5", "--sample", "spread"], "Decodes five segments of each quality, from the first to the last. It finds black, frozen and silent parts, and qualities that show something else than the others.");
  if (c.quality) add(["--quality", ...c.content ? [] : ["--segments", "3", "--sample", "spread"]], "Compares the picture of each quality with the best one, and finds bitrate that nobody sees. It decodes video, so it takes a minute or more.");
  if (c.subtitles) add(["--subtitles"], "Reads the subtitles of all languages. It finds a wrong language, missing parts and broken characters.");
  if (c.loudness) add(["--loudness"], "Measures the program and the ads in it, and finds ads that are louder. It loads their sound, so it takes longer.");
  if (c.slow) add(["--simulate", "3g,4g,train"], "Plays the stream on these connections and says when the picture comes and where it stops.");
  if (c.live) add(["--watch", c.live], `Follows all qualities of a live stream for ${c.live.replace("m", "")} minute${c.live === "1m" ? "" : "s"}.`);
  if (c.compare) add(["--compare", other], "Lists what is different from this stream and what that means for viewers.");
  if (c.fix) add(["--fix", "corrected"], "Writes corrected copies of the playlists into this folder, where a mistake has only one sensible correction.");
  if (c.ai === "ollama") add(["--ai-provider", "ollama", "--model", "qwen3"], "A model on your own computer explains the findings.");
  if (c.fail === "warning") add(["--fail-on", "warning"], "Warnings count as a failure, too. Without it, only errors do.");
  if (c.fail === "new") add(["--baseline", "known.json"], "Reports only what isn't in this earlier report.");

  const key = KEYS[c.ai], files = [], report = ["--html", "report.html"];
  const command = (all) => [`java -jar hls-analyzer.jar${c.ai ? "" : " --no-ai"}`, ...all.map((o) => o.map(quoted).join(" ")), (c.what === "list" ? "--streams " : "") + quoted(target)].join(" \\\n  ");
  const known = c.fail === "new" && command([...options.filter(([o]) => o !== "--baseline"), ["--json", "known.json"]]);

  if (c.where === "terminal") {
    const env = [key && `export ${key}=...`, c.login && LOGIN].filter(Boolean).join("\n");
    files.push({ name: "Terminal", text: [`curl -LO ${JAR}`, env, known && `# once, to save what is known today\n${known}`, `${known ? "# from then on\n" : ""}${command([...options, report])}`].filter(Boolean).join("\n\n") });
    parts.push({ code: report.join(" "), text: "Writes the report as one page, to open or to send." });
  } else if (c.where === "github") {
    files.push({ name: ".github/workflows/stream.yml", text: github(c, target, [...options, report], key) });
    parts.push({ code: report.join(" "), text: "Writes the report as one page. It's at the bottom of the run, under Artifacts." });
  } else {
    files.push({ name: ".gitlab-ci.yml", text: gitlab(c, command([...options, ["--junit", "findings.xml"], report])) });
    parts.push({ code: "--junit findings.xml", text: "Shows the findings in the pipeline and in merge requests." }, { code: report.join(" "), text: "Writes the report as one page. It's among the artifacts of the job." });
  }
  if (c.what === "list") {
    files.push({ name: target, text: LIST });
    parts.unshift({ code: c.where === "github" ? "streams" : "--streams", text: "Checks every stream in the file, four at a time, and writes one report about them." });
  }
  if (known && c.where !== "terminal") files.push({ name: "Terminal, once, for known.json", text: [`curl -LO ${JAR}`, c.login && LOGIN, known].filter(Boolean).join("\n\n") });

  const secret = c.where === "github" ? "secret" : "masked variable", needs = [];
  if (c.where === "terminal") needs.push("Java 17", c.content || c.quality || c.loudness ? "FFmpeg" : c.what !== "har" && "FFmpeg for the checks of the media", c.ai === "ollama" && "Ollama with a model");
  else needs.push(key && `your key as a ${secret} named ${key}`, c.login && `your token as a ${secret} named STREAM_TOKEN`, known && "known.json in the repository");
  if (key) parts.push({ code: key, text: "The key for the model that explains the findings. The model gets the findings and the beginning of each playlist, without tokens." });
  if (c.login) parts.push({ code: c.where === "github" ? "headers" : "HLS_HEADERS", text: c.what === "list" ? "Sent to the host of the streams and to no other. All of them have to be on one host." : "Sent to the host of the stream and to no other." });
  return { files, parts, needs: needs.filter(Boolean) };
}

const local = (c) => c.what === "files" || c.what === "har";

function github(c, target, options, key) {
  const inputs = [`${c.what === "list" ? "streams" : "url"}: ${JSON.stringify(target)}`]; // a string in JSON is one in YAML, too
  for (const [name, value] of options) if (INPUTS[name]) inputs.push(`${INPUTS[name]}: ${value}`);
  inputs.push(`args: ${JSON.stringify(options.filter(([name]) => !INPUTS[name]).flat().map(inArgs).join(" "))}`);
  if (key) inputs.push(`${key.toLowerCase().replaceAll("_", "-")}: \${{ secrets.${key} }}`);
  if (c.login) inputs.push('headers: "Authorization: Bearer ${{ secrets.STREAM_TOKEN }}"');
  const checkout = local(c) || c.what === "list" || c.fail === "new";
  return `name: Stream
on:
${local(c) ? "  pull_request:\n  push:\n    branches: [main]" : '  schedule:\n    - cron: "17 6 * * *"  # every morning, in UTC'}
  workflow_dispatch:
permissions:
  contents: read
jobs:
  check:
    runs-on: ubuntu-latest
    steps:
${checkout ? "      - uses: actions/checkout@v7\n" : ""}      - uses: serrss/hls-ai-analyzer@v1
        with:
          ${inputs.join("\n          ")}
      - uses: actions/upload-artifact@v7
        if: always()
        with:
          name: report
          path: report.html
`;
}

function gitlab(c, command) {
  return `stream:
  image: eclipse-temurin:17-jre
${local(c) ? "" : `  rules:  # add a schedule under Build > Pipeline schedules
    - if: $CI_PIPELINE_SOURCE == "schedule"
    - if: $CI_PIPELINE_SOURCE == "web"
`}${c.login ? '  variables:\n    HLS_HEADERS: "Authorization: Bearer $STREAM_TOKEN"\n' : ""}  before_script:
    - apt-get update -qq && apt-get install -y -qq curl ffmpeg
    - curl -sSLO ${JAR}
  script:
    - |
      ${command.replaceAll("\n", "\n      ")}
  artifacts:
    when: always
    paths: [report.html]
    reports:
      junit: findings.xml
`;
}

function assistant(c, target, other, page) {
  const also = [c.players && (c.players === "all" ? "say in which players it plays" : `check that it plays in ${c.players.replaceAll(",", ", ")}`), c.origin && `check that a web page at ${page} can load it`, c.apple && "use the apple profile", c.content && "check picture and sound in 5 segments", c.quality && "compare how the qualities look", c.subtitles && "read its subtitles", c.loudness && "measure how loud its ads are", c.slow && "simulate it on 3g, 4g and in a train", c.live && `watch it for ${c.live === "1m" ? "a minute" : `${c.live.replace("m", "")} minutes`}`, c.compare && `compare it with ${other}`].filter(Boolean);
  const list = also.length > 1 ? `${also.slice(0, -1).join(", ")} and ${also.at(-1)}` : also[0];
  return {
    files: [
      { name: "Terminal, once", text: `curl -LO ${JAR}\n\n# Claude Code\nclaude mcp add hls -- java -jar "$PWD/hls-analyzer.jar" --mcp` },
      { name: "Other assistants, in their list of MCP servers", text: '{ "mcpServers": { "hls": { "command": "java", "args": ["-jar", "/path/to/hls-analyzer.jar", "--mcp"] } } }' },
      { name: "Then ask", text: `Analyze the HLS ${c.what === "har" ? "recording" : "stream"} ${target}${list ? ` and ${list}` : ""}. What should I fix first?` },
    ],
    parts: [{ code: "--mcp", text: "Lets an assistant call the analyzer. It only reads, needs no key, and leaves tokens out of what the assistant gets." }],
    needs: ["Java 17", "FFmpeg for the checks of the media"].slice(0, c.what === "har" ? 1 : 2),
  };
}
