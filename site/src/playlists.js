// Collects the playlists of a stream for the checker: from the network, from files, or from a text. No DOM here, so that
// tools/playlists.test.mjs can test it. A playlist is {url, text}, plus {finalUrl} after a redirect. One that couldn't be
// loaded has a {problem} when the server said no, or {blocked} when the browser didn't let this page read the answer.

const MAX_BYTES = 10 * 1024 * 1024;
const AT_ONCE = 6;
const PATIENCE = 15000;
const decode = (bytes) => new TextDecoder("utf-8", { ignoreBOM: true }).decode(bytes); // the BOM is a mistake to report

async function body(answer) {
  const reader = answer.body?.getReader(), parts = [];
  let size = 0;
  for (let next; reader && !(next = await reader.read()).done;) {
    size += next.value.byteLength;
    if (size > MAX_BYTES) { await reader.cancel(); return null; }
    parts.push(next.value);
  }
  return decode(await new Blob(parts).arrayBuffer());
}

export async function get(url, fetch = globalThis.fetch) {
  if (!url.startsWith("https:") && !url.startsWith(`${globalThis.location?.origin}/`)) return { url, blocked: "insecure" };
  try {
    const answer = await fetch(url, { cache: "no-store", credentials: "omit", referrerPolicy: "no-referrer", signal: AbortSignal.timeout(PATIENCE) });
    if (!answer.ok) return { url, problem: `HTTP ${answer.status}` };
    const text = await body(answer);
    if (text === null) return { url, blocked: "big" };
    return answer.url && answer.url !== url ? { url, finalUrl: answer.url, text } : { url, text };
  } catch (e) {
    return { url, blocked: e.name === "TimeoutError" ? "slow" : "unreadable" };
  }
}

/** The playlist at an address and all that it lists. {@code links} comes from the analyzer. */
export async function load(url, links, onCount = () => {}, fetch = globalThis.fetch) {
  const top = await get(url, fetch);
  if (top.text === undefined) return { top, docs: [], blocked: [] };
  const wanted = [...new Set(links(top).map((l) => l.url))], got = [];
  onCount(wanted.length);
  let next = 0;
  await Promise.all(Array.from({ length: Math.min(AT_ONCE, wanted.length) }, async () => {
    while (next < wanted.length) { const i = next++; got[i] = await get(wanted[i], fetch); }
  }));
  return { top, docs: [top, ...got.filter((d) => !d.blocked)], blocked: got.filter((d) => d.blocked) };
}

/**
 * Asks how many bytes these files have, without loading them. Returns {url: bytes} with those that the server told. When it tells
 * nothing about the first ones, it isn't asked about the others.
 */
export async function sizes(urls, fetch = globalThis.fetch) {
  const got = {};
  let next = 0, failed = 0;
  await Promise.all(Array.from({ length: Math.min(12, urls.length) }, async () => {
    while (next < urls.length && (failed < 12 || Object.keys(got).length)) {
      const url = urls[next++];
      try {
        const answer = await fetch(url, { method: "HEAD", cache: "no-store", credentials: "omit", referrerPolicy: "no-referrer", signal: AbortSignal.timeout(PATIENCE) });
        const bytes = Number(answer.ok && answer.headers.get("content-length"));
        if (bytes > 0) got[url] = bytes; else failed++;
      } catch { failed++; }
    }
  }));
  return got;
}

/**
 * Puts files together: each master playlist with the media playlists it lists, found by their place in the folder or else by
 * their name. What no master playlist lists is checked alone. Returns a list of lists of playlists.
 */
export function arrange(files, links) {
  const docs = files.map((f) => ({ name: f.path, url: `file:///${f.path.split("/").map(encodeURIComponent).join("/")}`, text: f.text }));
  const base = (url) => url.split(/[?#]/)[0].split("/").at(-1);
  const used = new Set(), streams = [];
  for (const top of docs) {
    const wanted = [...new Map(links(top).map((l) => [l.url, l])).values()];
    if (!wanted.length) continue;
    used.add(top);
    const others = wanted.flatMap(({ url }) => {
      const named = docs.filter((d) => d !== top && base(d.url) === base(url));
      const it = docs.find((d) => d !== top && d.url === url) ?? (named.length === 1 ? named[0] : null);
      if (!it) return [];
      used.add(it);
      return [{ ...it, url }];
    });
    streams.push([top, ...others]);
  }
  return [...streams, ...docs.filter((d) => !used.has(d)).map((d) => [d])];
}

/** Which lines of a playlist to show: all, or in a long one the start and the places with findings. 0 stands for a gap. */
export function excerpt(count, marked, all = 1500, around = 12) {
  if (count <= all) return Array.from({ length: count }, (_, i) => i + 1);
  const keep = new Set(Array.from({ length: 80 }, (_, i) => i + 1));
  for (const m of [...marked, count]) for (let n = Math.max(1, m - around); n <= Math.min(count, m + around); n++) if (keep.size < all) keep.add(n);
  const lines = [];
  for (const n of [...keep].sort((a, b) => a - b)) { if (lines.length && lines.at(-1) !== n - 1) lines.push(0); lines.push(n); }
  if (lines.at(-1) !== count) lines.push(0);
  return lines;
}

/**
 * The original lines that a corrected playlist no longer has, by the number of the line they stood before. {@code count} is the
 * number of lines in the corrected playlist, and {@code changes} comes from the analyzer's fix().
 */
export function replaced(count, changes) {
  const moved = (c) => c.line && c.newLine && c.before === c.after, out = new Map();
  const put = (n, text) => out.set(n, [...(out.get(n) ?? []), text]);
  const gone = new Map(changes.filter((c) => c.line && (!c.newLine || moved(c))).map((c) => [c.line, c.before]));
  const arrived = new Set(changes.filter((c) => c.newLine && (!c.line || moved(c))).map((c) => c.newLine));
  for (let line = 1, n = 1; n <= count || gone.has(line);) {
    if (gone.has(line)) { put(n, gone.get(line)); line++; }
    else if (arrived.has(n)) n++;
    else { n++; line++; }
  }
  for (const c of changes) if (c.line && c.newLine && !moved(c)) put(c.newLine, c.before);
  return out;
}

/** An original line where it's visible what was wrong with it, even if that was only a space. */
export const visible = (text) => text === "" ? "(empty line)" : text.replace(/^\ufeff/, "[BOM]").replace(/^\s+|\s+$/g, (s) => "␣".repeat(s.length));

const CRC = Uint32Array.from({ length: 256 }, (_, n) => { for (let k = 0; k < 8; k++) n = n & 1 ? 0xedb88320 ^ (n >>> 1) : n >>> 1; return n; });
const crc32 = (bytes) => { let c = -1; for (const b of bytes) c = CRC[(c ^ b) & 255] ^ (c >>> 8); return ~c >>> 0; };

/** A zip file with {@code [{path, text}]}, not compressed. */
export function zip(files) {
  const encoder = new TextEncoder(), parts = [], directory = [];
  let at = 0;
  const record = (length, fields) => { const v = new DataView(new ArrayBuffer(length)); for (const [offset, value, short] of fields) short ? v.setUint16(offset, value, true) : v.setUint32(offset, value, true); return new Uint8Array(v.buffer); };
  for (const { path, text } of files) {
    const name = encoder.encode(path), data = encoder.encode(text), sum = crc32(data);
    const same = (from) => [[from, 20, 1], [from + 2, 0x800, 1], [from + 8, 0x21, 1], [from + 10, sum], [from + 14, data.length], [from + 18, data.length], [from + 22, name.length, 1]]; // names in UTF-8, dated 1980
    parts.push(record(30, [[0, 0x04034b50], ...same(4)]), name, data);
    directory.push(record(46, [[0, 0x02014b50], [4, 20, 1], ...same(6), [42, at]]), name);
    at += 30 + name.length + data.length;
  }
  const size = directory.reduce((n, p) => n + p.length, 0);
  return new Blob([...parts, ...directory, record(22, [[0, 0x06054b50], [8, files.length, 1], [10, files.length, 1], [12, size], [16, at]])], { type: "application/zip" });
}

/** Files that were dropped, with all that is in dropped folders. */
export async function dropped(transfer) {
  const entries = [...transfer.items].map((i) => i.webkitGetAsEntry?.()).filter(Boolean), found = [];
  const walk = async (entry) => {
    if (found.length >= 500) return;
    if (entry.isFile) found.push({ path: entry.fullPath.slice(1), file: await new Promise((ok, no) => entry.file(ok, no)) });
    else {
      const reader = entry.createReader();
      for (let some; (some = await new Promise((ok, no) => reader.readEntries(ok, no))).length;) for (const e of some) await walk(e);
    }
  };
  for (const e of entries) await walk(e);
  return found;
}

/** The text of the playlists among files. A single file counts whatever its name is. */
export async function texts(list) {
  const these = list.length === 1 ? list : list.filter((f) => /\.m3u8?$/i.test(f.path));
  return Promise.all(these.filter((f) => f.file.size <= MAX_BYTES).slice(0, 200).map(async (f) => ({ path: f.path, text: decode(await f.file.arrayBuffer()) })));
}
