// node --test site/tools/share.test.mjs
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { constants, deflateRawSync } from "node:zlib";

const code = readFileSync(new URL("../src/share.js", import.meta.url), "utf8"); // a module without a package.json to say so
const { pack, unpack } = await import(`data:text/javascript;base64,${Buffer.from(code).toString("base64")}`);

const TEXT = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n1.ts\n#EXTINF:6,\n2.ts\n#EXT-X-ENDLIST\n";
const long = () => {
  let text = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n";
  for (let i = 0; text.length < 1_000_000; i++) text += `#EXTINF:${(5 + Math.sin(i)).toFixed(5)},\nsegment-${i}.ts\n`;
  return text;
};

test("the same text comes out", async () => {
  for (const text of ["", TEXT, TEXT.replaceAll("\n", "\r\n"), " \t\n\n\0", "#EXTINF:6,Новости 📺 Nachrichten für Zürich\n1.ts", long()]) {
    const link = await pack(text);
    assert.match(link, /^z=[A-Za-z0-9_-]+$/);
    assert.equal(new URL(`https://example.com/check#${link}`).hash, `#${link}`);
    assert.ok(await unpack(link) === text, `${text.length} characters, ${text.slice(0, 40)}`);
  }
});

test("a byte order mark stays, because it's a mistake", async () => {
  assert.equal(await unpack(`text=${encodeURIComponent(`\ufeff${TEXT}`)}`), `\ufeff${TEXT}`);
  assert.equal(await unpack(await pack(`\ufeff${TEXT}`)), `\ufeff${TEXT}`);
});

test("a long playlist becomes a short link", async () => {
  assert.ok((await pack(TEXT.repeat(1000))).length < 1000);
});

test("a browser that can't compress", async () => {
  const { CompressionStream } = globalThis, text = `${TEXT}Новости 📺 100% "a" #1 +&?`;
  let link;
  try {
    delete globalThis.CompressionStream;
    link = await pack(text);
  } finally { globalThis.CompressionStream = CompressionStream; }
  assert.match(link, /^text=[\w%.!~*'()-]+$/);
  assert.equal(await unpack(link), text);
});

test("a link that contains the text itself", async () => {
  assert.equal(await unpack("text="), "");
  assert.equal(await unpack("text=%23EXTM3U%0A%D0%B0+b=c.ts"), "#EXTM3U\nа+b=c.ts");
  for (const part of ["text=%", "text=100%25%", "text=%zz", "text=%D0", "text=%FF"]) await assert.rejects(unpack(part), URIError, part);
});

test("a link without its end", async () => {
  const link = await pack(TEXT);
  for (let end = 2; end < link.length; end++) await assert.rejects(unpack(link.slice(0, end)), undefined, `the first ${end} characters`);
});

test("a link with a wrong letter", async () => {
  for (const part of ["z=!!!", "z=A", "z=AwA%", "z=____"]) await assert.rejects(unpack(part), undefined, part);
  const link = await pack(TEXT), accepted = [];
  for (let i = 2; i < link.length; i++) {
    const altered = `${link.slice(0, i)}${link[i] === "A" ? "B" : "A"}${link.slice(i + 1)}`;
    const text = await unpack(altered).catch(() => TEXT); // the last letter has bits that mean nothing
    if (text !== TEXT) accepted.push(altered);
  }
  assert.equal(accepted.length, 0, `${accepted.length} of ${link.length - 2} altered links give another text, such as ${accepted[0]}`);
});

test("bytes that are no text", async () => {
  await assert.rejects(unpack(`z=${deflateRawSync(Buffer.from([0x23, 0xff, 0xfe])).toString("base64url")}`), TypeError);
});

test("at most 10 MB", async () => {
  assert.equal((await unpack(await pack("x".repeat(10_000_000)))).length, 10_000_000);
  await assert.rejects(unpack(await pack("x".repeat(10_000_001))), RangeError);
});

test("2 GB in a small link are not unpacked", async () => {
  const megabyte = deflateRawSync(Buffer.alloc(1_000_000, "x"), { finishFlush: constants.Z_FULL_FLUSH }); // can be repeated
  const link = `z=${Buffer.concat([Buffer.from([0x78, 0x9c]), ...Array(2000).fill(megabyte), Buffer.from([3, 0])]).toString("base64url")}`;
  const peak = () => process.resourceUsage().maxRSS / 1024, before = peak();
  await assert.rejects(unpack(link), RangeError);
  assert.ok(peak() - before < 300, `${Math.round(peak() - before)} MB more memory`);
});
