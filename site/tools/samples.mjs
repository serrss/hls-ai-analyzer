// Runs the analyzer on every playlist in site/samples and saves what it found next to it.
// The site shows these results as they are. Usage (after `mvn package`):
//   node site/tools/samples.mjs [path/to/hls-analyzer.jar]
import { execFileSync } from "node:child_process";
import { readdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const jar = process.argv[2] ?? join(site, "..", "target", "hls-analyzer.jar");

for (const folder of ["hero", "game"]) {
  const dir = join(site, "samples", folder);
  for (const file of readdirSync(dir).filter((f) => f.endsWith(".m3u8")).sort()) {
    const args = ["-jar", jar, "--no-ai", "-q", "--segments", "0", "--variants", "none", "-f", "json", file];
    if (file === "apple.m3u8") args.splice(-1, 0, "--profile", "apple");
    let json;
    try {
      json = execFileSync("java", args, { cwd: dir, encoding: "utf8" });
    } catch (e) {
      if (e.status !== 1) throw e; // 1 means findings, which is the point
      json = e.stdout;
    }
    const { version, status, counts, findings } = JSON.parse(json);
    const result = {
      version, status, counts,
      findings: findings.map(({ severity, code, message, line, reference }) => ({ severity, code, message, line, reference })),
    };
    writeFileSync(join(dir, file.replace(/\.m3u8$/, ".json")), JSON.stringify(result, null, 2) + "\n");
    console.log(`${folder}/${file}: ${status}, ${findings.length} finding(s)`);
  }
}
