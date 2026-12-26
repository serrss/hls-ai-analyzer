// Where a stream plays: the module has to say exactly what the Java classes say, for the film of docs/players.md and for thousands of
// streams made from it, with other codecs, keys, containers and tags.  node --test web/test/players.test.mjs
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";

const repo = fileURLToPath(new URL("../..", import.meta.url));
const { knownPlayers, players } = await import(new URL("../target/hls-checker.js", import.meta.url));
const EACH = Number(process.env.MUTATIONS ?? 60);
const FILM = ["master", "h264", "hevc", "aac", "ec3", "subs"].map((f) => ({ url: `https://cdn.example.com/${f}.m3u8`, text: readFileSync(join(repo, "site", "samples", "film", `${f}.m3u8`), "utf8") }));
const MEDIA = { url: "https://cdn.example.com/a.m3u8", text: "#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n#EXTINF:6,\nb.ts\n#EXT-X-ENDLIST\n" };

let seed = 11; // the same streams on each run
const pick = (n) => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return (seed >> 8) % n; };
const one = (list) => list[pick(list.length)];

const CODECS = ["avc1.640028", "avc3.64001f", "hvc1.2.4.L123.B0", "hev1.1.6.L93.B0", "dvh1.05.06", "dvhe.08.07", "dav1.10.09", "av01.0.08M.10", "vp09.02.41.10", "vp8", "jxs1.40", "theora",
  "mp4a.40.2", "mp4a.40.5", "mp4a.40.29", "mp4a.40.42", "mp4a.40.34", "mp4a.69", "ac-3", "ec-3", "ac-4.02.01.03", "dtsc", "dtse", "dtsx", "fLaC", "Opus", "alac", "stpp.ttml.im1t", "wvtt", "", " ", "x,y"];
const FORMATS = ["com.apple.streamingkeydelivery", "urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", "com.microsoft.playready", "urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95", "org.w3.clearkey", "identity", "urn:uuid:0", "X"];
const METHODS = ["AES-128", "AES-256", "AES-256-GCM", "SAMPLE-AES", "SAMPLE-AES-CTR", "SAMPLE-AES-CENC", "NONE", "sample-aes", "X"];
const ENDINGS = [".ts", ".m4s", ".mp4", ".cmfv", ".aac", ".ac3", ".ec3", ".mp3", ".vtt", ".webvtt", ".webm", ".m2ts", ".TS?x=1", ""];
const TAGS = ["#EXT-X-PART-INF:PART-TARGET=0.5", '#EXT-X-PART:DURATION=0.5,URI="p.m4s"', '#EXT-X-PRELOAD-HINT:TYPE=PART,URI="p.m4s"', "#EXT-X-SKIP:SKIPPED-SEGMENTS=3", "#EXT-X-GAP", '#EXT-X-DEFINE:NAME="v",VALUE="a"',
  '#EXT-X-DEFINE:QUERYPARAM="t"', '#EXT-X-CONTENT-STEERING:SERVER-URI="/s",PATHWAY-ID="A"', '#EXT-X-DATERANGE:ID="1",CLASS="com.apple.hls.interstitial",START-DATE="2026-01-01T00:00:00Z",X-ASSET-URI="ad.m3u8"',
  "#EXT-X-BYTERANGE:100@0", "#EXT-X-DISCONTINUITY", '#EXT-X-MAP:URI="init.mp4"', '#EXT-X-MAP:URI="init.mp4",BYTERANGE="100@0"', "#EXT-X-I-FRAMES-ONLY", "#EXT-X-ENDLIST", '#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="x",URI="s.m3u8"',
  '#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="x",INSTREAM-ID="CC1"', '#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,CODECS="hvc1.1",URI="i.m3u8"', "#EXT-X-SERVER-CONTROL:CAN-SKIP-UNTIL=36,CAN-BLOCK-RELOAD=YES", "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00Z"];
const key = (tag) => `${tag}:METHOD=${one(METHODS)}${pick(6) ? `,URI="${one(["skd://a", "k.key", "data:text/plain;base64,AAAA", ""])}"` : ""}${pick(3) ? `,KEYFORMAT="${one(FORMATS)}"` : ""}${pick(4) ? "" : ',KEYFORMATVERSIONS="1"'}`;
const CHANGES = [
  (lines, i) => lines.splice(i, 1),
  (lines, i) => lines.splice(i, 0, one(TAGS)),
  (lines, i) => lines.splice(i, 0, key("#EXT-X-KEY")),
  (lines) => lines.splice(1, 0, key("#EXT-X-SESSION-KEY")),
  (lines) => lines.forEach((l, i) => { if (pick(2)) lines[i] = l.replace(/CODECS="[^"]*"/, () => pick(8) ? `CODECS="${one(CODECS)},${one(CODECS)}"` : `CODECS="${one(CODECS)}"`); }),
  (lines) => { const end = one(ENDINGS); lines.forEach((l, i) => { if (l && !l.startsWith("#") && !l.includes(".m3u8")) lines[i] = l.replace(/\.\w+$/, end); }); },
  (lines) => lines.forEach((l, i) => { if (!pick(3)) lines[i] = l.replace(/VIDEO-RANGE=\w+/, () => `VIDEO-RANGE=${one(["SDR", "PQ", "HLG", "X"])}`).replace(/HDCP-LEVEL=[\w-]+/, () => `HDCP-LEVEL=${one(["NONE", "TYPE-0", "TYPE-1"])}`).replace(/CHANNELS="[^"]*"/, () => `CHANNELS="${one(["1", "2", "6", "16/JOC", "x"])}"`); }),
  (lines, i) => { lines[i] = lines[i].replace(/(CODECS|AUDIO|SUBTITLES|URI|TYPE)=("?)([^",]*)\2/, (all, name) => one([`${name}=`, `${name}=""`, name, all.toLowerCase()])); },
  (lines, i) => { lines[i] = lines[i].slice(0, pick(lines[i].length + 1)); },
];
const bent = (text) => {
  const lines = text.split("\n");
  for (let k = 1 + pick(4); k-- && lines.length;) one(CHANGES)(lines, pick(lines.length));
  return lines.join("\n");
};

const NAMES = ["all", "all", "hls.js", "hls.js,apple,tizen:2019", "webos:2014,tizen:2026", "android,cast,shaka,video.js", "tizen:2015,tizen:2020,webos"];
const WRONG = ["roku", "tizen:1999", "tizen:2100", "hls.js:2019", "tizen:", "tizen:20x", "webos:2018:1", ",", " ", "apple,,", "all,apple", "ALL"];
const cases = [{ playlists: FILM, names: "all" }, { playlists: [MEDIA], names: "all" }, ...[...NAMES, ...WRONG].map((names) => ({ playlists: FILM, names }))];
for (let k = 0; k < EACH * 40; k++) {
  let playlists = pick(4) ? FILM.map((p) => pick(2) ? { ...p, text: bent(p.text) } : p) : [{ ...MEDIA, text: bent(MEDIA.text) }];
  if (playlists.length > 1 && !pick(6)) playlists[1 + pick(5)] = { url: "https://cdn.example.com/gone.m3u8", problem: "HTTP 404" };
  if (playlists.length > 1 && !pick(6)) playlists.splice(1 + pick(5), 1 + pick(3));
  if (!pick(40)) playlists = [{ ...playlists[0], text: one(["", "<html></html>", "#EXTM3U", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n"]) }];
  cases.push({ playlists, names: one(NAMES) });
}

const dir = mkdtempSync(join(tmpdir(), "players-"));
after(() => rmSync(dir, { recursive: true, force: true }));

test(`the same answers as in Java for ${cases.length} streams`, () => {
  const input = join(dir, "cases.jsonl"), output = join(dir, "answers.jsonl");
  writeFileSync(input, cases.map((c) => JSON.stringify({ players: c })).join("\n"));
  execFileSync("java", ["-cp", join(repo, "target", "hls-analyzer.jar"), fileURLToPath(new URL("Reference.java", import.meta.url)), input, output, "x"]);
  const answers = readFileSync(output, "utf8").trim().split("\n").map((l) => JSON.parse(l)), said = new Set(), words = { plays: new Set(), kinds: new Set() };
  assert.equal(answers.length, cases.length);
  cases.forEach(({ playlists, names }, i) => {
    let js;
    try { js = players(playlists, names); } catch (e) { js = { failed: e.message }; }
    assert.deepEqual(js, answers[i], `case ${i}, ${names}: ${JSON.stringify(playlists)}`);
    for (const p of Array.isArray(js) ? js : []) { words.plays.add(p.plays); for (const x of p.points) { words.kinds.add(x.kind); said.add(`${p.id} ${x.text.replace(/\d+/g, "N")}`); } }
  });
  assert.deepEqual([...words.plays].sort(), ["MAYBE", "NO", "PARTLY", "YES"]);
  assert.equal(words.kinds.size, 6, `only ${[...words.kinds]}`);
  assert.ok(said.size > 150, `only ${said.size} different sentences`);
});

test("players() without names asks for all of them", () => {
  assert.deepEqual(players(FILM), players(FILM, "all"));
  assert.deepEqual(players(FILM, null).map((p) => p.id), knownPlayers().map((p) => p.id));
});

test("players() of something that can't be played", () => {
  assert.equal(players([{ text: "<html></html>" }]), null);
  assert.equal(players([{ url: "https://cdn.example.com/a.m3u8", problem: "HTTP 404" }]), null);
  assert.throws(() => players([]), /players\(\) needs a list/);
  assert.throws(() => players(FILM, "roku"), /roku/);
});

test("knownPlayers() gives model years only to TVs", () => {
  const known = knownPlayers();
  assert.deepEqual(known.map((p) => p.id), ["hls.js", "shaka", "video.js", "apple", "android", "cast", "webos", "tizen"]);
  for (const p of known) {
    assert.ok(p.name && Object.values(p).every((v) => v !== null), JSON.stringify(p));
    assert.equal("oldest" in p && "newest" in p, ["webos", "tizen"].includes(p.id), p.id);
    if (!p.oldest) continue;
    assert.ok(p.oldest < p.newest);
    for (const year of [p.oldest, p.newest]) assert.equal(players([MEDIA], `${p.id}:${year}`)[0].modelYear, year);
    for (const year of [p.oldest - 1, p.newest + 1]) assert.throws(() => players([MEDIA], `${p.id}:${year}`), new RegExp(`${p.oldest}.*${p.newest}|${year}`));
  }
});
