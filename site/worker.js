// One address for the site: https://hls-ai-analyzer.com. Everything else is a static file.
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const local = url.hostname === "localhost" || url.hostname === "127.0.0.1";
    if (!local && (url.protocol === "http:" || url.hostname.startsWith("www."))) {
      url.protocol = "https:";
      url.hostname = url.hostname.replace(/^www\./, "");
      return Response.redirect(url.toString(), 301);
    }
    const file = await env.ASSETS.fetch(request);
    return url.pathname.endsWith(".mp4") && request.method === "GET" && file.status === 200 ? part(file, request.headers) : file;
  },
};

/** Static files come only as a whole, but a browser can't jump in a video without asking for a part of it. */
async function part(file, asked) {
  const headers = new Headers(file.headers);
  headers.set("accept-ranges", "bytes");
  const range = asked.get("range")?.match(/^bytes=(\d*)-(\d*)$/), known = asked.get("if-range");
  if (!range || !(range[1] || range[2]) || (known && known !== headers.get("etag"))) return new Response(file.body, { headers });
  const body = await file.arrayBuffer(), size = body.byteLength, [, first, last] = range;
  const from = first ? Number(first) : Math.max(0, size - Number(last));
  const to = first && last ? Math.min(Number(last), size - 1) : size - 1;
  if (first && last && Number(last) < from) return new Response(body, { headers }); // not a range, so it doesn't count
  headers.delete("content-length");
  headers.set("content-range", from > to ? `bytes */${size}` : `bytes ${from}-${to}/${size}`);
  return from > to ? new Response(null, { status: 416, headers }) : new Response(body.slice(from, to + 1), { status: 206, headers });
}
