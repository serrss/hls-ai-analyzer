// Draws the video of the example on the home page: one frame for each of its twelve segments, in three qualities.
// Frames 6 to 8 are the ad. Nothing in it comes from a real film. Needs cwebp. Usage:
//   node site/tools/frames.mjs
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const src = join(dirname(fileURLToPath(import.meta.url)), "..", "src");
const FRAMES = 12, AD = [5, 6, 7], W = 320, H = 180;

const clamp = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x));
const smooth = (a, b, x) => { const t = clamp((x - a) / (b - a)); return t * t * (3 - 2 * t); };
const mix = (a, b, t) => a.map((c, i) => c + (b[i] - c) * t);
const hex = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
const ramp = (stops, x) => {
  for (let i = 1; i < stops.length; i++) if (x <= stops[i][0]) return mix(stops[i - 1][1], stops[i][1], smooth(stops[i - 1][0], stops[i][0], x));
  return stops.at(-1)[1];
};
const noise = (x) => { const s = Math.sin(x * 127.1) * 43758.5453; return s - Math.floor(s); };
const wave = (x) => Math.sin(x) * 0.5 + Math.sin(x * 2.3 + 1.7) * 0.3 + Math.sin(x * 4.1 + 0.6) * 0.2;

// Evening: the sun goes down, a boat sails past, the sky gets dark.
const DAY = [[0, hex("#3d4f8f")], [0.42, hex("#b0688f")], [0.75, hex("#f39a62")], [1, hex("#ffd08a")]];
const NIGHT = [[0, hex("#0d1030")], [0.45, hex("#2c2354")], [0.8, hex("#7c3a5e")], [1, hex("#c96a52")]];
const evening = (x, y, t) => {
  const horizon = 0.64, dark = smooth(0.15, 1, t);
  const sunX = 1.12, sunY = 0.2 + t * 0.47, sun = Math.hypot(x - sunX, y - sunY);
  const sky = (v) => mix(ramp(DAY, v), ramp(NIGHT, v), dark);
  const light = mix(hex("#ffe9b0"), hex("#ff8a5c"), dark);
  let c;
  if (y < horizon) {
    c = sky(y / horizon);
    const star = noise(Math.floor(x * 90) * 1.3 + Math.floor(y * 90) * 57.7);
    if (star > 0.992 && y < 0.4) c = mix(c, [255, 250, 240], dark * 0.8);
    c = mix(c, light, 0.55 * Math.exp(-sun * 4.2));
    c = mix(c, light, 1 - smooth(0.128, 0.136, sun));
    const cloud = smooth(0.1, 0.5, wave(x * 5 + t * 2.4 + y * 9) - Math.abs(y - 0.3) * 4.4 + 0.1);
    c = mix(c, sky(Math.min(1, y / horizon + 0.35)), cloud * 0.5);
    const far = horizon - 0.07 - 0.05 * wave(x * 3.1 + 0.4), near = horizon - 0.02 - 0.075 * smooth(0.75, 0, x) * (1 + 0.5 * wave(x * 9));
    if (y > far) c = mix(sky(0.5), hex("#2a2349"), 0.5 + dark * 0.3);
    if (y > near) c = mix(hex("#2b2145"), hex("#120f26"), dark);
  } else {
    const d = (y - horizon) / (1 - horizon);
    c = mix(sky(1 - d * 0.75), hex("#141232"), 0.3 + d * 0.4);
    const width = 0.05 + d * 0.16, ripple = Math.sin((1 / (d + 0.14)) * 26 + t * 40) * 0.5 + 0.5;
    c = mix(c, light, smooth(width, 0, Math.abs(x - sunX)) * (0.35 + 0.65 * smooth(0.35, 0.6, ripple)) * (1 - d * 0.35));
  }
  // the boat
  const bx = 0.34 + t * 0.95, by = horizon + 0.07, ink = hex("#0d0b1c");
  const u = (x - bx) / 0.17, v = (by - y) / 0.17;
  if (v > -0.2 && v < 0 && Math.abs(u) < 0.62 + v * 1.1) c = ink;
  if (v > 0.06 && v < 1.75 && u > 0.03 && u < 0.52 * (1 - v / 1.75)) c = mix(hex("#f6e3c8"), hex("#5b3d55"), dark);
  if (v > 0.06 && v < 1.45 && u < -0.03 && u > -0.42 * (1 - v / 1.45)) c = mix(hex("#e7c9ab"), hex("#4a3049"), dark);
  return c;
};

// The ad: a cup of coffee, closer in each frame.
const ad = (x, y, n) => {
  const zoom = [0.82, 1.1, 1.55][n], cx = 0.86, u = (x - cx) / zoom, v = (y - 0.56) / zoom;
  let c = mix(hex("#1c9c93"), hex("#0f6f74"), smooth(0, 1, Math.hypot(u, v) * 1.1));
  const ray = Math.sin(Math.atan2(v + 0.05, u) * 14 + n * 0.5);
  c = mix(c, hex("#2fb3a6"), smooth(0.1, 0.16, ray) * 0.45);
  const plate = Math.hypot(u / 0.42, (v - 0.27) / 0.055);
  c = mix(c, hex("#e9ddc8"), 1 - smooth(0.97, 1.03, plate));
  const half = 0.235 - smooth(-0.14, 0.27, v) ** 2.2 * 0.09, ring = Math.hypot((u - 0.245) / 0.1, (v - 0.02) / 0.1);
  if (ring > 0.62 && ring < 1 && u > 0.18) c = hex("#efe5d3");
  if (v > -0.15 && v < 0.27 && Math.abs(u) < half) c = mix(hex("#fffaf0"), hex("#d9cbb3"), smooth(-0.1, 0.24, u));
  const top = Math.hypot(u / 0.235, (v + 0.15) / 0.05);
  if (top < 1) c = hex("#fffaf0");
  if (top < 0.84) c = hex("#5a2f1c");
  for (const s of [-0.1, 0.02, 0.13]) {
    const bend = Math.sin(v * 22 + s * 30 + n) * 0.02;
    if (v < -0.22 && v > -0.46) c = mix(c, [255, 255, 255], smooth(0.02, 0.004, Math.abs(u - s - bend)) * 0.6 * smooth(-0.46, -0.3, v));
  }
  return c;
};

const draw = (w, h, samples) => {
  const out = Buffer.alloc(w * h * FRAMES * 3);
  for (let f = 0; f < FRAMES; f++) for (let py = 0; py < h; py++) for (let px = 0; px < w; px++) {
    let sum = [0, 0, 0];
    for (let i = 0; i < samples; i++) for (let j = 0; j < samples; j++) {
      const x = ((px + (i + 0.5) / samples) / w) * (16 / 9), y = (py + (j + 0.5) / samples) / h;
      const c = AD.includes(f) ? ad(x, y, AD.indexOf(f)) : evening(x, y, f / (FRAMES - 1));
      sum = sum.map((s, k) => s + c[k]);
    }
    sum.forEach((s, k) => { out[((f * h + py) * w + px) * 3 + k] = Math.round(clamp(s / samples ** 2, 0, 255)); });
  }
  return Buffer.concat([Buffer.from(`P6\n${w} ${h * FRAMES}\n255\n`), out]);
};

const dir = mkdtempSync(join(tmpdir(), "frames-"));
try {
  for (const [name, w, h, samples, options] of [
    ["1080p", W, H, 3, ["-q", "82", "-m", "6", "-sharp_yuv"]],
    ["720p", 64, 36, 6, ["-q", "90", "-m", "6", "-sharp_yuv"]],
    ["360p", 16, 9, 16, ["-lossless", "-m", "6"]],
  ]) {
    const ppm = join(dir, `${name}.ppm`), to = join(src, `film-${name}.webp`);
    writeFileSync(ppm, draw(w, h, samples));
    execFileSync("cwebp", ["-quiet", ...options, ppm, "-o", to]);
    console.log(`film-${name}.webp`, readFileSync(to).length);
  }
} finally {
  rmSync(dir, { recursive: true, force: true });
}
