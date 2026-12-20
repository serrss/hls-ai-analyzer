// A playlist as the part of an address after the #, which browsers don't send to any server: `text=` and the text, or `z=` and
// the compressed text, with a checksum.
const LIMIT = 10_000_000; // a short link can contain a lot of the same

const collect = async (stream) => {
  const parts = [], reader = stream.getReader();
  let size = 0;
  for (let next; !(next = await reader.read()).done;) {
    size += next.value.length;
    if (size > LIMIT) { await reader.cancel(); throw new RangeError("too large"); }
    parts.push(next.value);
  }
  return new Uint8Array(await new Blob(parts).arrayBuffer());
};

export async function pack(text) {
  if (typeof CompressionStream === "undefined") return `text=${encodeURIComponent(text)}`;
  const bytes = await collect(new Blob([text]).stream().pipeThrough(new CompressionStream("deflate")));
  let letters = "";
  for (const b of bytes) letters += String.fromCharCode(b);
  return `z=${btoa(letters).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/, "")}`;
}

/** Throws when the address is cut off or changed. */
export async function unpack(part) {
  if (part.startsWith("text=")) return decodeURIComponent(part.slice(5));
  const letters = atob(part.slice(2).replaceAll("-", "+").replaceAll("_", "/"));
  const bytes = Uint8Array.from(letters, (c) => c.charCodeAt(0));
  return new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(await collect(new Blob([bytes]).stream().pipeThrough(new DecompressionStream("deflate"))));
}
