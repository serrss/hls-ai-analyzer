// node --test site/tools/worker.test.mjs
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

// The worker is a module, but there is no package.json here to say so.
const code = readFileSync(new URL("../worker.js", import.meta.url), "utf8");
const { default: worker } = await import(`data:text/javascript;base64,${Buffer.from(code).toString("base64")}`);

const TEXT = "0123456789";
const env = { ASSETS: { fetch: async (r) => (r.url.includes("missing") ? new Response("no", { status: 404 }) : new Response(TEXT, { headers: { etag: '"a"', "x-kept": "yes" } })) } };
const get = (path, headers = {}, init = {}) => worker.fetch(new Request(`https://hls-ai-analyzer.com${path}`, { headers, ...init }), env);

test("a part of a video", async () => {
  for (const [range, body, where] of [["bytes=0-1", "01", "0-1"], ["bytes=0-", TEXT, "0-9"], ["bytes=7-", "789", "7-9"], ["bytes=8-99", "89", "8-9"], ["bytes=-3", "789", "7-9"], ["bytes=-99", TEXT, "0-9"]]) {
    const r = await get("/demo.mp4", { range });
    assert.equal(r.status, 206, range);
    assert.equal(await r.text(), body, range);
    assert.equal(r.headers.get("content-range"), `bytes ${where}/10`, range);
    assert.equal(r.headers.get("x-kept"), "yes", range);
  }
});

test("a part after the end", async () => {
  for (const range of ["bytes=10-", "bytes=10-12", "bytes=-0"]) {
    const r = await get("/demo.mp4", { range });
    assert.equal(r.status, 416, range);
    assert.equal(r.headers.get("content-range"), "bytes */10", range);
  }
});

test("the whole video when there is no usable range, or when the file has changed", async () => {
  for (const headers of [{}, { range: "bytes=-" }, { range: "bytes=5-2" }, { range: "bytes=0-1,4-5" }, { range: "lines=1-2" }, { range: "bytes=0-1", "if-range": '"b"' }]) {
    const r = await get("/demo.mp4", headers);
    assert.equal(r.status, 200);
    assert.equal(await r.text(), TEXT);
    assert.equal(r.headers.get("accept-ranges"), "bytes");
    assert.equal(r.headers.get("content-range"), null);
  }
  assert.equal((await get("/demo.mp4", { range: "bytes=0-1", "if-range": '"a"' })).status, 206);
});

test("everything else stays as it is", async () => {
  assert.equal((await get("/", { range: "bytes=0-1" })).status, 200);
  assert.equal((await get("/missing.mp4", { range: "bytes=0-1" })).status, 404);
  assert.equal((await get("/demo.mp4", { range: "bytes=0-1" }, { method: "HEAD" })).status, 200);
});

test("one address", async () => {
  for (const url of ["http://hls-ai-analyzer.com/checks?a=1", "http://www.hls-ai-analyzer.com/checks?a=1", "https://www.hls-ai-analyzer.com/checks?a=1"]) {
    const r = await worker.fetch(new Request(url), env);
    assert.equal(r.status, 301);
    assert.equal(r.headers.get("location"), "https://hls-ai-analyzer.com/checks?a=1");
  }
  assert.equal((await worker.fetch(new Request("http://localhost:8787/"), env)).status, 200);
});
