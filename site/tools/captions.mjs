// Makes a stream in three qualities whose largest one lost its closed captions, as happens when only some transcoders
// pass them on, runs the analyzer on it, and saves the report in site/samples/captions. The videos are test pictures.
// Needs ffmpeg, no network. Usage (after `mvn package`):
//   node site/tools/captions.mjs [path/to/hls-analyzer.jar]
import { execFileSync, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const jar = resolve(process.argv[2] ?? join(site, "..", "target", "hls-analyzer.jar"));
const out = join(site, "samples", "captions");
const work = mkdtempSync(join(tmpdir(), "hls-captions-"));
const ffmpeg = (...args) => execFileSync("ffmpeg", ["-v", "error", "-y", ...args], { cwd: work, stdio: ["ignore", "ignore", "inherit"] });
const hls = (name) => ["-f", "hls", "-hls_time", "4", "-hls_playlist_type", "vod", "-hls_segment_type", "fmp4",
  "-hls_fmp4_init_filename", `${name}-init.mp4`, "-hls_segment_filename", `${name}-%d.m4s`, `${name}.m3u8`];

const QUALITIES = [
  { name: "360p", size: "640x360", kbps: 800, peak: 3000000, codec: "avc1.42c01e", captions: true },
  { name: "720p", size: "1280x720", kbps: 2000, peak: 7000000, codec: "avc1.42c01f", captions: true },
  { name: "1080p", size: "1920x1080", kbps: 4000, peak: 14000000, codec: "avc1.42c028", captions: false },
];

// CEA-608, channel CC1: load a new caption, "HELLO", show it. The control codes are sent twice, as the standard asks.
const HELLO = [[0x14, 0x20], [0x14, 0x20], [0x48, 0x45], [0x4c, 0x4c], [0x4f, 0x20], [0x14, 0x2f], [0x14, 0x2f]];
const odd = (b) => (b.toString(2).replaceAll("0", "").length % 2 ? b : b | 0x80);

/** Puts a message with two bytes of captions in front of each picture of an H.264 stream. */
function caption(h264) {
  const starts = [], parts = [];
  for (let at = h264.indexOf("\0\0\x01", 0, "latin1"); at >= 0; at = h264.indexOf("\0\0\x01", at + 3, "latin1")) starts.push(at);
  let picture = 0;
  starts.forEach((at, i) => {
    const type = h264[at + 3] & 31;
    if ((type === 1 || type === 5) && h264[at + 4] & 0x80) { // the first slice of a picture
      const [a, b] = HELLO[picture++ % 60] ?? [0, 0];
      const data = [0xb5, 0, 0x31, ...Buffer.from("GA94"), 3, 0x42, 0xff, 0xfc, odd(a), odd(b), 0xfa, 0, 0, 0xff];
      parts.push(Buffer.from([0, 0, 0, 1, 6, 4, data.length, ...data, 0x80]));
    }
    parts.push(h264.subarray(at, starts[i + 1]));
  });
  return Buffer.concat(parts);
}

try {
  for (const q of QUALITIES) {
    ffmpeg("-f", "lavfi", "-i", `testsrc2=s=${q.size}:r=25:d=12`, "-c:v", "libx264", "-preset", "ultrafast", "-b:v", `${q.kbps}k`, "-bf", "0", "-g", "50",
      "-keyint_min", "50", "-sc_threshold", "0", "-pix_fmt", "yuv420p", "-bsf:v", "h264_mp4toannexb,filter_units=remove_types=6", `${q.name}.h264`);
    if (q.captions) writeFileSync(join(work, `${q.name}.h264`), caption(readFileSync(join(work, `${q.name}.h264`))));
    ffmpeg("-f", "h264", "-framerate", "25", "-i", `${q.name}.h264`, "-c", "copy", "-bsf:v", "setts=pts=N/25/TB:dts=N/25/TB", ...hls(q.name));
  }
  for (const [name, tone] of [["main", 440], ["described", 550]]) ffmpeg("-f", "lavfi", "-i", `sine=f=${tone}:d=12`, "-c:a", "aac", "-b:a", "96k", ...hls(name));
  for (const [name, text] of [["en", "[door closes]\nHello."], ["es", "Hola."]]) {
    writeFileSync(join(work, `${name}.vtt`), `WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:0\n\n00:01.000 --> 00:03.000\n${text}\n`);
    writeFileSync(join(work, `${name}.m3u8`), `#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:12\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:12,\n${name}.vtt\n#EXT-X-ENDLIST\n`);
  }
  const HEARD = "public.accessibility.transcribes-spoken-dialog,public.accessibility.describes-music-and-sound", SEEN = "public.accessibility.describes-video";
  const media = (type, group, name, language, more) => `#EXT-X-MEDIA:TYPE=${type},GROUP-ID="${group}",NAME="${name}",LANGUAGE="${language}",AUTOSELECT=YES,${more}`;
  writeFileSync(join(work, "master.m3u8"), [
    "#EXTM3U", "#EXT-X-VERSION:7", "#EXT-X-INDEPENDENT-SEGMENTS",
    media("AUDIO", "sound", "English", "en", 'DEFAULT=YES,URI="main.m3u8"'),
    media("AUDIO", "sound", "English, described", "en", `CHARACTERISTICS="${SEEN}",URI="described.m3u8"`),
    media("SUBTITLES", "text", "English (SDH)", "en", `CHARACTERISTICS="${HEARD}",URI="en.m3u8"`),
    media("SUBTITLES", "text", "Español", "es", 'URI="es.m3u8"'),
    media("CLOSED-CAPTIONS", "cc", "English", "en", 'INSTREAM-ID="CC1"'),
    ...QUALITIES.flatMap((q) => [`#EXT-X-STREAM-INF:BANDWIDTH=${q.peak},RESOLUTION=${q.size},FRAME-RATE=25,CODECS="${q.codec},mp4a.40.2",AUDIO="sound",SUBTITLES="text",CLOSED-CAPTIONS="cc"`, `${q.name}.m3u8`]),
  ].join("\n") + "\n");
  const run = spawnSync("java", ["-jar", jar, "--no-ai", "-q", "--segments", "3", "-f", "json", "master.m3u8"], { cwd: work, encoding: "utf8", maxBuffer: 1 << 26 });
  if (run.status > 1) throw new Error(run.stderr);
  const report = JSON.parse(run.stdout), local = /file:[^"\s]*\/hls-captions-[^/"]+\//g;
  const { version, counts, findings, accessibility } = JSON.parse(JSON.stringify(report).replace(local, "https://example.com/film/"));
  mkdirSync(out, { recursive: true });
  writeFileSync(join(out, "report.json"), `${JSON.stringify({ version, counts, findings, accessibility }, null, 2)}\n`);
  console.log(`${findings.length} finding(s): ${findings.map((f) => f.code).join(", ")}`);
} finally {
  rmSync(work, { recursive: true, force: true });
}
