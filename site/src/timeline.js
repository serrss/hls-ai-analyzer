// What the page that simulates playback draws, as numbers and paths. No DOM here, so that tools/simulate.test.mjs can test it.

/** The columns that someone draws a connection with, in seconds. */
export const COLUMN = 5;

/** Speeds on a scale where 1 Mbps and 10 Mbps are equally far apart as 10 and 100. Nothing at all is at the bottom. */
const LOW = 100, HIGH = 50000, FLOOR = 0.12;
export const height = (kbps) => (kbps <= 0 ? 0 : Math.min(1, Math.max(FLOOR, FLOOR + (1 - FLOOR) * Math.log(kbps / LOW) / Math.log(HIGH / LOW))));
export const speed = (share) => {
  if (share < FLOOR * 0.75) return 0;
  const kbps = LOW * (HIGH / LOW) ** Math.min(1, Math.max(0, (share - FLOOR) / (1 - FLOOR))), unit = 10 ** (Math.floor(Math.log10(kbps)) - 1);
  return Math.round(kbps / unit) * unit;
};

/** The speed at a time. After the last span comes the first one again. */
export function speedAt(spans, t) {
  let rest = t % spans.reduce((n, s) => n + s.seconds, 0);
  for (const s of spans) { if (rest < s.seconds - 1e-9) return s.kbps; rest -= s.seconds; }
  return spans[0].kbps;
}

/** A connection as columns, to draw on. */
export const columns = (spans, length) => Array.from({ length: Math.ceil(length / COLUMN) }, (_, i) => speedAt(spans, (i + 0.5) * COLUMN));

/** Columns as the text that the analyzer reads, such as 4mbps*10s+0*5s/100ms. */
export function written(list, latency) {
  const spans = [];
  for (const kbps of list) if (spans.at(-1)?.kbps === kbps) spans.at(-1).seconds += COLUMN; else spans.push({ kbps, seconds: COLUMN });
  const rate = (k) => (k === 0 ? "0" : k >= 1000 ? `${+(k / 1000).toFixed(3)}mbps` : `${+k.toFixed(3)}kbps`);
  return `${spans.length === 1 ? rate(spans[0].kbps) : spans.map((s) => `${rate(s.kbps)}*${s.seconds}s`).join("+")}/${Math.round(latency * 1000)}ms`;
}

/** The outline of a connection from 0 to the end of the picture: [time, kbps] at each corner. */
export function corners(spans, length) {
  const out = [];
  for (let t = 0, i = 0; t < length - 1e-9; i++) {
    const s = spans[i % spans.length], end = Math.min(length, t + s.seconds);
    out.push([t, s.kbps], [end, s.kbps]);
    t = end;
  }
  return out;
}

/** How long playback takes, with the start and all stalls. */
export const ends = (p) => (p.startup === undefined || p.startup === null ? Math.max(0, ...p.loads.map((l) => l.to)) : p.startup + p.seconds + p.stalled);

const played = (p, t) => {
  if (p.startup === undefined || p.startup === null || t <= p.startup) return 0;
  let at = t - p.startup;
  for (const s of p.stalls) at -= Math.max(0, Math.min(t - s.at, s.seconds));
  return Math.min(p.seconds, at);
};
const loaded = (p, t, including) => p.loads.reduce((n, l) => (!l.abandoned && (including ? l.to <= t + 1e-9 : l.to < t - 1e-9) ? Math.max(n, l.at + l.seconds) : n), 0);

/** Seconds that are loaded and not played yet. */
export const bufferAt = (p, t) => Math.max(0, loaded(p, t, true) - played(p, t));

/** The same over time, as [time, seconds]. It jumps up when a segment is complete. */
export function buffer(p) {
  const times = [...new Set([0, p.startup ?? 0, ...p.loads.filter((l) => !l.abandoned).map((l) => l.to), ...p.stalls.flatMap((s) => [s.at, s.at + s.seconds]), ends(p)])].sort((a, b) => a - b);
  return times.flatMap((t) => [[t, Math.max(0, loaded(p, t, false) - played(p, t))], [t, bufferAt(p, t)]]);
}

/** What loads at a time, or undefined while the buffer is full. */
export const loading = (p, t) => p.loads.find((l) => l.from <= t && t < l.to);

export const boxes = (list) => list.map(([x, y, w, h]) => `M${x.toFixed(1)} ${y}h${Math.max(1, w).toFixed(1)}v${h}h${-Math.max(1, w).toFixed(1)}z`).join("");
export const line = (points) => points.map(([x, y], i) => `${i ? "L" : "M"}${x.toFixed(1)} ${y.toFixed(1)}`).join("");
