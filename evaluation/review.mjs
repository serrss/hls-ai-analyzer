// Measures what an AI review makes of findings that are known: 24 playlists with three planted mistakes each. The 6 valid
// ones they are made of must not get to the model: there is nothing to explain, and models make problems up.
// Compares the model's own answer with what the analyzer lets through, and writes evaluation/results/review-<model>.json.
//   node evaluation/review.mjs --provider ollama --model llama2 [--jobs N] [--jar FILE] [--details FILE] [--limit N]
//   node evaluation/review.mjs --table        # puts the results into the tables of the documentation
// The key comes from the environment, as always (OPENAI_API_KEY, ...). 24 requests are made, which cost money with a paid
// provider. "--provider claude-code" asks Claude through Claude Code (`claude -p`), which works with a subscription and
// without a key: the same instructions, data and schema, but not the API itself, and the results say so.
import { spawn } from "node:child_process";
import { createServer } from "node:http";
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { WAYS, started } from "./mutate.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const HOSTS = { ollama: "http://localhost:11434", openai: "https://api.openai.com/v1", anthropic: "https://api.anthropic.com",
  gemini: "https://generativelanguage.googleapis.com/v1beta", "claude-code": "https://api.anthropic.com" };
const TAGS = new Set(("EXTM3U EXTINF " + ("VERSION BYTERANGE DISCONTINUITY KEY MAP PROGRAM-DATE-TIME DATERANGE TARGETDURATION MEDIA-SEQUENCE "
  + "DISCONTINUITY-SEQUENCE ENDLIST PLAYLIST-TYPE I-FRAMES-ONLY MEDIA STREAM-INF I-FRAME-STREAM-INF SESSION-DATA SESSION-KEY "
  + "INDEPENDENT-SEGMENTS START DEFINE PART-INF PART SERVER-CONTROL SKIP PRELOAD-HINT RENDITION-REPORT GAP BITRATE CONTENT-STEERING "
  + "ALLOW-CACHE").replace(/\S+/g, "EXT-X-$&")).split(" "));

/** The same playlists each time: a small generator with a fixed start instead of Math.random. */
export function planted(name, text, n) {
  let seed = [...name].reduce((a, c) => (a * 31 + c.charCodeAt(0)) >>> 0, n + 1);
  const next = (max) => { seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0; return Math.floor(seed / 2 ** 32 * max); };
  const ways = Object.entries(WAYS).filter(([way]) => !/cut off|swapped|there twice/.test(way)).map(([, f]) => f);
  let lines = text.trimEnd().split("\n");
  for (let i = 0; i < 3;) {
    const versions = ways[next(ways.length)](lines).filter(([line]) => line > 0); // without #EXTM3U it is no playlist at all
    if (versions.length) { lines = versions[next(versions.length)][1]; i++; }
  }
  return lines.join("\n") + "\n";
}

/** The model's own answer, wherever the provider puts it. */
export function answer(body) {
  const text = body.message?.content ?? body.choices?.[0]?.message?.content
    ?? body.content?.filter((c) => c.type === "text").map((c) => c.text).join("")
    ?? body.candidates?.[0]?.content?.parts?.filter((p) => !p.thought).map((p) => p.text).join("");
  try { return JSON.parse(text); } catch { return null; }
}

/** The issues of a review. A model that isn't held to a form can send anything. */
const issuesOf = (review) => (Array.isArray(review.issues) ? review.issues : []).filter((i) => i && typeof i === "object");

/** Counts for one review against the findings of the checks. */
export function score(review, report) {
  const rank = (s) => ["error", "warning", "info"].indexOf(String(s).toLowerCase());
  const codes = (i) => Array.isArray(i.codes) ? i.codes : [];
  const worst = new Map();
  for (const f of report.findings) if (!worst.has(f.code) || rank(f.severity) < rank(worst.get(f.code))) worst.set(f.code, f.severity);
  const issues = issuesOf(review);
  const named = issues.flatMap(codes);
  const errors = [...worst].filter(([, s]) => s === "ERROR").map(([c]) => c);
  const right = (i) => {
    const found = codes(i).map((c) => worst.get(c)).filter(Boolean).map(rank);
    return rank(i.severity) === (found.length ? Math.min(...found) : 2);
  };
  return { statusRight: +(review.status === report.status), errors: errors.length, errorsNamed: errors.filter((c) => named.includes(c)).length,
    codes: named.length, codesInvented: named.filter((c) => !worst.has(c)).length, issues: issues.length, severitiesRight: issues.filter(right).length,
    // Something called an error or a warning that no check found
    alarms: issues.filter((i) => rank(i.severity) < 2 && !codes(i).some((c) => worst.has(c))).length };
}

/** What the words show: names of tags that neither HLS nor the playlist has, and texts longer than the prompt allows. */
export function words(review, playlist) {
  const issues = issuesOf(review);
  const texts = [[review.summary, 400], ...issues.flatMap((i) => [[i.title, 300], [i.explanation, 300], [i.recommendation, 300]])]
    .map(([t, max]) => [String(t ?? ""), max]);
  const tags = texts.flatMap(([t]) => t.match(/\bEXT(?:M3U|INF|-X(?:-[A-Z0-9]+)+)/g) ?? []);
  return { texts: texts.length, textsTooLong: texts.filter(([t, max]) => t.length > max).length,
    tagsInvented: new Set(tags.filter((t) => !TAGS.has(t) && !playlist.includes(t))).size };
}

/** The answer of `claude -p` in the form of the Messages API. */
export function fromClaudeCode(d) {
  if (d.is_error || !d.structured_output) return { status: 502, body: { error: { message: String(d.result ?? d.subtype ?? "no answer").slice(0, 300) } } };
  const [model, used] = Object.entries(d.modelUsage ?? {}).sort((a, b) => b[1].outputTokens - a[1].outputTokens)[0] ?? ["", {}];
  return { status: 200, body: { model, stop_reason: "end_turn", content: [{ type: "text", text: JSON.stringify(d.structured_output) }],
    usage: { input_tokens: (used.inputTokens ?? 0) + (used.cacheReadInputTokens ?? 0) + (used.cacheCreationInputTokens ?? 0),
      output_tokens: used.outputTokens ?? 0 } } };
}

/** Input and output tokens, wherever the provider puts them. Thinking counts as output, because it is paid like that. */
export function used(body) {
  const u = body.usage ?? body.usageMetadata ?? {};
  const input = u.input_tokens ?? u.prompt_tokens ?? u.promptTokenCount ?? body.prompt_eval_count;
  const total = u.total_tokens ?? u.totalTokenCount;
  const output = u.output_tokens ?? u.completion_tokens ?? (total != null && input != null ? total - input : body.eval_count);
  return input == null || output == null ? null : { input, output };
}

const run = (command, args, { env, cwd, input } = {}) => new Promise((done) => {
  const p = spawn(command, args, { cwd, env: { ...process.env, ...env }, stdio: ["pipe", "pipe", "pipe"], timeout: 400_000 });
  p.stdin.on("error", () => {}).end(input ?? "");
  p.on("error", (e) => done({ code: -1, out: "", err: String(e) }));
  let out = "", err = "";
  p.stdout.on("data", (d) => out += d); p.stderr.on("data", (d) => err += d);
  p.on("close", (code) => done({ code, out, err }));
});

/** The effort that the API uses when a request doesn't name one, as the requests of the analyzer. */
const effort = (model) => /fable/.test(model) ? "high" : "medium";

async function askClaudeCode(request, cwd) {
  const r = await run("claude", ["-p", "--model", request.model, "--effort", effort(request.model), "--system-prompt", request.system,
    "--json-schema", JSON.stringify(request.output_config.format.schema), "--tools", "", "--setting-sources", "", "--strict-mcp-config",
    "--safe-mode", "--no-session-persistence", "--output-format", "json"], { cwd, input: request.messages[0].content });
  try { return fromClaudeCode(JSON.parse(r.out)); } catch { return { status: 502, body: { error: { message: r.err.slice(0, 300) || "claude gave no answer" } } }; }
}

async function main() {
  const argv = process.argv.slice(2);
  if (argv.includes("--table")) return writeTables();
  const option = (name, otherwise) => argv.includes(name) ? argv[argv.indexOf(name) + 1] : otherwise;
  const provider = option("--provider", "ollama"), model = option("--model"), jobs = +option("--jobs", 1);
  if (!HOSTS[provider] || !model || !(jobs >= 1)) { console.error("usage: node evaluation/review.mjs --provider ollama|openai|anthropic|gemini|claude-code --model NAME [--jobs N]"); process.exit(2); }
  const jar = option("--jar", join(here, "..", "target", "hls-analyzer.jar"));
  const through = provider === "claude-code" ? "anthropic" : provider;
  const tmp = mkdtempSync(join(tmpdir(), "hls-review-"));

  const answers = []; // by the number of the playlist, which is the first part of the path
  const proxy = createServer(async (q, a) => {
    const chunks = []; for await (const c of q) chunks.push(c);
    const [, i, path] = q.url.match(/^\/(\d+)(\/.*)$/) ?? [];
    const headers = Object.fromEntries(Object.entries(q.headers).filter(([k]) => !/^(host|connection|content-length|upgrade|http2-settings|accept-encoding)$/.test(k)));
    let r;
    for (let wait = 5; ; wait *= 3) {
      try {
        if (provider === "claude-code") r = await askClaudeCode(JSON.parse(Buffer.concat(chunks)), tmp);
        else {
          const reply = await fetch(new URL(HOSTS[provider]).origin + path, { method: q.method, headers, body: Buffer.concat(chunks) });
          r = { status: reply.status, body: await reply.json() };
        }
      } catch (e) { r = { status: 502, body: { error: { message: String(e) } } }; }
      if (!(r.status === 429 || r.status >= 500) || wait > 45) break;
      await new Promise((next) => setTimeout(next, wait * 1000));
    }
    if (r.status === 200) answers[i] = { raw: answer(r.body), tokens: used(r.body) };
    a.writeHead(r.status, { "content-type": "application/json" }).end(JSON.stringify(r.body));
  });
  await new Promise((r) => proxy.listen(0, "127.0.0.1", r));
  const base = (i) => `http://127.0.0.1:${proxy.address().port}/${i}${new URL(HOSTS[provider]).pathname.replace(/\/$/, "")}`;

  const cases = readdirSync(join(here, "valid")).sort().flatMap((f) => {
    const text = readFileSync(join(here, "valid", f), "utf8");
    if (argv.includes("--valid-only")) return [{ name: f, text, valid: true }];
    return [{ name: f, text, valid: true }, ...[0, 1, 2, 3].map((n) => ({ name: `${n}-${f}`, text: planted(f, text, n), valid: false }))];
  }).slice(0, +option("--limit", 1e9));
  const results = [], seconds = [];
  const one = async (i) => {
    const c = cases[i], file = join(tmp, c.name), start = performance.now();
    writeFileSync(file, c.text);
    const r = await run("java", ["-jar", jar, "-q", "-f", "json", "--segments", "0", "--variants", "none", "--interstitials", "0", "--ai-provider", through,
      "--model", model, file], { env: { [`${through.toUpperCase()}_BASE_URL`]: base(i), ...(provider === "claude-code" && { ANTHROPIC_API_KEY: "not-needed" }) } });
    const took = (performance.now() - start) / 1000;
    if (!c.valid) seconds.push(took);
    let report = null;
    try { report = JSON.parse(r.out); } catch { console.error(r.err); }
    const { raw = null, tokens = null } = answers[i] ?? {};
    results[i] = { name: c.name, valid: c.valid, report, raw, tokens, before: raw && report ? { ...score(raw, report), ...words(raw, c.text) } : null,
      after: report?.ai ? score(report.ai, report) : null };
    console.error(`${results.filter(Boolean).length}/${cases.length} ${c.name} ${took.toFixed(0)} s ${report?.ai ? "" : "no review: " + (report?.notes ?? []).join(" ")}`);
  };
  try {
    let next = 0;
    await Promise.all(Array.from({ length: jobs }, async () => { while (next < cases.length) await one(next++); }));
  } finally {
    rmSync(tmp, { recursive: true, force: true });
    proxy.closeAllConnections(); proxy.close();
  }
  const sum = (which) => results.map((r) => r[which]).filter(Boolean).reduce((a, s) => { for (const k in s) a[k] = (a[k] ?? 0) + s[k]; return a; }, {});
  const reviews = results.filter((r) => r.raw && !r.valid);
  const totals = { date: new Date().toISOString().slice(0, 10), version: results.find((r) => r.report)?.report.version, provider, model,
    answeredBy: [...new Set(results.map((r) => r.report?.ai?.model).filter(Boolean))].join(", "), ...(provider === "claude-code" && { effort: effort(model) }),
    playlists: cases.length, valid: cases.filter((c) => c.valid).length, answered: results.filter((r) => r.after).length,
    validSentToTheModel: results.filter((r) => r.valid && r.raw).length,
    medianSeconds: +(seconds.sort((a, b) => a - b)[seconds.length >> 1] ?? 0).toFixed(1), tokens: sum("tokens"),
    findings: reviews.reduce((n, r) => n + new Set(r.report.findings.map((f) => f.code)).size, 0),
    modelAlone: sum("before"), shown: sum("after") };
  if (argv.includes("--valid-only")) Object.assign(totals, said(results));
  if (option("--details")) writeFileSync(option("--details"), JSON.stringify(results, null, 1));
  if (!argv.includes("--limit")) writeFileSync(join(here, "results", `review-${model.replace(/[^\w.-]/g, "_")}${argv.includes("--valid-only") ? `-valid-${totals.version}` : ""}.json`), JSON.stringify(totals, null, 2) + "\n");
  console.log(JSON.stringify(totals, null, 2));
}

/** What a model says about playlists without a mistake. Only versions before 1.0 ask one. */
export function said(results) {
  const reviews = results.map((r) => r.raw).filter(Boolean), count = (status) => reviews.filter((r) => r.status === status).length;
  const made = (severity) => reviews.flatMap(issuesOf).filter((i) => String(i.severity).toLowerCase() === severity).length;
  return { saidFail: count("FAIL"), saidWarn: count("WARN"), saidOk: count("OK"), madeUpErrors: made("error"), madeUpWarnings: made("warning") };
}

const NAMES = { llama2: "Llama 2 (7B)" };

/** claude-opus-5-6 as "Claude Opus 5.6", gpt-6-luna as "GPT-6 Luna". A local model keeps its name. */
export function title(model) {
  const [maker, ...rest] = model.replace(/(?<=\d)-(?=\d)/g, ".").split("-").map((w) => w.charAt(0).toUpperCase() + w.slice(1));
  if (maker === "Gpt") return `GPT-${rest.join(" ")}`;
  return NAMES[model] ?? (["Claude", "Gemini"].includes(maker) ? [maker, ...rest].join(" ") : model);
}

const WAY = { ollama: "local", openai: "API", anthropic: "API", gemini: "API", "claude-code": "Claude Code" };

/** The tables in the documentation, from the files in results/. */
export function tables(files) {
  const all = files.filter((r) => r.modelAlone && !("saidFail" in r)).sort((a, b) => (a.provider === "ollama") - (b.provider === "ollama") || a.model.localeCompare(b.model));
  const valid = files.filter((r) => "saidFail" in r).sort((a, b) => (a.provider === "ollama") - (b.provider === "ollama") || a.model.localeCompare(b.model));
  const row = (cells) => `| ${cells.join(" | ")} |`, n = (r) => r.playlists - r.valid;
  return {
    reviews: [row(["Model", "Asked through", "Right status", "Errors it names", "Codes that no check reported", "Points with the right severity", "Median time"]), "|---|---|---|---|---|---|---|",
      ...all.map((r) => { const m = r.modelAlone; return row([title(r.model), WAY[r.provider], `${m.statusRight} of ${n(r)}`, `${m.errorsNamed} of ${m.errors}`, m.codesInvented, `${m.severitiesRight} of ${m.issues}`, `${Math.round(r.medianSeconds)} s`]); })].join("\n"),
    valid: [row(["Model", "Said OK", "Said WARN", "Said FAIL", "Errors that don't exist"]), "|---|---|---|---|---|",
      ...valid.map((r) => row([title(r.model), r.saidOk, r.saidWarn, r.saidFail, r.madeUpErrors]))].join("\n"),
    alone: [row(["Model", "Mistakes it found", "Correct playlists with an error that it saw", "Median time"]), "|---|---|---|---|",
      ...files.filter((r) => "found" in r).sort((a, b) => a.model.localeCompare(b.model))
        .map((r) => row([title(r.model), `${r.found} of ${r.examples}`, `${r.correctedWithErrors} of ${r.corrected}`, `${r.medianSeconds.toFixed(1)} s`]))].join("\n"),
  };
}

/** Puts the tables between their marks: <!-- table: name --> and <!-- end --> */
export function filled(text, made) {
  return text.replace(/(<!-- table: (\w+) -->\n)((?:(?!<!--)[^])*)(<!-- end -->)?/g, (_, start, name, old, end) => {
    if (!made[name]) throw new Error(`there is no table "${name}"`);
    if (!end) throw new Error(`the table "${name}" has no <!-- end --> after it`);
    return `${start}${made[name]}\n${end}`;
  });
}

export const TABLES_IN = [join(here, "README.md"), join(here, "..", "docs", "ai-review.md"), join(here, "..", "docs", "articles", "what-a-model-sees-in-a-playlist.md")];
export const results = () => readdirSync(join(here, "results")).filter((f) => /^(review|alone)-/.test(f)).map((f) => JSON.parse(readFileSync(join(here, "results", f), "utf8")));

function writeTables() {
  const made = tables(results());
  for (const file of TABLES_IN) writeFileSync(file, filled(readFileSync(file, "utf8"), made));
}

if (started(import.meta.url)) await main();
