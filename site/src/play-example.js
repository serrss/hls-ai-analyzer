// A stream for the page that simulates playback. It has one scene that its encoder didn't limit. The playlists have the size of
// each segment (EXT-X-BYTERANGE), so there are no segments behind them. No DOM here, so that tools/simulate.test.mjs can test it.

const SECONDS = 6, COUNT = 30, SCENE = [13, 18];
const QUALITIES = [["1080p", "1920x1080", 5800], ["720p", "1280x720", 3000], ["480p", "854x480", 1600], ["360p", "640x360", 900]];

/** How much of the declared bandwidth a segment needs. */
const share = (i) => (i >= SCENE[0] && i <= SCENE[1] ? 3.2 + 0.25 * Math.sin(i * 2.3) : 0.72 + 0.2 * Math.sin(i * 1.7));

const master = () => ["#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-INDEPENDENT-SEGMENTS",
  ...QUALITIES.flatMap(([name, size, kbps]) => [`#EXT-X-STREAM-INF:BANDWIDTH=${kbps * 1000},RESOLUTION=${size},CODECS="avc1.64001f,mp4a.40.2",FRAME-RATE=25.000,CLOSED-CAPTIONS=NONE`, `${name}.m3u8`]), ""].join("\n");

function media(name, kbps) {
  const lines = ["#EXTM3U", "#EXT-X-VERSION:6", "#EXT-X-INDEPENDENT-SEGMENTS", `#EXT-X-TARGETDURATION:${SECONDS}`, "#EXT-X-PLAYLIST-TYPE:VOD"];
  for (let i = 0, at = 0; i < COUNT; i++) {
    const bytes = Math.round(kbps * 125 * SECONDS * share(i));
    lines.push(`#EXTINF:${SECONDS.toFixed(3)},`, `#EXT-X-BYTERANGE:${bytes}@${at}`, `${name}.ts`);
    at += bytes;
  }
  return [...lines, "#EXT-X-ENDLIST", ""].join("\n");
}

/** Answers like fetch does. */
export const example = async (url) => {
  const name = new URL(url).pathname.split("/").at(-1).replace(".m3u8", ""), quality = QUALITIES.find(([n]) => n === name);
  return name === "master" ? new Response(master()) : quality ? new Response(media(name, quality[2])) : new Response("", { status: 404 });
};
