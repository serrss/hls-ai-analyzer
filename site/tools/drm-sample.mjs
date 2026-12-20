// Makes the example of the DRM page: the keys of a stream for three systems, and the initialization section of its video.
// One system asks for another key than the rest. The video is a test picture and the key IDs are made up.
//   node site/tools/drm-sample.mjs    (needs ffmpeg)
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const out = join(dirname(fileURLToPath(import.meta.url)), "..", "samples", "drm");
const KEY = "6d0f3a52c1b84e7f9a2d5c80e1f7b346", OLD = "a91e77c04d2b4b0c8f3650d2c6be1f08", IV = "1f3c5a7988b6d4f20e2c4a6880a6c4e2";
const WIDEVINE = "edef8ba979d64acea3c827dcd51d21ed", PLAYREADY = "9a04f07998404286ab92e65be0885f95";

const hex = (s) => Buffer.from(s, "hex"), u32 = (n) => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return b; };
const box = (type, ...parts) => { const body = Buffer.concat(parts); return Buffer.concat([u32(body.length + 8), Buffer.from(type), body]); };
const pssh = (system, data) => box("pssh", u32(0), hex(system), u32(data.length), data);
const dashes = (id) => id.replace(/^(.{8})(.{4})(.{4})(.{4})/, "$1-$2-$3-$4-");

const widevine = (id) => pssh(WIDEVINE, Buffer.concat([hex("1210"), hex(id), hex("48f3c6899b06")])); // the key ID, and "cbcs"
function playReady(id) {
  const b = hex(id), guid = Buffer.concat([b.subarray(0, 4).reverse(), b.subarray(4, 6).reverse(), b.subarray(6, 8).reverse(), b.subarray(8)]);
  const xml = Buffer.from(`<WRMHEADER xmlns="http://schemas.microsoft.com/DRM/2007/03/PlayReadyHeader" version="4.3.0.0"><DATA><PROTECTINFO><KIDS><KID ALGID="AESCBC" VALUE="${guid.toString("base64")}"></KID></KIDS></PROTECTINFO><LA_URL>https://license.example.com/playready</LA_URL></DATA></WRMHEADER>`, "utf16le");
  const head = Buffer.alloc(10);
  head.writeUInt32LE(xml.length + 10, 0); head.writeUInt16LE(1, 4); head.writeUInt16LE(1, 6); head.writeUInt16LE(xml.length, 8);
  return Buffer.concat([head, xml]);
}

/** The same initialization section, but its sample entry says that the samples are encrypted. */
function encrypt(b) {
  const inside = { moov: 0, trak: 0, mdia: 0, minf: 0, stbl: 0, stsd: 8 };
  const parts = [];
  for (let at = 0; at < b.length;) {
    const size = b.readUInt32BE(at), type = b.toString("latin1", at + 4, at + 8), body = b.subarray(at + 8, at + size);
    if (type === "avc1") {
      const tenc = Buffer.concat([hex("0100000000190100"), hex(KEY), hex("10"), hex(IV)]);
      parts.push(box("encv", body, box("sinf", box("frma", Buffer.from("avc1")), box("schm", u32(0), Buffer.from("cbcs"), hex("00010000")), box("schi", box("tenc", tenc)))));
    } else if (type in inside) {
      parts.push(box(type, body.subarray(0, inside[type]), encrypt(body.subarray(inside[type])), ...(type === "moov" ? [widevine(KEY), pssh(PLAYREADY, playReady(KEY))] : [])));
    } else {
      parts.push(b.subarray(at, at + size));
    }
    at += size;
  }
  return Buffer.concat(parts);
}

const dir = mkdtempSync(join(tmpdir(), "drm-sample-"));
try {
  const file = join(dir, "clear.mp4");
  execFileSync("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", "testsrc2=s=1280x720:r=25:d=1", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
    "-fflags", "+bitexact", "-flags:v", "+bitexact", "-movflags", "frag_keyframe+empty_moov+default_base_moof", file]);
  const clear = readFileSync(file);
  writeFileSync(join(out, "init.mp4"), encrypt(clear.subarray(0, clear.indexOf("moof") - 4)));
} finally {
  rmSync(dir, { recursive: true, force: true });
}

const tag = (system, uri, more = "") => `#EXT-X-KEY:METHOD=SAMPLE-AES,URI="${uri}",${more}KEYFORMAT="${system}",KEYFORMATVERSIONS="1"`;
const keys = (id) => [
  tag("com.apple.streamingkeydelivery", `skd://${dashes(KEY)}`),
  tag("urn:uuid:" + dashes(WIDEVINE), `data:text/plain;base64,${widevine(KEY).toString("base64")}`, `KEYID=0x${KEY.toUpperCase()},`),
  tag("com.microsoft.playready", `data:text/plain;charset=UTF-16;base64,${playReady(id).toString("base64")}`),
].join("\n") + "\n";
writeFileSync(join(out, "keys.txt"), keys(KEY));
writeFileSync(join(out, "old-key.txt"), keys(OLD));
