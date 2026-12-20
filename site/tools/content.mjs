// Makes a short stream in four qualities with three faults that no playlist shows, runs the analyzer with --content
// on it, and saves the report and its pictures in site/samples/content. The pictures are from Big Buck Bunny,
// (c) Blender Foundation, CC BY 3.0. Needs ffmpeg and a network. Usage (after `mvn package`):
//   node site/tools/content.mjs [path/to/hls-analyzer.jar]
import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const FILM = "https://test-streams.mux.dev/x36xhzz/url_0/193039199_mp4_h264_aac_hd_7.m3u8";
const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const jar = resolve(process.argv[2] ?? join(site, "..", "target", "hls-analyzer.jar"));
const work = mkdtempSync(join(tmpdir(), "hls-content-"));
const out = join(site, "samples", "content");
const ffmpeg = (...args) => execFileSync("ffmpeg", ["-v", "error", "-y", ...args], { cwd: work, stdio: ["ignore", "ignore", "inherit"] });

// What is wrong with each quality: it starts 1.5 s too early in the film, is black for a while, or is too quiet.
const QUALITIES = [
  { name: "720p", size: "1280x720", kbps: 2600, peak: 3600 },
  { name: "540p", size: "960x540", kbps: 1500, peak: 2100, video: "drawbox=enable='between(t,12,18)':color=black:t=fill" },
  { name: "360p", size: "640x360", kbps: 800, peak: 1200, start: 2.5 },
  { name: "240p", size: "426x240", kbps: 400, peak: 700, audio: "volume=-9dB" },
];

try {
  ffmpeg("-ss", "60", "-t", "34", "-i", FILM, "-c", "copy", "-bsf:a", "aac_adtstoasc", "film.mp4");
  for (const q of QUALITIES) {
    mkdirSync(join(work, q.name));
    ffmpeg("-ss", String(q.start ?? 4), "-i", "film.mp4", "-t", "24", "-vf", `${q.video ?? "null"},scale=${q.size.replace("x", ":")}`,
      "-af", q.audio ?? "anull", "-c:v", "libx264", "-preset", "medium", "-b:v", `${q.kbps}k`, "-maxrate", `${q.kbps}k`, "-bufsize", `${q.kbps * 2}k`,
      "-r", "30", "-g", "60", "-keyint_min", "60", "-sc_threshold", "0", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k", "-ac", "2",
      "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod", "-hls_flags", "independent_segments", "-hls_segment_type", "fmp4",
      "-hls_segment_filename", `${q.name}/%d.m4s`, `${q.name}/index.m3u8`);
  }
  writeFileSync(join(work, "master.m3u8"), ["#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-INDEPENDENT-SEGMENTS", ...QUALITIES.flatMap((q) => [
    `#EXT-X-STREAM-INF:BANDWIDTH=${q.peak}000,RESOLUTION=${q.size},FRAME-RATE=30.000,CODECS="avc1.64001F,mp4a.40.2"`, `${q.name}/index.m3u8`])].join("\n") + "\n");

  const analyze = (format) => {
    const r = spawnSync("java", ["-jar", jar, "--no-ai", "-q", "--content", "--segments", "4", "-f", format, "master.m3u8"], { cwd: work, encoding: "utf8", maxBuffer: 1 << 26 });
    if (r.status !== 1) throw new Error(`the analyzer ended with ${r.status}: ${r.stderr}`); // 1 means findings, which is the point
    return r.stdout;
  };
  const html = analyze("html").replace(/file:\/\/[^<"]*\/master\.m3u8/g, "master.m3u8");
  if (html.includes(work)) throw new Error("the report says where it was made");
  const { version, status, counts, playlists, findings } = JSON.parse(analyze("json"));
  const short = (uri) => uri.split("/").slice(-2).join("/");
  rmSync(out, { recursive: true, force: true });
  mkdirSync(out, { recursive: true });
  const rows = playlists.filter((p) => p.role === "variant").map((p, i) => ({
    name: QUALITIES[i].name, size: QUALITIES[i].size, loudness: p.segments.map((s) => s.content.loudness),
    findings: findings.filter((f) => f.source === p.uri).map(({ severity, code, message }) => ({ severity, code, message })),
  }));
  const pictures = [...html.matchAll(/src="data:image\/jpeg;base64,([^"]+)"/g)].map((m) => Buffer.from(m[1], "base64"));
  if (pictures.length !== 16) throw new Error(`${pictures.length} pictures instead of 16`);
  pictures.forEach((p, i) => writeFileSync(join(out, `${rows[i >> 2].name}-${(i % 4) + 1}.jpg`), p));
  writeFileSync(join(out, "report.html"), html);
  writeFileSync(join(out, "report.json"), JSON.stringify({ version, status, counts, rows, findings: findings.map((f) => ({ ...f, source: short(f.source) })) }, null, 2) + "\n");
  console.log(`content: ${status}, ${findings.map((f) => f.code).join(", ")}`);
} finally {
  rmSync(work, { recursive: true, force: true });
}
