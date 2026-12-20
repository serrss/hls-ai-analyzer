// Records the demo on the home page and in the README: a real terminal session, drawn frame by frame.
// Writes site/src/demo.mp4 and demo.webp (its poster), the same for phones as demo-small, site/samples/demo.json (when each step starts)
// and docs/demo.gif.
// Needs ffmpeg and Google Chrome (or CHROME=/path/to/it). Usage (after `mvn package`):
//   node site/tools/demo.mjs
import { execFileSync, spawn, spawnSync } from "node:child_process";
import { copyFileSync, createReadStream, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { dirname, join, normalize } from "node:path";
import { fileURLToPath } from "node:url";

const site = join(dirname(fileURLToPath(import.meta.url)), "..");
const root = join(site, "..");
const chromePath = process.env.CHROME ?? "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
const COLS = 104, ROWS = 31;
const WIDE = { name: "demo", width: 1000, height: 625, scale: 1.6 };
const SMALL = { name: "demo-small", width: 490, height: 660, scale: 2 };
const dir = mkdtempSync(join(tmpdir(), "demo-"));
const limit = setTimeout(() => { console.error("took too long"); process.exit(1); }, 300_000);
let chrome, server;
process.on("exit", () => { chrome?.kill("SIGKILL"); rmSync(dir, { recursive: true, force: true, maxRetries: 5 }); });

// ---------- The stream: two variants, and three mistakes in the playlists ----------
const work = join(dir, "stream");
for (const [name, size, rate, profile] of [["720p", "1280x720", "2500k", "high"], ["360p", "640x360", "700k", "main"]]) {
  mkdirSync(join(work, name), { recursive: true });
  execFileSync("ffmpeg", ["-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", `testsrc2=size=${size}:rate=25:duration=24`,
    "-f", "lavfi", "-i", "sine=frequency=440:duration=24:sample_rate=48000", "-c:v", "libx264", "-preset", "veryfast", "-profile:v", profile,
    "-level", "3.1", "-b:v", rate, "-maxrate", rate, "-bufsize", rate, "-g", "50", "-keyint_min", "50", "-sc_threshold", "0", "-pix_fmt", "yuv420p",
    "-c:a", "aac", "-b:a", "128k", "-f", "hls", "-hls_time", "4", "-hls_playlist_type", "vod", "-hls_segment_type", "fmp4",
    "-hls_segment_filename", "seg%d.m4s", "index.m3u8"], { cwd: join(work, name) });
}
const low = join(work, "360p", "index.m3u8"), master = join(work, "master.m3u8");
const good = readFileSync(low, "utf8");
writeFileSync(low, good.replace("TARGETDURATION:4", "TARGETDURATION:3"));
const variants = (bandwidth, audio) => `#EXTM3U
#EXT-X-VERSION:7
#EXT-X-INDEPENDENT-SEGMENTS
#EXT-X-STREAM-INF:BANDWIDTH=${bandwidth},CODECS="avc1.64001f,mp4a.40.2",RESOLUTION=1280x720,FRAME-RATE=25${audio}
720p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=1100000,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=640x360,FRAME-RATE=25
360p/index.m3u8
`;
writeFileSync(master, variants(1800000, ',AUDIO="stereo"'));
const git = (...a) => execFileSync("git", ["-c", "user.name=demo", "-c", "user.email=demo@example.com", ...a], { cwd: work });
git("init", "-q"); git("add", "."); git("commit", "-qm", "stream");
copyFileSync(join(root, "target", "hls-analyzer.jar"), join(work, "hls-analyzer.jar"));

server = createServer((q, r) => {
  const file = join(work, normalize(new URL(q.url, "http://x").pathname));
  if (!file.startsWith(work) || !existsSync(file)) { r.writeHead(404).end(); return; }
  r.writeHead(200, { "content-type": file.endsWith(".m3u8") ? "application/vnd.apple.mpegurl" : "video/mp4" });
  createReadStream(file).pipe(r);
});
await new Promise((ok) => server.listen(8080, "127.0.0.1", ok));

// ---------- The session ----------
/** Runs a command in a terminal of its own, so that it prints what it prints for people. */
const run = (command) => new Promise((ok) => {
  const p = spawn("script", ["-q", "/dev/null", "sh", "-c", `stty cols ${COLS} rows ${ROWS}; ${command}`], { cwd: work, stdio: ["ignore", "pipe", "inherit"],
    env: { ...process.env, TERM: "xterm-256color", GIT_PAGER: "cat", HLS_HEADERS: "", OPENAI_API_KEY: "", ANTHROPIC_API_KEY: "", GEMINI_API_KEY: "" } });
  let out = "";
  p.stdout.on("data", (d) => { out += d; });
  p.on("close", () => ok(out.replace(/^\^D[\b]*/, "").replace(/\r/g, "").replace(/\n+$/, "")));
});
const check = "java -jar hls-analyzer.jar --no-ai http://localhost:8080/master.m3u8";
const session = [];
const step = async (command, read) => session.push({ command, output: await run(command), read });
await step(check, 8);
await step("java -jar hls-analyzer.jar --explain GROUP_NOT_FOUND", 4.5);
writeFileSync(master, variants(3200000, "")); writeFileSync(low, good);
await step("git diff --color -U0 | grep '#EXT'", 4.5);
await step(check, 5);
server.close();
if (process.argv.includes("--text")) { session.forEach((s) => console.log("$ " + s.command + "\n" + s.output + "\n")); process.exit(0); }

// ---------- Draw it ----------
chrome = spawn(chromePath, ["--headless=new", "--remote-debugging-port=0", `--user-data-dir=${join(dir, "chrome")}`, "--no-first-run", "about:blank"],
  { stdio: ["ignore", "ignore", "pipe"] });
const ws = new WebSocket(await new Promise((ok, no) => {
  let s = "";
  chrome.stderr.on("data", (d) => { s += d; const m = s.match(/ws:\/\/\S+/); if (m) ok(m[0]); });
  chrome.on("exit", () => no(new Error("Chrome ended: " + s)));
}));
await new Promise((ok, no) => { ws.onopen = ok; ws.onerror = no; });
let id = 0;
const waiting = new Map();
ws.onmessage = (m) => { const d = JSON.parse(m.data); const w = waiting.get(d.id); if (w) { waiting.delete(d.id); d.error ? w.no(new Error(d.error.message)) : w.ok(d.result); } };
const raw = (method, params = {}, sessionId) => new Promise((ok, no) => { waiting.set(++id, { ok, no }); ws.send(JSON.stringify({ id, method, params, sessionId })); });
const { targetId } = await raw("Target.createTarget", { url: "about:blank" });
const { sessionId } = await raw("Target.attachToTarget", { targetId, flatten: true });
const send = (m, p) => raw(m, p, sessionId);
const { frameTree } = await send("Page.getFrameTree");
await send("Page.setDocumentContent", { frameId: frameTree.frame.id, html: `<!doctype html><meta charset="utf-8"><style>
  body { margin: 0; background: #101013; color: #cfcdc8; font: 14.6px/19px "SF Mono", Menlo, monospace; overflow: hidden; }
  pre { box-sizing: border-box; margin: 0; padding: 18px 24px; font: inherit; white-space: pre-wrap; word-break: break-all; } div { min-height: 19px; }
  .demo-small { padding: 17px 16px; word-break: normal; overflow-wrap: anywhere; } .demo-small div { padding-left: 2ch; text-indent: -2ch; } .demo-small .in { padding-left: 4ch; text-indent: 0; }
  .p { color: #85858f; } .c { color: #f3f1ec; } i { display: inline-block; width: 1ch; height: 17px; vertical-align: -3px; background: #f3f1ec; }
  .a1 { color: #f3f1ec; font-weight: 700; } .a2 { color: #85858f; } .a31 { color: #ff7a5c; } .a32 { color: #74d99f; } .a33 { color: #eeb24a; } .a36 { color: #9db8d9; }
</style><pre></pre>` });
const escape = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;");
/** Terminal colours to HTML. Each line must stand on its own, because the window cuts off the ones at the top. */
const html = (line) => {
  let open = [];
  return line.split(/(\x1b\[[\d;]*[mK])/).map((part) => {
    const m = part.match(/^\x1b\[([\d;]*)([mK])$/);
    if (!m) return part && (open.length ? `<span class="${open.map((c) => "a" + c).join(" ")}">${escape(part)}</span>` : escape(part));
    if (m[2] === "m") for (const c of (m[1] || "0").split(";")) open = +c === 0 ? [] : [...open, +c];
    return "";
  }).join("");
};
const prompt = '<span class="p">$</span> ';
const round = (s) => Math.round(s * 10) / 10;
/** Draws the session in a window of this size. Returns the pictures, how long to show each, and when the steps start. The
 *  analyzer wraps its text for a wide terminal; the small window puts those lines together again and wraps them to its width. */
async function film({ name, width, height, scale }) {
  const small = name === SMALL.name;
  await send("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: scale, mobile: false });
  await send("Runtime.evaluate", { expression: `document.querySelector("pre").className = "${name}"` });
  const frames = [], starts = [], length = () => round(frames.reduce((n, f) => n + f.seconds, 0));
  let lines = [], last = "", poster;
  const draw = async (current, seconds) => {
    const content = [...lines, ...(current === null ? [] : [current])].map((l) => `<div${l.in ? ' class="in"' : ""}>${l.html}</div>`).join("");
    if (content === last) { frames.at(-1).seconds += seconds; return; }
    last = content;
    await send("Runtime.evaluate", { expression: `{ const pre = document.querySelector("pre"); pre.innerHTML = ${JSON.stringify(content)}; while (pre.offsetHeight > ${height}) pre.firstChild.remove(); } new Promise((ok) => requestAnimationFrame(() => requestAnimationFrame(ok)))`, awaitPromise: true });
    const file = join(dir, `${name}-${frames.length}.png`);
    writeFileSync(file, Buffer.from((await send("Page.captureScreenshot", { format: "png" })).data, "base64"));
    frames.push({ file, seconds });
  };
  for (const [i, { command, output, read }] of session.entries()) {
    if (i) lines.push({ html: "" });
    starts.push(length());
    await draw({ html: prompt + "<i></i>" }, 0.6);
    for (let n = 4; n < command.length + 4; n += 4) {
      const typed = command.slice(0, n);
      await draw({ html: `${prompt}<span class="c">${escape(typed)}</span><i></i>` }, /[ /]$/.test(typed) ? 0.1 : 0.05);
    }
    lines.push({ html: `${prompt}<span class="c">${escape(command)}</span>` });
    await draw(null, 0.4);
    for (const line of output.split("\n")) {
      const inner = small && /^(\x1b\[[\d;]*m)? {8}/.test(line), words = line.replace(/^((?:\x1b\[[\d;]*m)*) +/, "$1");
      if (!inner) lines.push({ html: html(line) });
      else if (lines.at(-1).in) lines[lines.length - 1] = { in: true, html: lines.at(-1).html + " " + html(words) };
      else lines.push({ in: true, html: html(words) });
      await draw(null, 0.05);
    }
    await draw(null, read);
    poster ??= frames.at(-1).file;
  }
  return { name, frames, starts, poster, seconds: frames.reduce((n, f) => n + f.seconds, 0) };
}
const films = [await film(WIDE), await film(SMALL)];
ws.close();

// ---------- Encode it ----------
const ffmpeg = (...a) => execFileSync("ffmpeg", ["-hide_banner", "-loglevel", "error", "-y", ...a]);
const input = ({ name, frames, seconds }) => {
  const list = join(dir, `${name}.txt`);
  writeFileSync(list, frames.map((f) => `file '${f.file}'\nduration ${f.seconds}`).join("\n") + `\nfile '${frames.at(-1).file}'\n`); // or the last one is too short
  return ["-f", "concat", "-safe", "0", "-t", String(seconds), "-i", list];
};
const wide = films[0];
const version = execFileSync("java", ["-jar", "hls-analyzer.jar", "--version"], { cwd: work, encoding: "utf8" }).trim().split(" ").at(-1);
writeFileSync(join(site, "samples", "demo.json"), JSON.stringify({ version, seconds: round(wide.seconds), starts: wide.starts }) + "\n");
for (const f of films) {
  ffmpeg(...input(f), "-vf", "fps=20,scale=out_color_matrix=bt709:out_range=tv,format=yuv420p", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-c:v", "libx264", "-preset", "veryslow", "-crf", "25", "-tune", "animation", "-movflags", "+faststart", join(site, "src", `${f.name}.mp4`));
  ffmpeg("-i", f.poster, "-c:v", "libwebp", "-quality", "86", "-frames:v", "1", join(site, "src", `${f.name}.webp`));
}
ffmpeg(...input(wide), "-vf", "fps=10,scale=1000:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=48:stats_mode=diff[p];[b][p]paletteuse=dither=none:diff_mode=rectangle", join(root, "docs", "demo.gif"));
for (const f of [...films.flatMap((f) => [join(site, "src", `${f.name}.mp4`), join(site, "src", `${f.name}.webp`)]), join(root, "docs", "demo.gif")]) console.log(f.slice(root.length + 1), readFileSync(f).length);
console.log(wide.frames.length + " frames, " + Math.round(wide.seconds) + " s");
clearTimeout(limit);
process.exit(0);
