// node --test site/tools/markdown.test.mjs
// The renderer for the Markdown in docs/, and whether it can show every file there.
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { test } from "node:test";
import { anchor, esc, inline, plain, render } from "./markdown.mjs";

const CHECK = "EXTINF_EXCEEDS_TARGET";
const options = { link: (to) => to, check: (word) => word === CHECK };
const html = (text, more) => render(text, { ...options, ...more }).html;
const line = (text, more) => inline(text, { ...options, ...more });
const block = (language, ...lines) => html(["```" + language, ...lines, "```"].join("\n"));

/** The tags that the renderer writes itself. */
const OWN = new RegExp(["</?(p|b|em|i|code|pre|ul|ol|li|table|thead|tbody|tr|th|td)>", "</(h[2-4]|a|span|div|button)>", '<(t[hd]) class="n">', '<(h[2-4]) id="[^"<>]*">',
  '<(a) href="[^"<>]*">', '<(a) data-check="\\w+" href="/checks/\\w+">', '<(span) class="(?:gone|fresh)">', '<(div) class="(?:window code|note|d-table)">', '<(button) class="copy" type="button">'].join("|"), "g");

/** Something in the HTML that came from the text: another tag or attribute, or one that is closed in the wrong place. */
function foreign(out) {
  const open = [];
  const rest = out.replace(/(?<=\w_)<wbr>(?=\w)/g, "").replace(OWN, (tag, ...names) => { // <wbr> only in the code of a check
    const name = names.find((n) => typeof n === "string");
    if (tag[1] !== "/") open.push(name);
    else if (open.at(-1) === name) open.pop();
    else open.push(tag);
    return "";
  });
  return open.length ? open.join(" ") : rest.match(/.{0,30}[<>"].{0,30}/s)?.[0];
}

test("a tag in a text stops it, and other signs are only signs", () => {
  for (const tag of ["<b>x</b>", "</p>", "<script>alert(1)</script>", "<IMG src=x onerror=alert(1)>", "<svg/onload=alert(1)>", "<!DOCTYPE html>", "<a href=x>"])
    for (const text of [tag, `a ${tag}`, `**${tag}**`, `*${tag}*`, `[${tag}](x)`, `- ${tag}`, `1. ${tag}`, `> ${tag}`, `## ${tag}`, `| a |\n|---|\n| ${tag} |`])
      assert.throws(() => html(text), /can't show this/, text);
  assert.equal(html('1 < 2 & 3 > 2, "so" <3'), "<p>1 &lt; 2 &amp; 3 &gt; 2, &quot;so&quot; &lt;3</p>");
  assert.equal(esc('<a href="x">&amp;</a>'), "&lt;a href=&quot;x&quot;&gt;&amp;amp;&lt;/a&gt;");
});

test("HTML in code is text", () => {
  const tag = `<img src=x onerror="a('b')"> & </code></pre>`, shown = "&lt;img src=x onerror=&quot;a('b')&quot;&gt; &amp; &lt;/code&gt;&lt;/pre&gt;";
  assert.equal(line(`\`${tag}\``), `<code>${shown}</code>`);
  for (const language of ["", "sh", "yaml", "ini", "json", "js", "groovy", "html", "text", "diff"])
    for (const before of ["", "# ", "x # ", "// ", "x // ", "-", "+"]) { // comments and changed lines get tags of their own
      const out = block(language, before + tag);
      assert.ok(out.includes(shown), `${language}: ${out}`);
      assert.equal(foreign(out), undefined, `${language}: ${out}`);
    }
});

test("no mix of signs becomes a tag or an attribute", () => {
  const signs = ["<", ">", '"', "&", "`", "``", "*", "**", "[", "]", "(", ")", "](", "\\", "#", "!", "=", " ", "a", "b c", "é", "\u2028", "<script>", "</p>", "<!--", "-->", '" onclick="x', CHECK, `\`${CHECK}\``];
  let seed = 1, shown = 0;
  const next = (max) => { seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0; return Math.floor(seed / 2 ** 32 * max); }; // the same texts each time
  for (let i = 0; i < 5000; i++) {
    const t = Array.from({ length: 1 + next(8) }, () => signs[next(signs.length)]).join("");
    for (const text of [t, `## ${t}`, `- ${t}\n- b`, `> ${t}`, `| a | b |\n|---|---:|\n| ${t} | c |`, `\`\`\`sh\n${t}\n\`\`\``, `\`\`\`diff\n-${t}\n+${t}\n\`\`\``, `[${t}](b)`, `[a](${t})`]) {
      let out;
      try { out = html(text); } catch (e) { assert.match(e.message, /can't show this|number of cells|has no end/, text); continue; }
      assert.equal(foreign(out), undefined, `${text}\n${out}`);
      shown++;
    }
  }
  assert.ok(shown > 20_000, `only ${shown}`);
});

test("every link goes through the function, and its answer is escaped", () => {
  const asked = [], link = (to) => { asked.push(to); return `/to?a=1&b="${to}"`; };
  const out = html("[a](one.md) and [*b* `c`](two.md#d)\n\n- [e](#f)\n\n| [g](https://example.com/?h=1&i=2) |\n|---|\n| [j[0]](../k.md) |\n\n> [l](m)", { link });
  assert.deepEqual(asked, ["one.md", "two.md#d", "#f", "https://example.com/?h=1&i=2", "../k.md", "m"]);
  assert.match(out, /^<p><a href="\/to\?a=1&amp;b=&quot;one\.md&quot;">a<\/a> and <a href="\/to\?a=1&amp;b=&quot;two\.md#d&quot;"><em>b<\/em> <code>c<\/code><\/a><\/p>/);
  assert.equal(out.match(/<a href="\/to\?a=1&amp;b=&quot;[^"]*&quot;">/g).length, 6);
  assert.equal(foreign(out), undefined);
});

test("a link that the function refuses isn't shown", () => {
  const link = (to) => { if (/^(?!https?:)[a-z]+:/i.test(to)) throw new Error(`no link to ${to}`); return to; };
  for (const to of ["javascript:alert(1)", "JavaScript:x", "data:text/html,x", "vbscript:x"])
    for (const text of [`[a](${to})`, `**[a](${to})**`, `[\`${CHECK}\`](${to})`, `- [a](${to})`, `> [a](${to})`, `## [a](${to})`, `| [a](${to}) |\n|---|\n| b |`]) assert.throws(() => html(text, { link }), /no link to/, text);
});

test("the code of a check is a link to its page, but not inside another link", () => {
  const page = `<a data-check="${CHECK}" href="/checks/${CHECK}">${CHECK.replaceAll("_", "_<wbr>")}</a>`;
  assert.equal(line(`\`${CHECK}\` and **\`${CHECK}\`**`), `${page} and <b>${page}</b>`);
  assert.equal(line(`[\`${CHECK}\`](https://example.com/checks/${CHECK})`, { link: (to) => new URL(to).pathname }), page);
  assert.equal(line(`[\`${CHECK}\`](#a) [see \`${CHECK}\`](#a)`), `<a href="#a"><code>${CHECK}</code></a> <a href="#a">see <code>${CHECK}</code></a>`);
  assert.equal(html(`## \`${CHECK}\``), `<h2 id="extinf_exceeds_target"><a href="#extinf_exceeds_target"><code>${CHECK}</code></a></h2>`);
  assert.equal(line(`\`ANOTHER_CODE\` ${CHECK}`), `<code>ANOTHER_CODE</code> ${CHECK}`);
});

test("bold, italics, code, and signs that mean themselves", () => {
  for (const [text, out] of [["**a** and *b c*", "<b>a</b> and <em>b c</em>"], ["**a *bc* `d*e`**", "<b>a <em>bc</em> <code>d*e</code></b>"], ["**\\*a**", "<b>*a</b>"],
    ["`**a** [b](c) \\*`", "<code>**a** [b](c) \\*</code>"], ["`` a`b ``", "<code>a`b</code>"], ["2 * 3 * 4, *.ts and *.m3u8", "2 * 3 * 4, *.ts and *.m3u8"], ["SEC_* and LL_*", "SEC_* and LL_*"],
    ["\\*a\\* \\`b\\` \\[c\\](d) \\<b> \\\\", "*a* `b` [c](d) &lt;b&gt; \\"], ["a[0] (b) [c]", "a[0] (b) [c]"]]) assert.equal(line(text), out, text);
});

test("bold and italics end at their own sign", () => {
  for (const [text, out] of [["*N* is 3, *M* is 4", "<em>N</em> is 3, <em>M</em> is 4"], ["*a* `b*c`", "<em>a</em> <code>b*c</code>"], ["*all **of** it*", "<em>all <b>of</b> it</em>"],
    ["*see `*.ts` there*", "<em>see <code>*.ts</code> there</em>"], ["**see `a/**` there**", "<b>see <code>a/**</code> there</b>"]]) assert.equal(line(text), out, text);
});

test("anchors as GitHub makes them", () => {
  for (const [heading, name] of [["What --fix corrects", "what---fix-corrects"], ["What `--fix` corrects", "what---fix-corrects"], ["Recordings (`.har` files)", "recordings-har-files"],
    ["It works in my browser, but the analyzer finds errors", "it-works-in-my-browser-but-the-analyzer-finds-errors"], [`\`${CHECK}\``, "extinf_exceeds_target"],
    ["What's new in 1.5?", "whats-new-in-15"], ["Picture & sound", "picture--sound"], ["Größe und Café", "größe-und-café"], ["**Bold** words", "bold-words"]]) assert.equal(anchor(heading), name, heading);
});

test("headings have a level, a name and their words, and the title is none of them", () => {
  const { title, html: out, headings } = render("# *All* the `options`\n\n## What `--fix` corrects\n\n### More\n\n#### More\n\n## More", options);
  assert.equal(title, "All the options");
  assert.deepEqual(headings, [{ level: 2, id: "what---fix-corrects", text: "What --fix corrects" }, { level: 3, id: "more", text: "More" }, { level: 4, id: "more-1", text: "More" }, { level: 2, id: "more-2", text: "More" }]);
  assert.equal(out, ['<h2 id="what---fix-corrects"><a href="#what---fix-corrects">What <code>--fix</code> corrects</a></h2>', '<h3 id="more"><a href="#more">More</a></h3>',
    '<h4 id="more-1"><a href="#more-1">More</a></h4>', '<h2 id="more-2"><a href="#more-2">More</a></h2>'].join("\n"));
});

test("one title, as plain words", () => {
  assert.equal(render('# Is 1 < 2 & "3"?', options).title, 'Is 1 < 2 & "3"?'); // the page escapes it
  assert.equal(render("a", options).title, "");
  assert.throws(() => html("# a\n\nb\n\n# c"), /a second title: c/);
  assert.equal(render("# a\n\n```sh\n# b\n```", options).title, "a");
});

test("a table with numbers to the right, a | in a cell, and no head when that is empty", () => {
  assert.equal(html("| Name | Count | Result |\n|:---|---:|:---:|\n| `a\\|b` | 1 | x |\n| c \\| *d* |  | y |\nText"), '<div class="d-table"><table><thead><tr><th>Name</th><th class="n">Count</th><th>Result</th></tr></thead><tbody>'
    + '<tr><td><code>a|b</code></td><td class="n">1</td><td>x</td></tr><tr><td>c | <em>d</em></td><td class="n"></td><td>y</td></tr></tbody></table></div>\n<p>Text</p>');
  assert.equal(html("| | |\n|---|---|\n| a | b |"), '<div class="d-table"><table><tbody><tr><td>a</td><td>b</td></tr></tbody></table></div>');
});

test("a table with a cell too many or too few stops it", () => {
  for (const rows of [["|---|---|", "| 1 |"], ["|---|---|", "| 1 | 2 | 3 |"], ["|---|---|", "| 1 | 2 |", "| `3|4` | 5 |"], ["| 1 | 2 |"], []])
    assert.throws(() => html(["| a | b |", ...rows].join("\n")), /another number of cells/, rows.join("\n"));
});

test("the line below the head of a table has as many cells, too", () => {
  for (const rule of ["|---|", "|---|---|---|"]) assert.throws(() => html(`| a | b |\n${rule}\n| 1 | 2 |`), /another number of cells/, rule);
});

test("code: comments stand out, and there is a button for what somebody would type", () => {
  const button = '<button class="copy" type="button">Copy</button>', shown = (text, first = button) => `<div class="window code">${first}<pre><code>${text}</code></pre></div>`;
  for (const [language, text, out] of [["sh", "ls  # all", "ls  <i># all</i>"], ["sh", "curl https://example.com/#a", "curl https://example.com/#a"], ["yaml", "a: 1 # b", "a: 1 <i># b</i>"], ["ini", "# a", "<i># a</i>"], ["ini", "a = b # c", "a = b # c"],
    ["js", "a(); // b", "a(); <i>// b</i>"], ["js", "a('https://example.com');", "a('https://example.com');"], ["groovy", "// a", "<i>// a</i>"], ["json", "{}", "{}"], ["html", "<p>", "&lt;p&gt;"]]) assert.equal(block(language, text), shown(out), language);
  for (const language of ["", "text"]) assert.equal(block(language, "# a // b"), shown("# a // b", ""), language);
  assert.equal(block("diff", " a", "-b", "+c"), shown(' a\n<span class="gone">-b</span>\n<span class="fresh">+c</span>', ""));
});

test("code stays as it is, up to its end", () => {
  assert.equal(block("text", "# a", "", "  - **b** [c](d)", "| e", "`f`"), '<div class="window code"><pre><code># a\n\n  - **b** [c](d)\n| e\n`f`</code></pre></div>');
  assert.throws(() => html("```sh\nls\n\nText"), /has no end/);
});

test("lists: an item can have more than one line, and there can be space between them", () => {
  assert.equal(html("- a\n  goes *on*\n  and on\n- b\n\n- c"), "<ul><li>a goes <em>on</em> and on</li><li>b</li><li>c</li></ul>");
  assert.equal(html("1. a\n2. b\n   c\n\nText"), "<ol><li>a</li><li>b c</li></ol>\n<p>Text</p>");
  assert.equal(html("Text:\n- a\n1. b\n## c"), '<p>Text:</p>\n<ul><li>a</li></ul>\n<ol><li>b</li></ol>\n<h2 id="c"><a href="#c">c</a></h2>');
});

test("a list inside a list stops it", () => {
  for (const text of ["- a\n  - b\n- c", "- a\n  - b", "1. a\n   - b\n2. c", "- a\n\n  - b"]) assert.throws(() => html(text), /a list inside a list/, text);
});

test("a quote is one note, without the mark for its kind", () => {
  assert.equal(html("> a *b*\n> c\n\nd"), '<div class="note"><p>a <em>b</em> c</p></div>\n<p>d</p>');
  assert.equal(html("> [!NOTE]\n> a"), '<div class="note"><p>a</p></div>');
});

test("comments are left out", () => {
  assert.equal(html('<!-- {"date": "2026-12-24"} -->\n\n# a\n\n<!-- table: b -->\n| c |\n|---|\n| d |\n<!-- end -->\n\ne\n\n<!-- f\n\ng -->\n\nh'),
    '<div class="d-table"><table><thead><tr><th>c</th></tr></thead><tbody><tr><td>d</td></tr></tbody></table></div>\n<p>e</p>\n<p>h</p>');
  assert.equal(html("a\n<!-- b -->\nc"), "<p>a</p>\n<p>c</p>");
  assert.throws(() => html("a\n\n<!-- b"), /can't show this/);
});

test("a comment in code stays", () => {
  assert.match(block("html", "<!-- a -->", "<p>"), /<code>&lt;!-- a --&gt;\n&lt;p&gt;<\/code>/);
  assert.equal(html("Before `<!-- end -->`."), "<p>Before <code>&lt;!-- end --&gt;</code>.</p>");
});

test("the search gets the words of each section", () => {
  const { parts } = render("# The *title*\n\nBefore **all**.\n\n## One `x`\n\n[Link](a.md)\n\n- item\n  goes on\n\n| Head |\n|---|\n| `b\\|c` |\n\n## Two\n\n> [!TIP]\n> Quote\n\n```sh\nls -l\nps\n```\n\n### Three", options);
  assert.deepEqual(parts, [{ id: "", title: "The title", text: "Before all." }, { id: "one-x", title: "One x", text: "Link item goes on Head b|c" }, { id: "two", title: "Two", text: "Quote ls -l ps" }, { id: "three", title: "Three", text: "" }]);
});

test("the search gets code as it is", () => {
  const code = `jq -r '"\\(.code) \\(.line)"' *.json > \`date\`.txt # **all**`;
  assert.equal(render(`\`\`\`sh\n${code}\n\`\`\``, options).parts[0].text, code);
});

test("the words of a text without its marks", () => {
  for (const [text, words] of [["**a** *b* `c` [d](e.md) ![f](g.png)", "a b c d f"], ["SEC_* and 2 * 3", "SEC_* and 2 * 3"], ["a \\| b \\*", "a | b *"], ["[*a* `b`](c)", "a b"]]) assert.equal(plain(text), words, text);
});

test("what it doesn't know stops it", () => {
  for (const text of ["![a](b.png)", "a ![b](c.png)", "---", "* a", "    a", "\ta", "<br>", "<details>\na\n</details>", "<https://example.com>", "a<br>b"]) assert.throws(() => html(text), /can't show this/, text);
});

test("everything else that GitHub shows in another way stops it, too", () => {
  const through = ["##### a", "````\na\n````", "~~~\na\n~~~", '[a](b "c")', "[a][b]\n\n[b]: https://example.com", "[a](https://example.com/b_(c))", "## [a](b)", "***a***", "__a__", "_a_", "~~a~~", "a &amp; b", "***", "+ a", "1) a", "2. a", "- [ ] a",
    "a\n===", "a\n---", "> - a", "a[^1]\n\n[^1]: b", "a*b*c", ">a", "a  \nb", "- a\n\n  b", "a | b\n--|--\nc | d", "```yaml title=a\nb\n```", "<!-- a --> b", "a\n<!-- b", "a\n* b"].filter((text) => { try { html(text); return true; } catch { return false; } });
  assert.deepEqual(through, []);
});

const docs = new URL("../../docs/", import.meta.url), read = (file) => readFileSync(new URL(file, docs), "utf8");
const known = new Set([...read("CHECKS.md").matchAll(/^\| `(\w+)` \|/gm)].map((m) => m[1]));
for (const file of ["", "articles/"].flatMap((folder) => readdirSync(new URL(folder, docs)).filter((f) => f.endsWith(".md")).map((f) => folder + f))) {
  test(`docs/${file} can be shown`, () => {
    const { title, html: out, headings, parts } = render(read(file), { link: (to) => to, check: (word) => known.has(word) });
    assert.ok(title, "it has no title"); // and a second one stops the renderer
    const ids = headings.map((h) => h.id);
    assert.deepEqual(ids.filter((id, i) => !id || ids.indexOf(id) !== i), [], "headings without an own name");
    assert.deepEqual([...out.matchAll(/ id="([^"]*)"/g)].map((m) => m[1]), ids);
    assert.deepEqual(parts.map((p) => p.id), ["", ...ids]);
    assert.equal(foreign(out), undefined);
    const outsideOfCode = out.replace(/<pre>[^]*?<\/pre>|<code>[^]*?<\/code>/g, "…").replace(/<[^>]+>/g, "\n");
    for (const text of [outsideOfCode, title, ...headings.map((h) => h.text)]) assert.equal(text.match(/.{0,40}(?:\]\(|\*\*|\*[\p{L}\p{N}]|[\p{L}\p{N}]\*|`|^#+ |&amp;\w+;).{0,40}/mu)?.[0], undefined, "Markdown is left");
  });
}
