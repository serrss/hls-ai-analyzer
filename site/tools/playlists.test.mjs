// node --test site/tools/playlists.test.mjs
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";

const code = readFileSync(new URL("../src/playlists.js", import.meta.url), "utf8"); // a module without a package.json to say so
const { arrange, excerpt, get, load, replaced, texts, visible, zip } = await import(`data:text/javascript;base64,${Buffer.from(code).toString("base64")}`);

// Enough of the analyzer's links(): each line that isn't a tag, in a playlist that says it's a master playlist.
const links = ({ url, finalUrl, text }) => text.startsWith("master") ? text.split("\n").slice(1).map((l) => ({ url: new URL(l, finalUrl ?? url).href })) : [];
const server = (files) => async (url) => {
  const it = files[url];
  if (it === undefined) throw new TypeError("Failed to fetch");
  const answer = typeof it === "number" ? new Response("no", { status: it }) : new Response(it.text ?? it);
  Object.defineProperty(answer, "url", { value: it.url ?? url });
  return answer;
};

test("a stream from the network", async () => {
  const A = "https://a.example.com/x/";
  const counted = [];
  const { docs, blocked } = await load(`${A}m.m3u8`, links, (n) => counted.push(n), server({
    [`${A}m.m3u8`]: { url: "https://b.example.com/m.m3u8", text: "master\n1.m3u8\n2.m3u8\n1.m3u8\n3.m3u8\nhttp://c.example.com/4.m3u8" },
    "https://b.example.com/1.m3u8": "one", "https://b.example.com/2.m3u8": 404,
  }));
  assert.deepEqual(docs, [
    { url: `${A}m.m3u8`, finalUrl: "https://b.example.com/m.m3u8", text: "master\n1.m3u8\n2.m3u8\n1.m3u8\n3.m3u8\nhttp://c.example.com/4.m3u8" },
    { url: "https://b.example.com/1.m3u8", text: "one" }, { url: "https://b.example.com/2.m3u8", problem: "HTTP 404" },
  ]);
  assert.deepEqual(blocked.map((b) => b.blocked), ["unreadable", "insecure"]);
  assert.deepEqual(counted, [4]);
});

test("what can't be read is no playlist", async () => {
  assert.deepEqual((await load("https://a.example.com/m", links, undefined, server({ "https://a.example.com/m": 403 }))).top, { url: "https://a.example.com/m", problem: "HTTP 403" });
  assert.equal((await get("https://a.example.com/big", server({ "https://a.example.com/big": "x".repeat(11 * 1024 * 1024) }))).blocked, "big");
  assert.equal((await get("https://a.example.com/slow", async () => { throw Object.assign(new Error(), { name: "TimeoutError" }); })).blocked, "slow");
});

test("a byte order mark stays, because it's a mistake", async () => {
  assert.equal((await get("https://a.example.com/bom", server({ "https://a.example.com/bom": "\ufeff#EXTM3U" }))).text, "\ufeff#EXTM3U");
  assert.equal((await texts([{ path: "a.txt", file: new Blob(["\ufeff#EXTM3U"]) }]))[0].text, "\ufeff#EXTM3U");
});

test("files find each other by folder, then by name", () => {
  const f = (path, text) => ({ path, text });
  const names = (streams) => streams.map((s) => s.map((d) => d.name));
  assert.deepEqual(names(arrange([f("720p/i.m3u8", "x"), f("1080p/i.m3u8", "y"), f("m.m3u8", "master\n1080p/i.m3u8\n720p/i.m3u8")], links)), [["m.m3u8", "1080p/i.m3u8", "720p/i.m3u8"]]);
  // A master with addresses of a CDN, next to files with the same names. Two with the same name are ambiguous.
  const streams = arrange([f("m.m3u8", "master\nhttps://cdn.example.com/v/low.m3u8?t=1\nhttps://cdn.example.com/v/i.m3u8"), f("low.m3u8", "x"), f("a/i.m3u8", "y"), f("b/i.m3u8", "z")], links);
  assert.deepEqual(names(streams), [["m.m3u8", "low.m3u8"], ["a/i.m3u8"], ["b/i.m3u8"]]);
  assert.equal(streams[0][1].url, "https://cdn.example.com/v/low.m3u8?t=1");
});

test("only playlists count, but a single file always does", async () => {
  const f = (path) => ({ path, file: new Blob(["x"]) });
  assert.deepEqual((await texts([f("a.m3u8"), f("b.ts"), f("c.M3U")])).map((t) => t.path), ["a.m3u8", "c.M3U"]);
  assert.deepEqual((await texts([f("playlist")])).map((t) => t.path), ["playlist"]);
});

test("a long playlist is cut, but not where something is wrong", () => {
  assert.deepEqual(excerpt(3, []), [1, 2, 3]);
  const lines = excerpt(5000, [2500]);
  assert.ok(lines.length < 200 && [1, 80, 2488, 2500, 2512, 5000].every((n) => lines.includes(n)));
  assert.equal(lines.filter((n) => n === 0).length, 2);
  assert.ok(excerpt(50000, Array.from({ length: 50000 }, (_, i) => i + 1)).length <= 1502);
});

test("the old lines stand where they were", () => {
  const at = (count, changes) => [...replaced(count, changes)].sort((a, b) => a[0] - b[0]);
  const change = (line, newLine, before, after) => ({ line, newLine, before, after });
  assert.deepEqual(at(3, [change(2, 2, "b", "B")]), [[2, ["b"]]]);
  assert.deepEqual(at(3, [change(1, undefined, "", undefined), change(3, 2, "b", "B")]), [[1, [""]], [2, ["b"]]]);
  assert.deepEqual(at(4, [change(undefined, 4, undefined, "new")]), [], "a new line replaces nothing");
  // a b C d e, where C moves up to the second line: a C b d e
  assert.deepEqual(at(5, [change(3, 2, "C", "C")]), [[4, ["C"]]]);
  assert.deepEqual(at(2, [change(3, undefined, "x", undefined), change(4, undefined, "y", undefined)]), [[3, ["x", "y"]]], "the last lines");
  assert.deepEqual(["", " a b\t", "\ufeff#EXTM3U"].map(visible), ["(empty line)", "␣a b␣", "[BOM]#EXTM3U"]);
});

test("a zip file that other programs can open", async () => {
  const dir = mkdtempSync(join(tmpdir(), "zip-")), file = join(dir, "a.zip");
  try {
    writeFileSync(file, Buffer.from(await zip([{ path: "master.m3u8", text: "#EXTM3U\n" }, { path: "vidéo/low.m3u8", text: "ü".repeat(70000) }, { path: "empty.m3u8", text: "" }]).arrayBuffer()));
    assert.match(execFileSync("unzip", ["-t", file], { encoding: "utf8" }), /No errors detected/);
    assert.equal(execFileSync("unzip", ["-p", file, "master.m3u8"], { encoding: "utf8" }), "#EXTM3U\n");
    assert.equal(execFileSync("unzip", ["-p", file], { encoding: "utf8", maxBuffer: 1e6 }), `#EXTM3U\n${"ü".repeat(70000)}`);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});
