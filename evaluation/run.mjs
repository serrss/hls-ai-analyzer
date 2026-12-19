// Runs the analyzer over evaluation/streams.txt, one stream at a time, and writes the totals to
// evaluation/results/<date>.json. Single streams are not named in the results.
//   node evaluation/run.mjs [path/to/hls-analyzer.jar] [--details FILE]
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const argv = process.argv.slice(2);
const at = argv.indexOf("--details");
const detailsFile = at >= 0 ? argv.splice(at, 2)[1] : null;
const jar = argv[0] ?? join(here, "..", "target", "hls-analyzer.jar");
const ARGS = ["--no-ai", "-q", "--redact", "--segments", "3", "--sample", "spread"];

const streams = readFileSync(join(here, "streams.txt"), "utf8").split("\n").map((l) => l.trim())
  .filter((l) => l && !l.startsWith("#"));

/** Every finding in a report, wherever it is nested. */
function* findings(node) {
  if (Array.isArray(node)) for (const n of node) yield* findings(n);
  else if (node && typeof node === "object") {
    if (typeof node.code === "string" && typeof node.severity === "string") yield node;
    else for (const n of Object.values(node)) yield* findings(n);
  }
}

const median = (xs) => {
  const s = [...xs].sort((a, b) => a - b), m = s.length >> 1;
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
};

const tmp = mkdtempSync(join(tmpdir(), "hls-eval-"));
const runs = [];
try {
  for (const [i, url] of streams.entries()) {
    const out = join(tmp, "report.json");
    rmSync(out, { force: true });
    const start = performance.now();
    const r = spawnSync("java", ["-jar", jar, ...ARGS, "-f", "json", "-o", out, url], { encoding: "utf8", timeout: 300_000 });
    const seconds = (performance.now() - start) / 1000;
    const report = r.status === 0 || r.status === 1 ? JSON.parse(readFileSync(out, "utf8")) : null;
    runs.push({ url, exit: r.status, seconds, report });
    console.error(`${i + 1}/${streams.length} exit ${r.status}, ${seconds.toFixed(1)} s`);
  }
} finally {
  rmSync(tmp, { recursive: true, force: true });
}

const done = runs.filter((r) => r.report);
if (!done.length) { console.error("No stream could be analyzed."); process.exit(1); }
const status = { OK: 0, WARN: 0, FAIL: 0 };
const bySeverity = { ERROR: 0, WARNING: 0, INFO: 0 };
const codes = {};
let playlists = 0;
for (const { report } of done) {
  status[report.status]++;
  playlists += report.playlists?.length ?? 0;
  const seen = new Set();
  for (const f of findings(report)) {
    bySeverity[f.severity]++;
    const c = (codes[f.code] ??= { severity: f.severity, streams: 0, findings: 0 });
    c.findings++;
    if (!seen.has(f.code)) { seen.add(f.code); c.streams++; }
  }
}
const date = new Date().toISOString().slice(0, 10);
const result = {
  date,
  version: done[0].report.version,
  arguments: ARGS.join(" "),
  streams: streams.length,
  analyzed: done.length,
  notFetched: runs.filter((r) => r.exit === 3).length,
  otherFailures: runs.filter((r) => !r.report && r.exit !== 3).length,
  playlists,
  status,
  findings: bySeverity,
  medianSeconds: Number(median(done.map((r) => r.seconds)).toFixed(1)),
  codes: Object.fromEntries(Object.entries(codes).sort(([a, x], [b, y]) => y.streams - x.streams || a.localeCompare(b))),
};
const file = join(here, "results", `${date}.json`);
writeFileSync(file, JSON.stringify(result, null, 2) + "\n");
if (detailsFile) writeFileSync(detailsFile, JSON.stringify(runs, null, 1));
console.log(file);
