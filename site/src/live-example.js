// A live stream that only exists in this page, for looking at faults when nothing is broken. It answers like fetch does, with
// what a server would have at that moment. No DOM here, so that tools/live-example.test.mjs can test it.

const SECONDS = 2, WINDOW = 18;
const LANES = { "1080p": "RESOLUTION=1920x1080,BANDWIDTH=6000000", "720p": "RESOLUTION=1280x720,BANDWIDTH=3000000", "360p": "RESOLUTION=640x360,BANDWIDTH=900000" };

/** When something goes wrong, in seconds after the start. */
export const FAULTS = { "720p": 9, "360p": 24, audio: 34 };

const master = () => ["#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-INDEPENDENT-SEGMENTS",
  '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,CHANNELS="2",URI="audio.m3u8"',
  ...Object.entries(LANES).flatMap(([name, what]) => [`#EXT-X-STREAM-INF:${what},CODECS="avc1.64001f,mp4a.40.2",FRAME-RATE=25.000,CLOSED-CAPTIONS=NONE,AUDIO="a"`, `${name}.m3u8`]), ""].join("\n");

function media(name, start, now) {
  const passed = (now - start) / 1000, fault = passed >= FAULTS[name];
  let newest = 400 + Math.floor(passed / SECONDS);
  if (name === "720p" && fault) newest = 400 + Math.floor(FAULTS[name] / SECONDS); // its encoder stopped
  if (name === "360p" && fault && passed < FAULTS[name] + 5) newest -= 6; // a cache answers with an old one
  const first = newest - WINDOW + 1, lines = ["#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-INDEPENDENT-SEGMENTS", `#EXT-X-TARGETDURATION:${SECONDS}`, `#EXT-X-MEDIA-SEQUENCE:${first}`];
  const date = new Date(start + (first - 400 - 1) * SECONDS * 1000).toISOString();
  lines.push(`#EXT-X-PROGRAM-DATE-TIME:${date}`);
  for (let n = first; n <= newest; n++) lines.push(`#EXTINF:${SECONDS.toFixed(3)},`, name === "audio" && fault && n === 400 + Math.floor(FAULTS.audio / SECONDS) - 2 ? `${name}/${n}-new.ts` : `${name}/${n}.ts`);
  return [...lines, ""].join("\n");
}

/** @param clock the time in milliseconds */
export function example(clock = Date.now) {
  const start = clock();
  return async (url) => {
    const name = new URL(url).pathname.split("/").at(-1).replace(".m3u8", "");
    if (name !== "master" && name !== "audio" && !Object.hasOwn(LANES, name)) return new Response("", { status: 404 });
    return new Response(name === "master" ? master() : media(name, start, clock()));
  };
}
