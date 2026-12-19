// Records the requests of hls.js and writes them as a HAR (HTTP Archive 1.2) file.

const MAX_MEDIA = 64 * 1024 * 1024;
const MAX_TEXT = 64 * 1024 * 1024;
const MAX_REQUESTS = 20000;
const KEY_BYTES = 16;

export class Recorder {
  entries = [];
  full = false;
  #media = 0;
  #text = 0;

  /** @param keepMedia whether to keep the content of segments; @param onEntry gets each finished request */
  constructor(keepMedia, onEntry) {
    this.keepMedia = keepMedia;
    this.onEntry = onEntry;
  }

  /** For the option xhrSetup of hls.js, which runs once for each request, including retries. */
  attach = (xhr, url, context) => {
    const e = {
      url: new URL(url, location.href).href, finalUrl: null, range: null, at: new Date(), start: performance.now(), head: 0, end: 0,
      status: 0, statusText: "", headers: [], size: 0, content: null, error: null,
    };
    if (context?.rangeEnd) e.range = `bytes=${context.rangeStart ?? 0}-${context.rangeEnd - 1}`;
    xhr.addEventListener("loadstart", () => { e.at = new Date(); e.start = performance.now(); });
    // Before the player sees the answer: it hands media over to its worker, and then it's gone from here.
    xhr.addEventListener("readystatechange", () => {
      if (xhr.readyState === XMLHttpRequest.HEADERS_RECEIVED) {
        e.head = performance.now();
        e.status = xhr.status;
        e.statusText = xhr.statusText;
        e.headers = xhr.getAllResponseHeaders().trim().split(/\r?\n/).filter((h) => h.includes(":"))
          .map((h) => ({ name: h.slice(0, h.indexOf(":")).trim(), value: h.slice(h.indexOf(":") + 1).trim() }));
        const end = xhr.responseURL;
        if (end && end !== e.url.replace(/#.*/, "")) e.finalUrl = end;
      } else if (xhr.readyState === XMLHttpRequest.DONE && xhr.status) {
        this.#keep(e, xhr.response);
      }
    });
    xhr.addEventListener("error", () => { e.error = "net::ERR_FAILED"; });
    xhr.addEventListener("abort", () => { e.error = "net::ERR_ABORTED"; });
    xhr.addEventListener("timeout", () => { e.error = "net::ERR_TIMED_OUT"; });
    xhr.addEventListener("loadend", () => {
      e.end = performance.now();
      if (e.error) e.status = 0;
      if (this.entries.length >= MAX_REQUESTS) this.full = true;
      if (!this.full) this.entries.push(e);
      this.onEntry(e);
    });
  };

  #keep(e, body) {
    if (typeof body === "string") {
      e.size = new Blob([body]).size;
      this.#text += e.size;
      if (this.#text > MAX_TEXT) this.full = true;
      else e.content = body;
    } else if (body instanceof ArrayBuffer) {
      e.size = body.byteLength;
      if (e.size === KEY_BYTES || !this.keepMedia || this.#media + e.size > MAX_MEDIA) return;
      this.#media += e.size;
      e.content = new Blob([body]);
    }
  }

  /** hls.js gives up slow requests itself, so they look canceled here. */
  timedOut(url) {
    const e = this.entries.findLast((x) => x.url === url);
    if (e?.error === "net::ERR_ABORTED") e.error = "net::ERR_TIMED_OUT";
  }

  async har(version) {
    const log = {
      version: "1.2", creator: { name: "hls-ai-analyzer.com/player", version },
      browser: { name: navigator.userAgent, version: "" }, pages: [],
    };
    // In parts, so that the whole recording never has to be one string.
    const parts = [JSON.stringify({ log }).slice(0, -2), ',"entries":['];
    for (const [i, e] of this.entries.entries()) {
      const media = e.content instanceof Blob;
      const content = {
        size: e.size, mimeType: e.headers.find((h) => h.name.toLowerCase() === "content-type")?.value ?? "",
        ...(media ? { encoding: "base64", text: await base64(e.content) } : e.content === null ? {} : { text: e.content }),
      };
      const wait = Math.max(0, (e.head || e.end) - e.start);
      const receive = e.head ? Math.max(0, e.end - e.head) : 0;
      parts.push((i ? "," : "") + JSON.stringify({
        startedDateTime: e.at.toISOString(), time: wait + receive,
        request: {
          method: "GET", url: e.url, httpVersion: "", cookies: [], headers: e.range ? [{ name: "Range", value: e.range }] : [],
          queryString: [], headersSize: -1, bodySize: 0,
        },
        response: {
          status: e.status, statusText: e.statusText, httpVersion: "", cookies: [], headers: e.headers, content, redirectURL: "",
          headersSize: -1, bodySize: e.size, ...(e.finalUrl ? { _finalURL: e.finalUrl } : {}), ...(e.error ? { _error: e.error } : {}),
        },
        cache: {}, timings: { blocked: -1, dns: -1, connect: -1, send: 0, wait, receive, ssl: -1 },
      }));
    }
    parts.push("]}}");
    return new Blob(parts, { type: "application/json" });
  }
}

function base64(blob) {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(r.result.slice(r.result.indexOf(",") + 1));
    r.onerror = () => reject(r.error);
    r.readAsDataURL(blob);
  });
}
