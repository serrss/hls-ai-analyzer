// Makes a short stream in six qualities, with resolutions and bitrates from the table in Apple's authoring specification.
// Runs the analyzer with --quality on it and saves what it says in site/samples/quality. The film is Big Buck
// Bunny, (c) Blender Foundation, CC BY 3.0. Needs ffmpeg with libvmaf and a network. Usage (after `mvn package`):
//   node site/tools/quality.mjs [path/to/hls-analyzer.jar]
import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const FILM = "https://test-streams.mux.dev/x36xhzz/url_8/193039199_mp4_h264_aac_fhd_7.m3u8";
const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const jar = resolve(process.argv[2] ?? join(site, "..", "target", "hls-analyzer.jar"));
const out = join(site, "samples", "quality");
const work = mkdtempSync(join(tmpdir(), "hls-quality-"));
const ffmpeg = (...args) => execFileSync("ffmpeg", ["-v", "error", "-y", ...args], { cwd: work, stdio: ["ignore", "ignore", "inherit"] });

const QUALITIES = [["432p", 768, 432, 1100], ["540p", 960, 540, 2000], ["720p", 1280, 720, 3000], ["720p-high", 1280, 720, 4500],
  ["1080p", 1920, 1080, 6000], ["1080p-high", 1920, 1080, 7800]];

try {
  ffmpeg("-ss", "60", "-t", "24", "-i", FILM, "-an", "-c:v", "copy", "film.mp4");
  for (const [name, w, h, kbps] of QUALITIES) {
    mkdirSync(join(work, name));
    ffmpeg("-i", "film.mp4", "-t", "18", "-vf", `scale=${w}:${h}`, "-c:v", "libx264", "-preset", "medium", "-b:v", `${kbps}k`, "-maxrate", `${kbps * 1.1}k`, "-bufsize", `${kbps * 2}k`,
      "-r", "30", "-g", "60", "-keyint_min", "60", "-sc_threshold", "0", "-pix_fmt", "yuv420p", "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod",
      "-hls_flags", "independent_segments", "-hls_segment_type", "fmp4", "-hls_segment_filename", `${name}/%d.m4s`, `${name}/index.m3u8`);
  }
  const master = (peaks) => writeFileSync(join(work, "master.m3u8"), ["#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-INDEPENDENT-SEGMENTS", ...QUALITIES.flatMap(([name, w, h], i) => [
    `#EXT-X-STREAM-INF:BANDWIDTH=${peaks[i]},RESOLUTION=${w}x${h},FRAME-RATE=30.000,CODECS="avc1.640028"`, `${name}/index.m3u8`])].join("\n") + "\n");
  const analyze = (...args) => {
    const r = spawnSync("java", ["-jar", jar, "--no-ai", "-q", "--segments", "3", ...args, "master.m3u8"], { cwd: work, encoding: "utf8", maxBuffer: 1 << 26 });
    if (r.status !== 0) throw new Error(`the analyzer ended with ${r.status}: ${r.stdout}${r.stderr}`);
    return r.stdout;
  };
  master(QUALITIES.map(([, , , kbps]) => Math.round(kbps * 1500)));
  const local = /file:[^"\s]*\/hls-quality-[^/"]+\//g;
  const { version, counts, findings, quality } = JSON.parse(analyze("--quality", "-f", "json").replace(local, ""));
  if (JSON.stringify([findings, quality]).includes(work) || quality.metric !== "VMAF") throw new Error("the report says where it was made, or ffmpeg has no libvmaf");
  mkdirSync(out, { recursive: true });
  writeFileSync(join(out, "report.json"), `${JSON.stringify({ version, counts, findings, quality }, null, 2)}\n`);
  for (const v of quality.variants) console.log(`${v.name}  ${v.bitrateKbps.toFixed(0)} kbps  ${v.score.toFixed(1)}`);
  console.log(`${findings.length} finding(s): ${findings.map((f) => f.message).join("\n")}`);
} finally {
  rmSync(work, { recursive: true, force: true });
}
