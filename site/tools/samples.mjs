// Runs the analyzer on every playlist in site/samples and saves what it found next to it.
// The site shows these results as they are. Usage (after `mvn package`):
//   node site/tools/samples.mjs [path/to/hls-analyzer.jar]
import { execFileSync } from "node:child_process";
import { readdirSync, writeFileSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const jar = resolve(process.argv[2] ?? join(site, "..", "target", "hls-analyzer.jar"));

function analyze(folder, file, args, pick) {
  const dir = join(site, "samples", folder);
  let json;
  try {
    json = execFileSync("java", ["-jar", jar, "--no-ai", "-q", "--segments", "0", "-f", "json", ...args, file], { cwd: dir, encoding: "utf8" });
  } catch (e) {
    if (e.status !== 1) throw e; // 1 means findings, which is the point
    json = e.stdout;
  }
  const { version, status, counts, findings } = JSON.parse(json);
  writeFileSync(join(dir, file.replace(/\.(m3u8|har)$/, ".json")), JSON.stringify({ version, status, counts, findings: findings.map(pick) }, null, 2) + "\n");
  console.log(`${folder}/${file}: ${status}, ${findings.length} finding(s)`);
}

// Single playlists.
for (const folder of ["single", "game"]) {
  for (const file of readdirSync(join(site, "samples", folder)).filter((f) => f.endsWith(".m3u8")).sort()) {
    analyze(folder, file, ["--variants", "none", ...(file === "apple.m3u8" ? ["--profile", "apple"] : [])],
      ({ severity, code, message, line, reference }) => ({ severity, code, message, line, reference }));
  }
}

// The example on the home page, with all its variants. Only the file names are kept, not where they were.
analyze("stream", "master.m3u8", [],
  ({ severity, code, message, source, line, reference }) => ({ severity, code, message, file: basename(source), line, reference }));

// A session of a player, recorded on example.com with three things going wrong.
analyze("session", "session.har", [],
  ({ severity, code, message, source, reference }) => ({ severity, code, message, file: basename(source), reference }));
