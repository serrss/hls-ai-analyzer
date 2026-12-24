// Turns the Markdown of docs/ into HTML for the website. It knows what these files use and stops at anything else, so that a
// page never shows half of it: headings, paragraphs, lists, tables, code, quotes, links, bold, italics.
export const esc = (s) => String(s).replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;");

/** The name of a heading in links, as GitHub makes it. */
export const anchor = (text) => text.replace(/`/g, "").toLowerCase().replace(/[^\p{L}\p{N}\s_-]/gu, "").trim().replace(/\s/g, "-");

const inCode = (text) => text.replace(/^ (.*) $/, "$1");

/** The words of a text without its marks, for titles and the search. */
export function plain(text) {
  const code = [];
  return text.replace(/(`+)(.+?)\1(?!`)/g, (_, marks, own) => `\0${code.push(inCode(own)) - 1}\0`)
    .replace(/!?\[([^\]]*)\]\([^)]*\)/g, "$1").replace(/\*\*/g, "").replace(/(^|\W)\*(\S[^*]*)\*/g, "$1$2").replace(/\\(.)/g, "$1")
    .replace(/\0(\d+)\0/g, (_, n) => code[n]);
}

const stop = (text) => { throw new Error(`can't show this: ${text.slice(0, 60)}`); };
// What GitHub shows in another way than as text, and this file doesn't know: at the start of a line (HTML, other kinds of quotes, code,
// lists, headings, rules, links and tables), and inside of it (deleted words, names of signs, italics and bold with _).
const LINE = /^(<|>|```|~~~|[*+] |\d+\) |#{5,} |=+$|-+$|([*_-])( *\2){2,}$|\[[^\]]+\]: |:?-+:? *\|)/;
const BOLD = /^\*\*((?:``(?:[^`]|`(?!`))+``|`[^`]+`|\\.|[^`\\])+?)\*\*(?!\*)/, ITALICS = /^\*(?![\s*])((?:``(?:[^`]|`(?!`))+``|`[^`]+`|\\.|\*\*[^*]+\*\*|[^`\\*])+?)(?<!\s)\*(?!\*)/;
const WORDS = /~~|&(\w+|#\w+);|(?<!\w)_+(?=\S)[^_]*(_[^_]+)*_+(?!\w)/;

/** The code of a check may break after an underscore, not in the middle of a word. */
const breakable = (code) => code.replaceAll("_", "_<wbr>");

/**
 * Bold, italics, code and links in one line of text.
 * @param link  turns the target of a link into an address, or fails
 * @param check says whether a word is the code of a check, which then becomes a link to its page
 */
export function inline(text, { link, check }, linked = false) {
  let out = "";
  for (let rest = text; rest;) {
    let m;
    if ((m = rest.match(/^(`+)(.+?)\1(?!`)/))) {
      const code = inCode(m[2]);
      out += check(code) && !linked ? `<a data-check="${code}" href="/checks/${code}">${breakable(code)}</a>` : `<code>${esc(code)}</code>`;
    } else if ((m = rest.match(/^\[((?:`[^`]*`|\[[^\][]*\]|[^\][`])*)\]\(([^)\s]+)\)/))) {
      const code = m[1].match(/^`(\w+)`$/)?.[1], to = link(m[2]);
      if (m[2].includes("(")) stop(rest); // the address can go on after the first ")"
      out += code && check(code) && to === `/checks/${code}` ? `<a data-check="${code}" href="${to}">${breakable(code)}</a>`
        : `<a href="${esc(to)}">${inline(m[1], { link, check }, true)}</a>`;
    } else if (/^(\*\*\*|!\[|<[a-z/!]|\[\^|\[[^\]]*\]\()/i.test(rest)) stop(rest);
    else if ((m = rest.match(BOLD))) out += `<b>${inline(m[1], { link, check }, linked)}</b>`;
    else if ((m = rest.match(ITALICS))) {
      if (/[\p{L}\p{N}]$/u.test(text.slice(0, text.length - rest.length))) stop(rest); // in a word, GitHub has other rules
      out += `<em>${inline(m[1], { link, check }, linked)}</em>`;
    } else if ((m = rest.match(/^\\([\\`*_{}[\]()#+.!|<>-])/))) out += esc(m[1]);
    else {
      m = rest.match(/^(?:[^`[*\\<!]+|.)/su);
      if (WORDS.test(m[0])) stop(m[0]);
      out += esc(m[0]);
    }
    rest = rest.slice(m[0].length);
  }
  return out;
}

const COMMENT = { sh: /(^|\s)(#.*)$/, yaml: /(^|\s)(#.*)$/, ini: /^()(#.*)$/, js: /(^|\s)(\/\/.*)$/, groovy: /(^|\s)(\/\/.*)$/ };
const COPIED = new Set(["sh", "yaml", "ini", "json", "js", "groovy", "html"]);

/** A window with code. What somebody would type gets a button to copy it, what a program prints doesn't. */
export function code(lines, language) {
  const mark = COMMENT[language];
  const shown = lines.map((l) => {
    if (language === "diff" && /^[-+]/.test(l)) return `<span class="${l[0] === "-" ? "gone" : "fresh"}">${esc(l)}</span>`;
    const m = mark && l.match(mark);
    return m ? `${esc(l.slice(0, m.index + m[1].length))}<i>${esc(m[2])}</i>` : esc(l);
  }).join("\n");
  return `<div class="window code">${COPIED.has(language) ? `<button class="copy" type="button">Copy</button>` : ""}<pre><code>${shown}</code></pre></div>`;
}

const cells = (line) => line.trim().replace(/^\||\|$/g, "").split(/(?<!\\)\|/).map((c) => c.trim().replaceAll("\\|", "|"));

/** @returns {{title: string, html: string, headings: {level: number, id: string, text: string}[], parts: {id: string, title: string, text: string}[]}} */
export function render(markdown, options) {
  const lines = markdown.split("\n"), headings = [], used = new Map(), out = [];
  const parts = [{ id: "", title: "", text: "" }], say = (words) => { parts.at(-1).text += `${words} `; };
  const text = (t) => inline(t, options);
  let title = "", i = 0;

  const START = /^(#{1,4} |```|\||> |- |\d+\. |<!--)/;
  /** The lines up to an empty one or the next block, as one. */
  const paragraph = () => {
    const own = [];
    for (; i < lines.length && lines[i].trim() && !(own.length && START.test(lines[i])); i++) {
      const line = lines[i].trim();
      if (own.length && /^(- |\d+\. )/.test(line)) throw new Error(`a list inside a list: ${line}`);
      if (LINE.test(line) || (own.length && START.test(line)) || (/( {2}|\\)$/.test(lines[i]) && lines[i + 1]?.trim())) stop(line);
      own.push(line);
    }
    return own.join(" ");
  };
  while (i < lines.length) {
    const line = lines[i];
    let m;
    if (!line.trim()) i++;
    else if (line.startsWith("<!--")) {
      while (i < lines.length && !lines[i].includes("-->")) i++;
      if (i === lines.length || !lines[i++].trimEnd().endsWith("-->")) stop(line);
    } else if ((m = line.match(/^(#{1,4}) (.+)$/))) {
      i++;
      const level = m[1].length, words = plain(m[2]), shown = inline(m[2], options, true);
      if (m[2].includes("](")) stop(line); // GitHub would name it after the words of the link alone
      if (level === 1) { if (title) throw new Error(`a second title: ${words}`); title = words; parts[0].title = words; continue; }
      const name = anchor(m[2]), n = used.get(name) ?? 0;
      used.set(name, n + 1);
      const id = n ? `${name}-${n}` : name;
      headings.push({ level, id, text: words });
      parts.push({ id, title: words, text: "" });
      out.push(`<h${level} id="${id}"><a href="#${id}">${shown}</a></h${level}>`);
    } else if ((m = line.match(/^```(\w*)$/))) {
      const end = lines.indexOf("```", i + 1);
      if (end < 0) throw new Error("a block of code has no end");
      out.push(code(lines.slice(i + 1, end), m[1]));
      say(lines.slice(i + 1, end).join(" "));
      i = end + 1;
    } else if (line.startsWith("|")) {
      const rows = [];
      while (i < lines.length && lines[i].startsWith("|")) rows.push(cells(lines[i++]));
      const [head, rule, ...body] = rows;
      if (!rule?.every((c) => /^:?-+:?$/.test(c)) || [rule, ...body].some((r) => r.length !== head.length)) throw new Error(`a table has another number of cells somewhere: ${line}`);
      const right = rule.map((c) => /^-+:$/.test(c) ? ' class="n"' : "");
      out.push(`<div class="d-table"><table>${head.some(Boolean) ? `<thead><tr>${head.map((c, n) => `<th${right[n]}>${text(c)}</th>`).join("")}</tr></thead>` : ""}<tbody>${
        body.map((r) => `<tr>${r.map((c, n) => `<td${right[n]}>${text(c)}</td>`).join("")}</tr>`).join("")}</tbody></table></div>`);
      say(rows.filter((_, n) => n !== 1).flat().map(plain).join(" "));
    } else if (line.startsWith("> ")) {
      const own = [];
      while (i < lines.length && /^>( |$)/.test(lines[i])) own.push(lines[i++].slice(2));
      const said = own.filter((l) => !/^\[!\w+\]$/.test(l));
      for (const l of said) if (/^(\s|$)/.test(l) || START.test(l) || LINE.test(l)) stop(`> ${l}`);
      out.push(`<div class="note"><p>${text(said.join(" "))}</p></div>`);
      say(plain(said.join(" ")));
    } else if ((m = line.match(/^(-|\d+\.) /))) {
      if (/^\d/.test(m[1]) && m[1] !== "1.") stop(line);
      const kind = m[1] === "-" ? "ul" : "ol", item = kind === "ul" ? /^- / : /^\d+\. /, items = [];
      while (i < lines.length && item.test(lines[i])) {
        lines[i] = lines[i].replace(item, "");
        const own = paragraph();
        if (/^\[[ x]\] /i.test(own)) stop(own);
        items.push(`<li>${text(own)}</li>`);
        say(plain(own));
        if (!lines[i]?.trim() && item.test(lines[i + 1] ?? "")) i++; // an empty line between two items
      }
      const next = lines.slice(i).find((l) => l.trim());
      if (/^\s/.test(next ?? "")) throw new Error(`a list inside a list, or more than one paragraph in an item: ${next}`);
      out.push(`<${kind}>${items.join("")}</${kind}>`);
    } else if (/^\s/.test(line)) stop(line);
    else { const own = paragraph(); out.push(`<p>${text(own)}</p>`); say(plain(own)); }
  }
  return { title, html: out.join("\n"), headings, parts: parts.map((p) => ({ ...p, text: p.text.trim() })) };
}
