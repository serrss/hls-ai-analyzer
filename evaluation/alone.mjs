// Measures what a model finds in a playlist by itself, when no check has told it anything. Each example of docs/EXAMPLES.md is
// asked about twice: with its one mistake, and corrected. The corrected ones have none that the checks know.
//   node evaluation/alone.mjs --model claude-opus-5-6 [--jobs N] [--limit N] [--details FILE]
// Asks Claude through Claude Code (`claude -p`), or a local model with "--provider ollama". Needs the JavaScript module:
//   mvn -q install -DskipTests && mvn -q -f web/pom.xml package
import { spawn } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { started } from "./mutate.mjs";

const here = dirname(fileURLToPath(import.meta.url));

export const INSTRUCTIONS = `You review HTTP Live Streaming (HLS) playlists. The rules are RFC 8216 and the draft of its second edition, draft-pantos-hls-rfc8216bis.
The playlist comes with a number before each line. List every place where it breaks a rule or will cause trouble in players: the number of the line, the severity ("error" when a rule is broken, "warning" when it only causes trouble in some players) and one sentence that says why.
Many playlists are correct. Then the list is empty. Leave out matters of style, and what can't be seen in the text, such as the content of the segments.`;

export const FORM = { type: "object", additionalProperties: false, required: ["mistakes"], properties: { mistakes: { type: "array", items: {
  type: "object", additionalProperties: false, required: ["line", "severity", "why"],
  properties: { line: { type: "integer" }, severity: { type: "string", enum: ["error", "warning"] }, why: { type: "string" } } } } } };

/** The examples of the documentation, as pairs: the wrong lines, the right lines, and where the wrong ones differ. */
export function pairs(text) {
  return [...text.matchAll(/^### `(\w+)`\n\n```diff\n([^]*?)\n```$/gm)].map(([, code, diff]) => {
    const lines = diff.split("\n").map((l) => ({ mark: l[0], text: l.slice(1) }));
    const wrong = lines.filter((l) => l.mark !== "+"), right = lines.filter((l) => l.mark !== "-");
    // A line that is only missing has no number of its own: then it is the one that should come after it, or the last one.
    const places = new Set(wrong.flatMap((l, i) => l.mark === "-" ? [i + 1] : []));
    let at = 0;
    for (const l of lines) { if (l.mark !== "+") at++; else if (wrong[at - 1]?.mark !== "-") places.add(Math.min(at + 1, wrong.length)); }
    return { code, wrong: wrong.map((l) => l.text), right: right.map((l) => l.text), places: [...places] };
  });
}

/** Whether one of the lines that the model names is where the mistake is. One line above or below counts, too. */
export const found = (mistakes, places) => mistakes.some((m) => places.some((p) => Math.abs(p - m.line) <= 1));

const run = (command, args, { cwd, input } = {}) => new Promise((done) => {
  const p = spawn(command, args, { cwd, stdio: ["pipe", "pipe", "pipe"], timeout: 400_000 });
  p.stdin.on("error", () => {}).end(input ?? "");
  p.on("error", (e) => done({ out: "", err: String(e) }));
  let out = "", err = "";
  p.stdout.on("data", (d) => out += d); p.stderr.on("data", (d) => err += d);
  p.on("close", () => done({ out, err }));
});

const ASK = {
  async "claude-code"(model, text, cwd) {
    const r = await run("claude", ["-p", "--model", model, "--effort", "medium", "--system-prompt", INSTRUCTIONS, "--json-schema", JSON.stringify(FORM),
      "--tools", "", "--setting-sources", "", "--strict-mcp-config", "--safe-mode", "--no-session-persistence", "--output-format", "json"], { cwd, input: text });
    const d = JSON.parse(r.out);
    if (d.is_error || !d.structured_output) throw new Error(String(d.result ?? d.subtype).slice(0, 200));
    return d.structured_output.mistakes;
  },
  async ollama(model, text) {
    const r = await fetch("http://localhost:11434/api/chat", { method: "POST", body: JSON.stringify({ model, stream: false, format: FORM, options: { temperature: 0 },
      messages: [{ role: "system", content: INSTRUCTIONS }, { role: "user", content: text }] }) });
    return JSON.parse((await r.json()).message.content).mistakes;
  },
};

async function main() {
  const argv = process.argv.slice(2), option = (name, otherwise) => argv.includes(name) ? argv[argv.indexOf(name) + 1] : otherwise;
  const provider = option("--provider", "claude-code"), model = option("--model"), jobs = +option("--jobs", 4);
  if (!ASK[provider] || !model) { console.error("usage: node evaluation/alone.mjs [--provider claude-code|ollama] --model NAME [--jobs N]"); process.exit(2); }
  const checker = await import(pathToFileURL(join(here, "..", "web", "target", "hls-checker.js")).href);
  const check = (lines) => checker.check([{ url: "https://example.com/stream/playlist.m3u8", text: `${lines.join("\n")}\n` }], { now: Date.parse("2026-01-01T12:00:00Z") }).findings;
  const all = pairs(readFileSync(join(here, "..", "docs", "EXAMPLES.md"), "utf8")).map((p) => {
    const finding = check(p.wrong).find((f) => f.code === p.code);
    return { ...p, severity: finding?.severity, places: finding?.line ? [...p.places, finding.line] : p.places, rest: check(p.right).length };
  });
  // Only what the specification itself calls wrong: not Apple's rules, which need a profile, and no hints.
  const chosen = all.filter((p) => p.severity === "ERROR" && !p.rest).filter((_, i) => i < +option("--limit", Infinity));
  const tasks = chosen.flatMap((p) => [{ ...p, asked: "wrong" }, { ...p, asked: "right" }]);
  const tmp = mkdtempSync(join(tmpdir(), "hls-alone-")), answers = [], seconds = [];
  let next = 0;
  await Promise.all(Array.from({ length: jobs }, async () => {
    while (next < tasks.length) {
      const i = next++, t = tasks[i], started = performance.now();
      for (let left = 3; left && !answers[i]; left--) {
        try { answers[i] = { code: t.code, asked: t.asked, places: t.places, lines: t[t.asked], mistakes: await ASK[provider](model, t[t.asked].map((l, n) => `${n + 1}  ${l}`).join("\n"), tmp) }; }
        catch (e) { if (left === 1) console.error(`${t.code}: ${e.message}`); else await new Promise((r) => setTimeout(r, 5000)); }
      }
      seconds.push((performance.now() - started) / 1000);
      if (seconds.length % 20 === 0) console.error(`${seconds.length}/${tasks.length}`);
    }
  }));
  rmSync(tmp, { recursive: true, force: true });
  const of = (asked) => answers.filter((a) => a?.asked === asked), wrong = of("wrong"), right = of("right");
  const errors = (a) => a.mistakes.filter((m) => m.severity === "error").length;
  const totals = { date: new Date().toISOString().slice(0, 10), version: checker.version(), provider, model, examples: wrong.length,
    found: wrong.filter((a) => found(a.mistakes, a.places)).length, saidNothing: wrong.filter((a) => !a.mistakes.length).length,
    corrected: right.length, correctedWithErrors: right.filter(errors).length, errorsInCorrected: right.reduce((n, a) => n + errors(a), 0),
    correctedWithWarnings: right.filter((a) => a.mistakes.length > errors(a)).length, medianSeconds: +seconds.sort((a, b) => a - b)[seconds.length >> 1].toFixed(1) };
  if (option("--details")) writeFileSync(option("--details"), JSON.stringify(answers, null, 1));
  if (!argv.includes("--limit")) writeFileSync(join(here, "results", `alone-${model.replace(/[^\w.-]/g, "_")}.json`), JSON.stringify(totals, null, 2) + "\n");
  console.log(JSON.stringify(totals, null, 2));
}

if (started(import.meta.url)) await main();
