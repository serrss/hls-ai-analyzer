// node --test site/tools/review.test.mjs
// How evaluation/review.mjs plants mistakes, reads what a provider answers, and counts.
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { test } from "node:test";

const { answer, planted, score } = await import(new URL("../../evaluation/review.mjs", import.meta.url));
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

// BUG in evaluation/review.mjs: a later INFO replaces the WARNING of the same code, and reports list the worst first.
test("the worst severity of a code counts, whatever the order", () => {
  const findings = [{ code: "A", severity: "WARNING" }, { code: "A", severity: "INFO" }];
  for (const f of [findings, findings.toReversed()]) assert.equal(score({ issues: [{ severity: "warning", codes: ["A"] }] }, { findings: f }).severitiesRight, 1);
});

// BUG in evaluation/review.mjs: codes that are no list end the whole evaluation with a TypeError.
test("codes that are no list", () => {
  assert.equal(count([{ severity: "info", codes: "E1" }]).codes, 0);
});
