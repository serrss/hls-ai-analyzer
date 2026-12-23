// Measures what an AI review makes of findings that are known: 24 playlists with three planted mistakes each. The 6 valid
// ones they are made of must not get to the model: there is nothing to explain, and models make problems up.
// Compares the model's own answer with what the analyzer lets through, and writes evaluation/results/review-<model>.json.
//   node evaluation/review.mjs --provider ollama --model llama2 [--jar FILE] [--details FILE] [--limit N]
// The key comes from the environment, as always (OPENAI_API_KEY, ...). 24 requests are made, which cost money with a paid provider.
import { spawn } from "node:child_process";
import { createServer } from "node:http";
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { WAYS } from "./mutate.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const HOSTS = { ollama: "http://localhost:11434", openai: "https://api.openai.com/v1", anthropic: "https://api.anthropic.com",
  gemini: "https://generativelanguage.googleapis.com/v1beta" };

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

/** Counts for one review against the findings of the checks. */
export function score(review, report) {
  const rank = (s) => ["error", "warning", "info"].indexOf(String(s).toLowerCase());
  const codes = (i) => Array.isArray(i.codes) ? i.codes : [];
  const worst = new Map();
  for (const f of report.findings) if (!worst.has(f.code) || rank(f.severity) < rank(worst.get(f.code))) worst.set(f.code, f.severity);
  const issues = Array.isArray(review.issues) ? review.issues : [];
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

const run = (args, env) => new Promise((done) => {
  const p = spawn("java", args, { env: { ...process.env, ...env }, stdio: ["ignore", "pipe", "pipe"], timeout: 400_000 });
  let out = "", err = "";
  p.stdout.on("data", (d) => out += d); p.stderr.on("data", (d) => err += d);
  p.on("close", (code) => done({ code, out, err }));
});

async function main() {
  const argv = process.argv.slice(2);
  const option = (name, otherwise) => argv.includes(name) ? argv[argv.indexOf(name) + 1] : otherwise;
  const provider = option("--provider", "ollama"), model = option("--model");
  if (!HOSTS[provider] || !model) { console.error("usage: node evaluation/review.mjs --provider ollama|openai|anthropic|gemini --model NAME"); process.exit(2); }
  const jar = option("--jar", join(here, "..", "target", "hls-analyzer.jar"));

  let raw = null;
  const proxy = createServer(async (q, a) => {
    const chunks = []; for await (const c of q) chunks.push(c);
    try {
      const headers = Object.fromEntries(Object.entries(q.headers).filter(([k]) => !/^(host|connection|content-length|upgrade|http2-settings|accept-encoding)$/.test(k)));
      const r = await fetch(new URL(HOSTS[provider]).origin + q.url, { method: q.method, headers, body: Buffer.concat(chunks) });
      const body = await r.text();
      try { raw = answer(JSON.parse(body)); } catch { raw = null; }
      a.writeHead(r.status, { "content-type": "application/json" }).end(body);
    } catch (e) { a.writeHead(502).end(String(e)); }
  });
  await new Promise((r) => proxy.listen(0, "127.0.0.1", r));
  const base = `http://127.0.0.1:${proxy.address().port}${new URL(HOSTS[provider]).pathname.replace(/\/$/, "")}`;

  const cases = readdirSync(join(here, "valid")).sort().flatMap((f) => {
    const text = readFileSync(join(here, "valid", f), "utf8");
    if (argv.includes("--valid-only")) return [{ name: f, text, valid: true }];
    return [{ name: f, text, valid: true }, ...[0, 1, 2, 3].map((n) => ({ name: `${n}-${f}`, text: planted(f, text, n), valid: false }))];
  }).slice(0, +option("--limit", 1e9));
  const tmp = mkdtempSync(join(tmpdir(), "hls-review-"));
  const results = [], seconds = [];
  try {
    for (const [i, c] of cases.entries()) {
      const file = join(tmp, c.name);
      writeFileSync(file, c.text);
      raw = null;
      const start = performance.now();
      const r = await run(["-jar", jar, "-q", "-f", "json", "--segments", "0", "--variants", "none", "--interstitials", "0", "--ai-provider", provider,
        "--model", model, file], { [`${provider.toUpperCase()}_BASE_URL`]: base });
      if (!c.valid) seconds.push((performance.now() - start) / 1000);
      let report = null;
      try { report = JSON.parse(r.out); } catch { console.error(r.err); }
      results.push({ name: c.name, valid: c.valid, report, raw, before: raw && report ? score(raw, report) : null,
        after: report?.ai ? score(report.ai, report) : null });
      console.error(`${i + 1}/${cases.length} ${c.name} ${((performance.now() - start) / 1000).toFixed(0)} s ${report?.ai ? "" : "no review: " + (report?.notes ?? []).join(" ")}`);
    }
  } finally {
    rmSync(tmp, { recursive: true, force: true });
    proxy.closeAllConnections(); proxy.close();
  }
  const sum = (which) => results.map((r) => r[which]).filter(Boolean).reduce((a, s) => { for (const k in s) a[k] = (a[k] ?? 0) + s[k]; return a; }, {});
  const totals = { date: new Date().toISOString().slice(0, 10), version: results.find((r) => r.report)?.report.version, provider, model,
    playlists: cases.length, valid: cases.filter((c) => c.valid).length, answered: results.filter((r) => r.after).length,
    validSentToTheModel: results.filter((r) => r.valid && r.raw).length,
    medianSeconds: +(seconds.sort((a, b) => a - b)[seconds.length >> 1] ?? 0).toFixed(1), modelAlone: sum("before"), shown: sum("after") };
  if (option("--details")) writeFileSync(option("--details"), JSON.stringify(results, null, 1));
  if (!argv.includes("--limit") && !argv.includes("--valid-only")) writeFileSync(join(here, "results", `review-${model.replace(/[^\w.-]/g, "_")}.json`), JSON.stringify(totals, null, 2) + "\n");
  console.log(JSON.stringify(totals, null, 2));
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) await main();
