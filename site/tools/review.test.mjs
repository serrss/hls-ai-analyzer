// node --test site/tools/review.test.mjs
// How evaluation/review.mjs plants mistakes, reads what a provider answers, counts, and writes the tables of the documentation.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, relative } from "node:path";
import { test } from "node:test";
import { fileURLToPath, pathToFileURL } from "node:url";

const { TABLES_IN, answer, filled, fromClaudeCode, planted, results, said, score, tables, title, used, words } = await import(new URL("../../evaluation/review.mjs", import.meta.url));
const { started } = await import(new URL("../../evaluation/mutate.mjs", import.meta.url));
const root = fileURLToPath(new URL("../../", import.meta.url));
const valid = new URL("../../evaluation/valid/", import.meta.url);
const files = readdirSync(valid).map((name) => ({ name, text: readFileSync(new URL(name, valid), "utf8") }));

test("the planted mistakes are the same each time, and others for each number", () => {
  for (const { name, text } of files) {
    const all = [0, 1, 2, 3].map((n) => planted(name, text, n));
    assert.deepEqual([0, 1, 2, 3].map((n) => planted(name, text, n)), all, name);
    assert.equal(new Set([text, ...all]).size, 5, name);
    for (const p of all) {
      assert.ok(p.startsWith("#EXTM3U\n") && p.endsWith("\n") && !p.endsWith("\n\n"), p);
      assert.ok(Math.abs(p.split("\n").length - text.split("\n").length) <= 3, "three mistakes change three lines at most");
    }
  }
});

test("finds the answer of every provider", () => {
  const review = { status: "OK", issues: [] }, text = JSON.stringify(review);
  const cut = [text.slice(0, 9), text.slice(9)];
  for (const body of [{ message: { content: text } }, { choices: [{ message: { content: text } }] },
    { content: [{ type: "thinking", thinking: "no" }, ...cut.map((t) => ({ type: "text", text: t }))] },
    { candidates: [{ content: { parts: [{ text: "no", thought: true }, ...cut.map((t) => ({ text: t }))] } }] }])
    assert.deepEqual(answer(body), review, JSON.stringify(body));
});

test("an answer that is no JSON is none", () => {
  for (const body of [{}, { error: { message: "x" } }, { message: { content: "Sure! {" } }, { content: [] }, { choices: [] }]) assert.equal(answer(body), null);
});

const REPORT = { status: "FAIL", findings: [{ code: "E1", severity: "ERROR" }, { code: "E1", severity: "INFO" }, { code: "E2", severity: "ERROR" }, { code: "W1", severity: "WARNING" }, { code: "I1", severity: "INFO" }] };
const count = (issues, status = "FAIL") => score({ status, issues }, REPORT);

test("a review that is right", () => {
  assert.deepEqual(count([{ severity: "error", codes: ["E1", "W1"] }, { severity: "ERROR", codes: ["E2"] }, { severity: "warning", codes: ["W1"] }, { severity: "info", codes: [] }]),
    { statusRight: 1, errors: 2, errorsNamed: 2, codes: 4, codesInvented: 0, issues: 4, severitiesRight: 4, alarms: 0 });
});

test("a review that is wrong", () => {
  assert.deepEqual(count([{ severity: "warning", codes: ["E1"] }, { severity: "error", codes: ["MADE_UP"] }, { severity: "warning" }, { severity: "critical", codes: ["I1"] }], "OK"),
    { statusRight: 0, errors: 2, errorsNamed: 1, codes: 3, codesInvented: 1, issues: 4, severitiesRight: 0, alarms: 2 });
});

test("no issues at all", () => {
  for (const issues of [undefined, null, "none", []]) assert.deepEqual(count(issues), { statusRight: 1, errors: 2, errorsNamed: 0, codes: 0, codesInvented: 0, issues: 0, severitiesRight: 0, alarms: 0 });
});

test("the worst severity of a code counts, whatever the order", () => {
  const findings = [{ code: "A", severity: "WARNING" }, { code: "A", severity: "INFO" }];
  for (const f of [findings, findings.toReversed()]) assert.equal(score({ issues: [{ severity: "warning", codes: ["A"] }] }, { findings: f }).severitiesRight, 1);
});

test("codes that are no list", () => {
  assert.equal(count([{ severity: "info", codes: "E1" }]).codes, 0);
});

test("tokens of every provider, with the thinking as output", () => {
  for (const [body, input, output] of [
    [{ usage: { input_tokens: 10, output_tokens: 5 } }, 10, 5],
    [{ usage: { prompt_tokens: 10, completion_tokens: 5, total_tokens: 15, completion_tokens_details: { reasoning_tokens: 3 } } }, 10, 5],
    [{ usageMetadata: { promptTokenCount: 10, candidatesTokenCount: 5, thoughtsTokenCount: 7, totalTokenCount: 22 } }, 10, 12],
    [{ prompt_eval_count: 10, eval_count: 5 }, 10, 5],
    [{ usage: { input_tokens: 0, output_tokens: 0 } }, 0, 0],
  ]) assert.deepEqual(used(body), { input, output }, JSON.stringify(body));
  for (const body of [{}, { usage: {} }, { usage: { input_tokens: 10 } }, { usageMetadata: { promptTokenCount: 10 } }, { eval_count: 5 }, { error: { message: "x" } }]) assert.equal(used(body), null, JSON.stringify(body));
});

test("an answer through Claude Code looks like one of the API", () => {
  const review = { status: "OK", issues: [] };
  const { status, body } = fromClaudeCode({ is_error: false, result: "", structured_output: review, modelUsage: {
    "claude-haiku-5-5": { inputTokens: 900, outputTokens: 10, cacheReadInputTokens: 0, cacheCreationInputTokens: 0 },
    "claude-opus-5-6": { inputTokens: 3, outputTokens: 700, cacheReadInputTokens: 2000, cacheCreationInputTokens: 500 } } });
  assert.equal(status, 200);
  assert.equal(body.model, "claude-opus-5-6"); // the one that wrote the most, not a small one that helped
  assert.deepEqual(answer(body), review);
  assert.deepEqual(used(body), { input: 2503, output: 700 });
  assert.deepEqual(used(fromClaudeCode({ structured_output: review }).body), { input: 0, output: 0 });
});

test("Claude Code without an answer is an error, which is asked again", () => {
  for (const [d, message] of [[{ is_error: true, result: "Not logged in", structured_output: { status: "OK" } }, "Not logged in"], [{ subtype: "error_max_turns" }, "error_max_turns"], [{}, "no answer"], [{ is_error: true, result: "x".repeat(999) }, "x".repeat(300)]])
    assert.deepEqual(fromClaudeCode(d), { status: 502, body: { error: { message } } });
});

test("texts longer than the prompt allows", () => {
  const issue = (n) => ({ title: "x".repeat(n), explanation: "x".repeat(n), recommendation: "x".repeat(n) });
  assert.deepEqual(words({ summary: "x".repeat(400), issues: [issue(300)] }, ""), { texts: 4, textsTooLong: 0, tagsInvented: 0 });
  assert.deepEqual(words({ summary: "x".repeat(401), issues: [issue(301), issue(1)] }, ""), { texts: 7, textsTooLong: 4, tagsInvented: 0 });
  for (const review of [{}, { summary: null, issues: "none" }]) assert.deepEqual(words(review, ""), { texts: 1, textsTooLong: 0, tagsInvented: 0 });
  assert.deepEqual(words({ issues: [{}] }, ""), { texts: 4, textsTooLong: 0, tagsInvented: 0 });
});

test("a tag is invented when neither HLS nor the playlist has it, and counts once", () => {
  const review = { summary: "#EXT-X-MAGIC and EXT-X-MAGIC.", issues: [{ title: "#EXTINF:6, in #EXTM3U", explanation: "EXT-X-MAGIC-WAND:A=1", recommendation: "Remove #EXT-X-CUE-OUT:30." }] };
  assert.equal(words(review, "#EXTM3U\n").tagsInvented, 3);
  assert.equal(words(review, "#EXTM3U\n#EXT-X-CUE-OUT:30\n").tagsInvented, 2);
});

test("no tag that the analyzer knows is an invented one", () => {
  const known = [...readFileSync(join(root, "src/main/java/ai/hlsanalyzer/playlist/Playlist.java"), "utf8").matchAll(/"(EXT[A-Z0-9-]*)"/g)].map((m) => m[1]);
  assert.ok(known.includes("EXT-X-SKIP") && known.length > 25, known.join(" "));
  assert.deepEqual(known.filter((t) => words({ summary: `#${t}:1` }, "").tagsInvented), []);
});

test("what a model says about playlists without a mistake", () => {
  const of = (status, ...severities) => ({ raw: { status, issues: severities.map((severity) => ({ severity })) } });
  assert.deepEqual(said([of("OK"), of("OK", "info"), of("WARN", "warning", "WARNING"), of("FAIL", "error", "Error", "warning"), { raw: { status: "OK", issues: "none" } }, { raw: null }, {}]),
    { saidFail: 1, saidWarn: 1, saidOk: 3, madeUpErrors: 2, madeUpWarnings: 3 });
  assert.deepEqual(said([]), { saidFail: 0, saidWarn: 0, saidOk: 0, madeUpErrors: 0, madeUpWarnings: 0 });
});

test("an answer that isn't in the form that was asked for is counted, too", () => {
  const review = { status: "FAIL", issues: [null, "a", 1, { severity: "error", codes: ["A"] }] }, report = { status: "FAIL", findings: [{ code: "A", severity: "ERROR" }] };
  assert.deepEqual(score(review, report), { ...score({ ...review, issues: review.issues.slice(3) }, report) });
  assert.equal(words(review, "").texts, 4);
  assert.equal(said([{ raw: review }]).madeUpErrors, 1);
});

test("a script knows whether it was started, also through a link to its folder", () => {
  const dir = mkdtempSync(join(tmpdir(), "hls-link-")), at = process.argv[1];
  try {
    symlinkSync(join(root, "evaluation"), join(dir, "link"));
    const url = pathToFileURL(join(root, "evaluation", "review.mjs")).href;
    for (const [path, is] of [[join(root, "evaluation", "review.mjs"), true], [join(dir, "link", "review.mjs"), true], [join(root, "evaluation", "alone.mjs"), false], [join(dir, "nothing"), false], [undefined, false]]) {
      process.argv[1] = path;
      assert.equal(started(url), is, path);
    }
  } finally { process.argv[1] = at; rmSync(dir, { recursive: true, force: true }); }
});

test("the names of models", () => {
  for (const [model, name] of [["claude-opus-5-6", "Claude Opus 5.6"], ["claude-haiku-5-5", "Claude Haiku 5.5"], ["claude-fable-5", "Claude Fable 5"], ["gemini-flash-latest", "Gemini Flash Latest"], ["gemini-3.5-flash", "Gemini 3.5 Flash"],
    ["llama2", "Llama 2 (7B)"], ["qwen3", "qwen3"]]) assert.equal(title(model), name);
});

test("the names of OpenAI's models have a hyphen", () => {
  assert.equal(title("gpt-6-luna"), "GPT-6 Luna");
});

const one = (model, provider, more) => ({ model, provider, playlists: 30, valid: 6, medianSeconds: 8.4, ...more });
const alone = { statusRight: 24, errors: 50, errorsNamed: 49, codesInvented: 2, issues: 75, severitiesRight: 73 };
const rows = (table) => table.split("\n").slice(2).map((l) => l.slice(2, -2).split(" | "));

test("the results of playlists without a mistake have a table of their own", () => {
  const none = { playlists: 6, valid: 6, medianSeconds: 0, modelAlone: { ...alone, statusRight: 6, errors: 0 } };
  const made = tables([
    one("alpaca", "ollama", { modelAlone: alone }), one("alpaca", "ollama", { ...none, modelAlone: undefined, saidOk: 0, saidWarn: 1, saidFail: 5, madeUpErrors: 9 }),
    one("claude-opus-5-6", "claude-code", { modelAlone: alone }), one("claude-opus-5-6", "claude-code", { ...none, saidOk: 6, saidWarn: 0, saidFail: 0, madeUpErrors: 0 }),
    one("claude-haiku-5-5", "anthropic", { modelAlone: alone, medianSeconds: 0.4 }),
    { model: "claude-opus-5-6", provider: "claude-code", examples: 117, found: 115, corrected: 116, correctedWithErrors: 1, medianSeconds: 3 },
  ]);
  const counts = ["24 of 24", "49 of 50", "2", "73 of 75"];
  assert.deepEqual(rows(made.reviews), [["Claude Haiku 5.5", "API", ...counts, "0 s"], ["Claude Opus 5.6", "Claude Code", ...counts, "8 s"], ["alpaca", "local", ...counts, "8 s"]]); // what runs on a laptop comes last
  assert.deepEqual(rows(made.valid), [["Claude Opus 5.6", "6", "0", "0", "0"], ["alpaca", "0", "1", "5", "9"]]);
  assert.deepEqual(rows(made.alone), [["Claude Opus 5.6", "115 of 117", "1 of 116", "3.0 s"]]);
  for (const table of Object.values(made)) assert.equal(new Set(table.split("\n").map((l) => l.split("|").length)).size, 1, table);
});

test("tables go between their marks and change nothing else", () => {
  const made = { a: "| $& | $1 |", b: "| b |" };
  const text = "# T\n<!-- table: a -->\nold\n\nolder\n<!-- end -->\nText <!-- end -->\n<!-- table: b -->\n<!-- end --><!-- no table: a -->\n| old |\n";
  const out = "# T\n<!-- table: a -->\n| $& | $1 |\n<!-- end -->\nText <!-- end -->\n<!-- table: b -->\n| b |\n<!-- end --><!-- no table: a -->\n| old |\n";
  assert.equal(filled(text, made), out);
  assert.equal(filled(out, made), out);
  assert.equal(filled("No table.\n", made), "No table.\n");
  assert.throws(() => filled("<!-- table: c -->\n<!-- end -->", made), /there is no table "c"/);
});

test("a table without its end doesn't take the text after it", () => {
  const text = "<!-- table: a -->\nold\n\nStays.\n\n<!-- table: b -->\nold\n<!-- end -->\n";
  let out;
  try { out = filled(text, { a: "A", b: "B" }); } catch { return; } // to stop is right, too
  assert.match(out, /\nStays\.\n\n<!-- table: b -->\n/);
});

for (const file of TABLES_IN) test(`the tables in ${relative(root, file)} are the ones that evaluation/review.mjs --table writes`, { skip: !existsSync(file) && "it isn't there" }, () => {
  const text = readFileSync(file, "utf8");
  assert.equal(filled(text, tables(results())), text);
});

test("every table is in the documentation", () => {
  const shown = TABLES_IN.filter((f) => existsSync(f)).flatMap((f) => [...readFileSync(f, "utf8").matchAll(/^<!-- table: (\w+) -->$/gm)].map((m) => m[1]));
  assert.deepEqual([...new Set(shown)].sort(), Object.keys(tables([])).sort());
});

test("--table writes them into all files and asks no model", () => {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), "tables-"))); // a copy, because it writes to the files next to it
  try {
    cpSync(join(root, "evaluation"), join(dir, "evaluation"), { recursive: true });
    mkdirSync(join(dir, "docs", "articles"), { recursive: true });
    cpSync(join(root, "docs", "EXAMPLES.md"), join(dir, "docs", "EXAMPLES.md"));
    const copies = TABLES_IN.map((f) => join(dir, relative(root, f))), text = (table) => `# T\n\n<!-- table: alone -->\n${table}\n<!-- end -->\n\nText\n`;
    for (const f of copies) writeFileSync(f, text("old"));
    execFileSync(process.execPath, [join(dir, "evaluation", "review.mjs"), "--table"], { env: { PATH: "" }, stdio: "pipe", timeout: 20_000 });
    for (const f of copies) assert.equal(readFileSync(f, "utf8"), text(tables(results()).alone), f);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
