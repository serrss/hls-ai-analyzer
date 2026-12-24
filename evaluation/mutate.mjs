// Damages valid playlists in every way on a list that knows nothing about the checks, and counts what the analyzer doesn't
// notice. Writes evaluation/results/mutations.json, unless another version's module is named.
//   node evaluation/mutate.mjs [--show]                            # --show prints what it missed
//   node evaluation/mutate.mjs path/to/hls-checker.js            # another version, which must know all tags in the playlists
import { readFileSync, readdirSync, realpathSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));

const split = (line) => {
  const m = line.match(/^(#EXT[A-Z0-9-]*:)(.*=.*)$/);
  return m && !/^#EXTINF|^#EXT-X-PROGRAM/.test(line) ? { tag: m[1], attributes: m[2].match(/(?:[^,"]|"[^"]*")+/g) } : null;
};
const other = (value) => /^-?[\d.]+$/.test(value); // a number

/** Each way to damage a playlist: a name and the damaged versions of it, with the number of the line. */
export const WAYS = {
  "a line is missing": (l) => l.map((_, i) => [i, l.toSpliced(i, 1)]),
  "a line is there twice": (l) => l.map((x, i) => [i, l.toSpliced(i, 0, x)]),
  "two lines are swapped": (l) => l.slice(1).flatMap((x, i) => x === l[i] ? [] : [[i, l.toSpliced(i, 2, x, l[i])]]),
  "a letter of a tag is wrong": (l) => each(l, (x) => /^#EXT/.test(x) ? [x.replace(/^(#EXT[A-Z0-9-]*)([A-Z])/, (_, a) => `${a}Q`)] : []),
  "the value of a tag is missing": (l) => each(l, (x) => /^#EXT[A-Z0-9-]*:./.test(x) ? [x.slice(0, x.indexOf(":") + 1)] : []),
  "an attribute is missing": (l) => attributes(l, (a, i) => a.toSpliced(i, 1)),
  "an attribute is there twice": (l) => attributes(l, (a, i) => a.toSpliced(i, 0, a[i])),
  "a letter of an attribute's name is wrong": (l) => attributes(l, (a, i) => a.with(i, a[i].replace(/^([A-Z0-9-]*)[A-Z](?==)/, "$1Q"))),
  "the value of an attribute is missing": (l) => attributes(l, (a, i) => a.with(i, a[i].replace(/=.*/, "="))),
  "a text is empty": (l) => attributes(l, (a, i) => /="/.test(a[i]) ? a.with(i, a[i].replace(/=.*/, '=""')) : null),
  "quotes are missing or too many": (l) => attributes(l, (a, i) => a.with(i, /="/.test(a[i]) ? a[i].replaceAll('"', "") : a[i].replace(/=(.*)/, '="$1"'))),
  "a number is negative": (l) => attributes(l, (a, i) => other(a[i].split("=")[1]) && +a[i].split("=")[1] !== 0 ? a.with(i, a[i].replace("=", "=-")) : null),
  "a number is zero": (l) => attributes(l, (a, i) => other(a[i].split("=")[1]) && +a[i].split("=")[1] !== 0 ? a.with(i, a[i].replace(/=.*/, "=0")) : null),
  "a number is a thousand times as large": (l) => attributes(l, (a, i) => other(a[i].split("=")[1]) && +a[i].split("=")[1] !== 0 ? a.with(i, a[i].replace(/=(.*)/, (_, n) => `=${+n * 1000}`)) : null),
  "a number has a unit": (l) => attributes(l, (a, i) => other(a[i].split("=")[1]) ? a.with(i, `${a[i]}s`) : null),
  "a word is unknown": (l) => attributes(l, (a, i) => /=[A-Z][A-Z0-9-]*$/.test(a[i]) ? a.with(i, a[i].replace(/=.*/, "=MAYBE")) : null),
  "the value of a tag is a word": (l) => each(l, (x) => /^#EXT[A-Z0-9-]*:[^=]+$/.test(x) ? [x.replace(/:.*/, ":later")] : []),
  "the value of a tag is negative": (l) => each(l, (x) => /^#EXT[A-Z0-9-]*:\d[^=T]*$/.test(x) ? [x.replace(":", ":-")] : []),
  "the value of a tag is a thousand times as large": (l) => each(l, (x) => /^#EXT[A-Z0-9-]*:[1-9][^=T]*$/.test(x) ? [x.replace(/:([\d.]+)/, (_, n) => `:${+n * 1000}`)] : []),
  "the file is cut off": (l) => l.slice(1).map((_, i) => [i + 1, l.slice(0, i + 1)]),
};
const each = (l, change) => l.flatMap((x, i) => change(x).map((y) => [i, l.with(i, y)]));
const attributes = (l, change) => l.flatMap((x, n) => {
  const s = split(x);
  return s ? s.attributes.flatMap((_, i) => { const a = change(s.attributes, i); return a ? [[n, l.with(n, s.tag + a.join(","))]] : []; }) : [];
});

/**
 * Some damage leaves a valid playlist: many tags and attributes are optional, and most tags can be in any order. Says why, or
 * nothing when the playlist is wrong. Only what the analyzer didn't notice gets here, so this can't make it look better than
 * it is in any other way than being wrong itself.
 */
const OPTIONAL_TAG = /^#EXT-X-(INDEPENDENT-SEGMENTS|CONTENT-STEERING|SESSION-DATA|SESSION-KEY|PLAYLIST-TYPE|MEDIA-SEQUENCE|DISCONTINUITY-SEQUENCE|PROGRAM-DATE-TIME|DATERANGE|START|PART:|PRELOAD-HINT|RENDITION-REPORT|I-FRAME-STREAM-INF|VERSION)/;
const REPEATABLE_TAG = /^#EXT-X-(KEY|MAP|DATERANGE|DISCONTINUITY$)/;
const REQUIRED = { "EXT-X-PART": ["URI", "DURATION"], "EXT-X-RENDITION-REPORT": ["URI"] }; // a server may leave out LAST-MSN and LAST-PART
function stillValid({ way, was, is, next, attribute }) {
  const tag = was.match(/^#(EXT[A-Z0-9-]*)/)?.[1];
  switch (way) {
    // One rendition less, a variable that nothing uses, or server control without low latency. If one was needed, a check says so.
    case "a line is missing": return OPTIONAL_TAG.test(was) || /^#EXT-X-(MEDIA|DEFINE|SERVER-CONTROL):/.test(was);
    case "a line is there twice": return REPEATABLE_TAG.test(was);
    // Tags for the whole playlist, or for the same segment or the same list, can be in any order. A tag and a URI can't, unless
    // the tag is about no segment, and two parts can't.
    case "two lines are swapped": return was.startsWith("#") === next.startsWith("#") && !(/^#EXT-X-PART:/.test(was) && /^#EXT-X-PART:/.test(next))
      || /^#EXT-X-(ENDLIST|DATERANGE|PRELOAD-HINT)/.test(next);
    case "an attribute is missing": return !REQUIRED[tag]?.includes(attribute);
    case "a text is empty": return tag === "EXT-X-DEFINE" && attribute === "VALUE";
    // A live playlist can end after any segment or part, and a master playlist after any variant.
    case "the file is cut off": return true;
    case "a number is negative": return attribute === "TIME-OFFSET"; // seconds before the end
    case "a number is zero": return attribute === "TIME-OFFSET" || attribute === "BYTERANGE-START" || attribute === "LAST-MSN" || attribute === "SKIPPED-SEGMENTS" || tag === "EXT-X-DATERANGE"; // nothing skipped
    case "a number is a thousand times as large": return /^(SCORE|LAST-MSN|CAN-SKIP-UNTIL)$/.test(attribute) || tag === "EXT-X-DATERANGE";
    case "the value of a tag is a thousand times as large": return /SEQUENCE$/.test(tag);
    default: return false;
  }
}

/** Playlists without a mistake: the files in valid/, and the corrected ones of docs/EXAMPLES.md, each only once. */
export const own = readdirSync(join(here, "valid")).sort().map((name) => [name, readFileSync(join(here, "valid", name), "utf8").trimEnd().split("\n")]);
const examples = new Map([...readFileSync(join(here, "..", "docs", "EXAMPLES.md"), "utf8").matchAll(/^### `(\w+)`\n\n```diff\n([^]*?)\n```$/gm)]
  .filter(([, code]) => !code.startsWith("APPLE_")).map(([, code, diff]) => [diff.split("\n").filter((l) => l[0] !== "-").map((l) => l.slice(1)).join("\n"), code]));
const sets = { "six playlists": own, "the examples": [...examples].map(([text, code]) => [code, text.split("\n")]) };

/** Damages every playlist in every way and asks `check` of the analyzer's module about it. Returns the numbers and what it missed. */
export function measure(check) {
  const ask = (lines) => check([{ url: "https://example.com/stream/playlist.m3u8", text: `${lines.join("\n")}\n` }], { now: Date.parse("2026-01-01T12:00:00Z") }).findings;
  const results = {}, missed = [];
  for (const [set, playlists] of Object.entries(sets)) {
    const ways = {}, sum = { playlists: playlists.length, tried: 0, noticed: 0, valid: 0, missed: 0 }, seen = new Set();
    for (const [name, lines] of playlists) {
      const before = ask(lines);
      if (before.length) throw new Error(`${name} isn't valid: ${before.map((f) => f.code)}`);
      for (const [way, damage] of Object.entries(WAYS)) {
        const w = ways[way] ??= { tried: 0, noticed: 0, valid: 0, missed: 0 };
        const count = (what) => { w[what]++; sum[what]++; };
        for (const [line, damaged] of damage(lines)) {
          const text = damaged.join("\n");
          if (text === lines.join("\n") || seen.has(text)) continue;
          seen.add(text);
          count("tried");
          if (ask(damaged).length) { count("noticed"); continue; }
          const m = { set, name, way, line: line + 1, was: lines[line], is: damaged[line] ?? "", next: lines[line + 1] ?? "" };
          const old = split(m.was)?.attributes, after = split(m.is)?.attributes ?? [];
          m.attribute = old?.find((a) => !after.includes(a))?.replace(/=.*/, "");
          if (stillValid(m)) count("valid");
          else { count("missed"); missed.push(m); }
        }
      }
    }
    results[set] = { ...sum, ways };
  }
  return { results, missed };
}

/** Whether a script was started by itself, and not loaded by a test. Its folder can be a link to another one. */
export function started(url) {
  try { return realpathSync(process.argv[1]) === fileURLToPath(url); } catch { return false; }
}

if (started(import.meta.url)) {
  const args = process.argv.slice(2), file = args.find((a) => !a.startsWith("--"));
  const { check, version } = await import(pathToFileURL(file ? resolve(file) : join(here, "..", "web", "target", "hls-checker.js")));
  const { results, missed } = measure(check);
  for (const [set, r] of Object.entries(results)) {
    console.log(`${set}: ${r.tried} damaged playlists, ${r.noticed} noticed, ${r.valid} still valid, ${r.missed} missed`);
    if (args.includes("--show")) for (const m of missed) if (m.set === set) console.log(`${m.name}:${m.line} ${m.way}\n  - ${m.was}\n  + ${m.is}`);
  }
  const saved = join(here, "results", "mutations.json");
  if (!file) writeFileSync(saved, `${JSON.stringify({ version: version(), sets: results }, null, 2)}\n`);
}
