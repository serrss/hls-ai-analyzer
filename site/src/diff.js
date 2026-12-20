// The rows of the table that shows a comparison, for the page and for tools/build.mjs. Differences about the same thing that
// follow each other share its name.
const MOST = 3;
const KIND = { quality: "", audio: "Audio", subtitles: "Subtitles", captions: "Captions", video: "Video" };

export function subject({ area, where, everywhere }) {
  if (!where.length) return "The stream";
  if (everywhere) return area === "quality" ? "All qualities" : area === "subtitles" ? "All subtitles" : `All ${area}`;
  const names = where.length <= MOST ? where.join(", ") : `${where.slice(0, MOST).join(", ")} and ${where.length - MOST} more`;
  return KIND[area] ? `${KIND[area]}: ${names}` : names;
}

export function rows(differences) {
  const out = [];
  let head = null;
  for (const d of differences) {
    const name = subject(d), same = head && head.subject === name;
    const row = { subject: same ? null : name, span: 1, change: d.change.toLowerCase(), effect: d.effect ?? null,
      what: d.change === "CHANGED" ? d.what : d.change === "ADDED" ? "Added" : "Removed",
      before: d.change === "CHANGED" ? d.before : d.change === "ADDED" ? "Missing" : "Available",
      after: d.change === "CHANGED" ? d.after : d.change === "ADDED" ? "Available" : "Missing" };
    if (same) head.span++; else head = row;
    out.push(row);
  }
  return out;
}
