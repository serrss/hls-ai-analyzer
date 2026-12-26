// node --test site/tools/compose.test.mjs
// Tries what /command writes with bash, scripts/action-run.sh and, where it was built, the program itself.
import assert from "node:assert/strict";
import { execFile, execFileSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { delimiter, join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const read = (path) => readFileSync(join(root, path), "utf8");
const { DEFAULTS, TARGETS, compose, obstacle, settle } = await import(`data:text/javascript;base64,${Buffer.from(read("site/src/compose.js")).toString("base64")}`);

const WHERE = ["terminal", "github", "gitlab", "assistant"], WHAT = ["one", "list", "files", "har"];
const AI = ["", "anthropic", "openai", "gemini", "ollama"], FAIL = ["error", "warning", "new"], LIVE = ["", "1m", "5m"];
const CHECKS = ["apple", "content", "quality", "slow", "compare", "fix", "login"];

/** What only adds its own words to a command. All of it together, and alone, with everything else and with nothing else. */
const PLAYERS = ["", "all", "hls.js,apple,android", "hls.js,apple,android,webos:2020,tizen:2020"], MORE = ["origin", "subtitles", "loudness"];

/** Every choice somebody can make, also those that don't go together. */
const ALL = [];
for (const where of WHERE) for (const what of WHAT) for (const ai of AI) for (const fail of FAIL) for (const live of LIVE)
  for (let bits = 0; bits < 1 << CHECKS.length; bits++)
    ALL.push({ where, what, ai, fail, live, target: "", other: "", ...Object.fromEntries(CHECKS.map((c, i) => [c, !!(bits & 1 << i)])) });

for (const where of WHERE) for (const what of WHAT) for (const players of PLAYERS) for (const fail of FAIL) for (const rest of [false, true])
  for (let bits = 0; bits < 1 << MORE.length; bits++)
    ALL.push({ where, what, players, fail, ai: "", live: rest ? "1m" : "", target: "", other: "", page: "", ...Object.fromEntries(CHECKS.map((c) => [c, rest])), ...Object.fromEntries(MORE.map((c, i) => [c, !!(bits & 1 << i)])) });

/** One choice for each result. */
const SETTLED = [...new Map(ALL.map((c) => settle(c)).map((c) => [JSON.stringify(c), c])).values()];
const inCi = (c) => c.where === "github" || c.where === "gitlab";

/** The commands in a text, as bash understands them: what java and curl were started with. Nothing else may run. */
function bash(scripts) {
  const dir = mkdtempSync(join(tmpdir(), "compose-"));
  try {
    const stubs = `set -f; PATH=/nowhere
java() { printf '%s\\0' java "$@" $'\\x1e'; }
curl() { printf '%s\\0' curl "$@" $'\\x1e'; }
command_not_found_handle() { printf '%s\\0' UNKNOWN "$@" $'\\x1e'; }
`;
    const text = scripts.map((s) => `(\n${s}\n)\nprintf '%s\\0' $'\\x1d'\n`).join("");
    const out = execFileSync("bash", ["--noprofile", "--norc"], { cwd: dir, input: stubs + text, encoding: "utf8", maxBuffer: 1 << 28, timeout: 60_000, stdio: ["pipe", "pipe", "pipe"] });
    assert.deepEqual(readdirSync(dir), [], "a command wrote a file");
    const runs = out.split("\x1d\0").slice(0, -1).map((r) => r.split("\x1e\0").slice(0, -1).map((c) => c.split("\0").slice(0, -1)));
    assert.equal(runs.length, scripts.length);
    return runs;
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

/** The text of a block after "key: |", without its indentation. */
function scalar(yaml, key) {
  const lines = yaml.split("\n"), at = lines.findIndex((l) => l.trim() === key), indent = lines[at + 1].match(/^ */)[0];
  const end = lines.findIndex((l, i) => i > at && !l.startsWith(indent));
  return lines.slice(at + 1, end).map((l) => l.slice(indent.length)).join("\n");
}

/** The inputs of our action in a workflow. Each is on one line, so no parser is needed. */
function inputs(workflow) {
  const lines = workflow.split("\n"), at = lines.findIndex((l) => l.includes("uses: serrss/hls-ai-analyzer@"));
  assert.equal(lines[at + 1], "        with:");
  const out = {};
  for (const l of lines.slice(at + 2, lines.findIndex((l, i) => i > at && l.startsWith("      - uses: ")))) {
    const [, name, value] = l.match(/^ {10}([a-z-]+): (.+)$/) ?? assert.fail(`not an input: ${l}`);
    assert.ok(!(name in out), `${name} twice`);
    out[name] = value.startsWith('"') ? JSON.parse(value) : value;
  }
  return out;
}

/** The scripts in what was composed, for bash. */
const scripts = ({ files }) => files.filter((f) => f.name.startsWith("Terminal") || f.name === ".gitlab-ci.yml")
  .map((f) => f.name === ".gitlab-ci.yml" ? scalar(f.text, "- |") : f.text);

test("settle changes nothing the second time and leaves nothing that doesn't go together", () => {
  for (const c of ALL) {
    const s = settle(c);
    assert.deepEqual(settle(s), s);
    assert.equal(obstacle(s.what, s), "", JSON.stringify(s));
    for (const o of ["origin", "content", "quality", "loudness", "live", "compare", "fix", "login", "ai", "fail"]) assert.ok(s[o] === DEFAULTS[o] || !obstacle(o, s), `${o}: ${JSON.stringify(s)}`);
    if (s.ai) assert.equal(obstacle(s.ai, s), "");
  }
});

test("settle keeps what goes together, and what somebody typed", () => {
  assert.deepEqual(settle({}), DEFAULTS);
  const c = { ...DEFAULTS, where: "terminal", what: "one", target: "a", other: "b", page: "c", players: "all", origin: true, subtitles: true, loudness: true, apple: true, content: true, quality: true, slow: true, live: "5m", compare: true, fix: true, login: true, ai: "ollama", fail: "new" };
  assert.deepEqual(settle(c), c);
  assert.equal(settle({ what: "list", where: "assistant" }).what, "one");
  for (const s of SETTLED) assert.ok(s.where && TARGETS[s.what]);
});

test("every option is one of the program", () => {
  const jar = join(root, "target/hls-analyzer.jar");
  const known = new Set((existsSync(jar) ? execFileSync("java", ["-jar", jar, "--help"], { encoding: "utf8" }) : read("src/main/java/ai/hlsanalyzer/cli/Main.java")).match(/--[a-z][a-z-]*/g));
  assert.ok(known.has("--streams"));
  const used = new Set();
  for (const c of SETTLED) for (const { text } of compose(c).files) for (const o of text.matchAll(/(?<![\w-])--[a-z][a-z-]*/g)) used.add(o[0]);
  assert.deepEqual([...used].filter((o) => !known.has(o)), []);
  assert.ok(used.size > 10, [...used].join(" "));
});

test("every input is one of the action", () => {
  const [, section] = read("action.yml").match(/\ninputs:\n([^]*?)\noutputs:\n/);
  const known = [...section.matchAll(/^ {2}([a-z-]+):$/gm)].map((m) => m[1]);
  const used = new Set();
  for (const c of SETTLED.filter((c) => c.where === "github")) {
    const i = inputs(compose(c).files[0].text);
    assert.ok(!!i.url !== !!i.streams, "either url or streams");
    Object.keys(i).forEach((n) => used.add(n));
  }
  assert.deepEqual([...used].filter((n) => !known.includes(n)), []);
  assert.ok(["url", "streams", "args", "headers", "profile", "fail-on", "openai-api-key", "anthropic-api-key", "gemini-api-key"].every((n) => used.has(n)), [...used].join(" "));
});

test("every command is valid in bash and has its address once, at the end", () => {
  const choices = SETTLED.filter((c) => c.where !== "github" || c.fail === "new"), made = choices.map((c) => scripts(compose(c)));
  const runs = bash(made.flat());
  let at = 0;
  choices.forEach((c, i) => made[i].forEach((script) => {
    const started = runs[at++];
    assert.ok(started.every(([name]) => name === "java" || name === "curl" || name === "UNKNOWN" && c.where === "assistant"), script);
    const analyzer = started.filter(([name]) => name === "java");
    if (c.where === "assistant") return;
    assert.ok(analyzer.length > 0, script);
    for (const words of analyzer) {
      assert.deepEqual(words.slice(0, 3), ["java", "-jar", "hls-analyzer.jar"]);
      assert.equal(words.at(-1), TARGETS[c.what]);
      assert.equal(words.at(-2) === "--streams", c.what === "list", script);
      assert.equal(words.filter((w) => w === TARGETS[c.what]).length, 1);
    }
  }));
});

const HOSTILE = [
  "https://example.com/a.m3u8?x=1&y=2;touch pwned", "https://example.com/'; touch pwned; '", "https://example.com/$(touch pwned)`touch pwned`",
  "https://example.com/a\nrm -rf x\n- run: touch pwned", "https://example.com/${{ secrets.GITHUB_TOKEN }}", "https://example.com/\"\n      - run: x\\",
  "https://example.com/a b\tc\u2028d\u00a0e", "https://example.com/*?[a]#!~<>|(){}", "https://example.com/\\\\'\\''", "  https://example.com/a.m3u8  ",
  "out/my video's \"best\".m3u8", "$(touch pwned).m3u8", "`touch pwned`", "a; touch pwned", "-rf", "--mcp", "-", "~/a.m3u8", "!!", "$HOME/a.m3u8", "a\\", "#a", "a&b|c>d<e", "\u0441\u043f\u0438\u0441\u043e\u043a.txt",
];
/** What somebody meant: no control characters, and a "-" at the beginning isn't an option. */
const typed = (t) => t.replace(/[\x00-\x1f\x7f-\x9f]/g, "").trim().replace(/^-/, "./-");
const isUrl = (t) => /^\s*https?:/.test(t);

test("whatever somebody types arrives as one word", () => {
  const choices = HOSTILE.flatMap((target) => WHAT.flatMap((what) => ["terminal", "gitlab"].map((where) => ({ where, what, target, fail: "new", other: target, compare: true, page: target, origin: true }))));
  const made = choices.map((c) => scripts(compose(c)));
  const runs = bash(made.flat());
  let at = 0;
  choices.forEach((c, i) => made[i].forEach((script) => {
    const started = runs[at++];
    assert.ok(started.every(([name]) => name === "java" || name === "curl"), script);
    for (const words of started.filter(([name]) => name === "java")) {
      const check = (word) => isUrl(c.target) ? assert.ok(/^https:\/\/example\.com\/[^\s"<>\\^`{|}]*$/.test(word) && decodeURIComponent(word) === typed(c.target), `${word} in\n${script}`) : assert.equal(word, typed(c.target), script);
      check(words.at(-1));
      if (words.includes("--compare")) check(words[words.indexOf("--compare") + 1]);
      if (words.includes("--origin")) { // always a web page, whatever it was
        const page = words[words.indexOf("--origin") + 1];
        assert.ok(/^https:\/\/[^\s"<>\\^`{|}]*$/.test(page), `${page} in\n${script}`);
        assert.equal(decodeURIComponent(page), isUrl(c.target) ? typed(c.target) : `https://${c.target.replace(/[\x00-\x1f\x7f-\x9f]/g, "").trim()}`);
      }
      const plain = compose({ ...c, target: "", other: "", page: "" }).files.find((f) => f.text.includes("java "));
      assert.ok(words.length <= plain.text.split(/\s+/).length, "more words than without it");
    }
  }));
});

test("an address can't add a line or an expression to a workflow", () => {
  for (const what of WHAT) for (const target of HOSTILE) {
    const of = (t) => compose({ where: "github", what, target: t, other: t, compare: true, page: t, origin: true, login: true, ai: "openai" }).files[0].text;
    const plain = of(""), text = of(target);
    assert.equal(text.split("\n").length, plain.split("\n").length, text);
    assert.deepEqual(Object.keys(inputs(text)), Object.keys(inputs(plain)));
    const i = inputs(text), it = i.url ?? i.streams;
    if (isUrl(target)) {
      assert.equal(decodeURIComponent(it), typed(target));
      assert.deepEqual(text.match(/\$\{\{.*?\}\}/g), plain.match(/\$\{\{.*?\}\}/g), text);
    } else {
      assert.equal(it, typed(target));
    }
  }
});

test("an address can't add a line to a GitLab job", () => {
  for (const what of WHAT) for (const target of HOSTILE) {
    const of = (t) => compose({ where: "gitlab", what, target: t }).files[0].text;
    const shape = (yaml) => yaml.split("\n").map((l) => l.match(/^ */)[0].length);
    assert.deepEqual(shape(of(target)), shape(of("")), of(target));
  }
});

/** What the action starts the analyzer with, for the inputs of a workflow. */
function action(given) {
  const dir = mkdtempSync(join(tmpdir(), "compose-"));
  try {
    writeFileSync(join(dir, "java"), "#!/bin/bash\nprintf '%s\\0' \"$@\" > \"$ARGS\"\n", { mode: 0o755 });
    writeFileSync(join(dir, "channels.txt"), "https://example.com/a.m3u8\n");
    const env = { PATH: [dir, "/usr/bin", "/bin"].join(delimiter), ARGS: join(dir, "args"), RUNNER_TEMP: dir, ANALYZER_JAR: "analyzer.jar" };
    for (const [name, value] of Object.entries(given)) env[name.endsWith("-api-key") ? name.toUpperCase().replaceAll("-", "_") : name === "headers" ? "HLS_HEADERS" : `INPUT_${name.toUpperCase().replaceAll("-", "_")}`] = value;
    execFileSync("bash", [join(root, "scripts/action-run.sh")], { cwd: dir, env, stdio: "pipe", timeout: 20_000 });
    return readFileSync(join(dir, "args"), "utf8").split("\0").slice(0, -1);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

/** The action splits its args at spaces that aren't in quotes. */
test("the stream to compare with stays one word in the action", () => {
  for (const other of ["https://staging.example.com/a b.m3u8", "staging/master.m3u8", "my staging/master.m3u8", `it's "new"/a.m3u8`]) {
    const args = action(inputs(compose({ where: "github", what: "files", compare: true, other }).files[0].text));
    const at = args.indexOf("--compare");
    assert.equal(decodeURIComponent(args[at + 1]), other);
    assert.equal(args[at + 2], "--html", `${args.slice(at).join(" ")}`);
  }
});

test("a stream behind a login is behind it for the first report, too", () => {
  for (const where of ["terminal", "github", "gitlab"]) for (const what of ["one", "list"]) {
    const { files } = compose({ where, what, login: true, fail: "new" });
    const first = files.find((f) => f.text.includes("--json known.json"));
    assert.match(first.text, /HLS_HEADERS/, `${where}, ${what}: "${first.name}" loads the stream without the login`);
  }
});

test("the files that a job needs are named, and the keys are never in them", () => {
  for (const c of SETTLED.filter((c) => c.where !== "assistant")) {
    const { files, parts, needs } = compose(c);
    assert.equal(files.some((f) => f.name === TARGETS.list), c.what === "list");
    assert.equal(files.some((f) => f.text.includes("--json known.json")), c.fail === "new");
    if (c.fail === "new" && inCi(c)) assert.ok(needs.includes("known.json in the repository"));
    if (c.login) assert.ok(files[0].text.includes(inCi(c) ? "STREAM_TOKEN" : "HLS_HEADERS"));
    for (const p of parts) assert.ok(p.code && p.text, JSON.stringify(p));
    const list = files.find((f) => f.name === TARGETS.list);
    if (list) for (const line of list.text.trim().split("\n")) assert.match(line, /^(#.*|https:\/\/example\.com\/\S+ +\S.*)$/);
    if (c.where === "github") assert.match(files[0].text, /uses: serrss\/hls-ai-analyzer@v1\n/);
  }
});

/**
 * The program looks at its options before it loads anything. So with an address where nobody answers, a combination that it
 * refuses ends with 2 and every other one with 3. What doesn't go together are always two choices, so the fullest ones are enough.
 */
test("the program refuses no combination", { skip: !existsSync(join(root, "target/hls-analyzer.jar")) && "needs target/hls-analyzer.jar" }, async (t) => {
  const ffmpeg = ["ffmpeg", "ffprobe"].every((f) => process.env.PATH.split(delimiter).some((d) => existsSync(join(d, f))));
  const size = (c) => [...CHECKS, ...MORE].filter((k) => c[k]).length + (c.live ? 1 : 0) + c.players.length;
  const fullest = new Map();
  for (const c of SETTLED.filter((c) => c.where !== "assistant" && c.live !== "5m")) {
    const key = [c.where, c.what, c.ai === "ollama" || !!c.ai, c.fail].join();
    if (!fullest.has(key) || size(c) > size(fullest.get(key))) fullest.set(key, c);
  }
  const dir = mkdtempSync(join(tmpdir(), "compose-"));
  const nobody = "http://127.0.0.1:1/master.m3u8";
  try {
    writeFileSync(join(dir, "channels.txt"), `${nobody} One\nhttp://127.0.0.1:1/b.m3u8 Two\n`);
    writeFileSync(join(dir, "one.json"), '{"url":"x","findings":[]}');
    writeFileSync(join(dir, "list.json"), '{"streams":[]}');
    writeFileSync(join(dir, "session.har"), '{"log":{"entries":[]}}');
    const commands = [...fullest.values()].map((c, i) => {
      const { files } = compose({ ...c, target: c.what === "one" ? nobody : "", other: nobody });
      const words = c.where === "github" ? action(inputs(files[0].text)).slice(2) : bash(scripts({ files }).slice(0, 1))[0].filter(([n]) => n === "java").at(-1).slice(3);
      // The folder of the action is gone by now, and runs at the same time don't share their files.
      const mine = (w) => /\/hls-report\.\w+$/.test(w) ? join(dir, `${i}-${w.split("/").at(-1)}`) : w === "report.html" || w === "findings.xml" ? `${i}-${w}` : w;
      return { c, words: words.map((w) => w === "known.json" ? (c.what === "list" ? "list.json" : "one.json") : mine(w)) };
    });
    assert.ok(commands.length >= 30, `${commands.length}`);
    const left = [...commands];
    await Promise.all(Array.from({ length: 4 }, async () => {
      for (let it; (it = left.pop());) {
        const words = ffmpeg ? it.words : it.words.filter((w) => !["--content", "--quality", "--loudness"].includes(w));
        const { code, err } = await new Promise((done) => execFile("java", ["-jar", join(root, "target/hls-analyzer.jar"), ...words],
          { cwd: dir, timeout: 60_000, env: { PATH: process.env.PATH, ...(it.c.login && { HLS_HEADERS: "Authorization: Bearer x" }) } }, (e, out, err) => done({ code: e?.code ?? 0, err })));
        assert.equal(code, 3, `${JSON.stringify(it.c)}\n${words.join(" ")}\n${err}`);
      }
    }));
    t.diagnostic(`${commands.length} combinations`);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
