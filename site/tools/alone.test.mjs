// node --test site/tools/alone.test.mjs
// Where evaluation/alone.mjs sees the mistake in an example of the documentation, and when a model has found it.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const { found, pairs } = await import(new URL("../../evaluation/alone.mjs", import.meta.url));
const EXAMPLES = readFileSync(new URL("../../docs/EXAMPLES.md", import.meta.url), "utf8");

/** The pair for one example, whose lines begin with " ", "-" or "+". */
const pair = (...diff) => pairs(`# Examples\n\n### \`A_CODE\`\n\n\`\`\`diff\n${diff.join("\n")}\n\`\`\`\n\n## More\n`)[0];

test("every example is a pair, with places inside its wrong playlist", () => {
  const all = pairs(EXAMPLES);
  assert.deepEqual(all.map((p) => p.code), [...EXAMPLES.matchAll(/^### `(\w+)`$/gm)].map((m) => m[1]));
  assert.ok(all.length > 100, `only ${all.length}`);
  for (const { code, wrong, right, places } of all) {
    assert.notDeepEqual(wrong, right, code);
    assert.ok(places.length && places.every((p) => Number.isInteger(p) && p >= 1 && p <= wrong.length), `${code}: ${places} of ${wrong.length} lines`);
    assert.equal(new Set(places).size, places.length, code);
    assert.deepEqual([...wrong, ...right].filter((l) => /^[-+]#|^```/.test(l)), [], code); // nothing of the diff is left
  }
});

test("a line that is wrong, too many or in the wrong place has its own number", () => {
  assert.deepEqual(pair(" #EXTM3U", "-#a", "+#b", "", " 1.ts"), { code: "A_CODE", wrong: ["#EXTM3U", "#a", "", "1.ts"], right: ["#EXTM3U", "#b", "", "1.ts"], places: [2] });
  assert.deepEqual(pair(" #EXTM3U", "-#a", " 1.ts").places, [2]);
  assert.deepEqual(pair(" #EXTM3U", "-#a", "-#b", "+#c", "+#d", "+#e", " 1.ts").places, [2, 3]);
  assert.deepEqual(pair("-#a", " #b", "-#c", "+#d").places, [1, 3]);
  assert.deepEqual(pair(" #EXTM3U", "-#a", " #b", " #c", "+#a", " 1.ts").places, [2, 5]); // where it is, and where it should be
});

test("a line that is only missing has the place where it belongs", () => {
  assert.deepEqual(pair(" #EXTM3U", "+#a", " #b", " 1.ts"), { code: "A_CODE", wrong: ["#EXTM3U", "#b", "1.ts"], right: ["#EXTM3U", "#a", "#b", "1.ts"], places: [2] });
  assert.deepEqual(pair("+#EXTM3U", " #a", " 1.ts").places, [1]);
  assert.deepEqual(pair(" #EXTM3U", " 1.ts", "+#a").places, [2]); // after the last one there is no other
  assert.deepEqual(pair(" #EXTM3U", "+#a", "+#b", " #c", " 1.ts").places, [2]);
  assert.deepEqual(pair(" #EXTM3U", "+#a", " #b", " #c", "+#d", " 1.ts").places, [2, 4]);
});

test("two missing lines with one between them have two places", () => {
  assert.deepEqual(pair(" #EXTM3U", "+#a", " #b", "+#c", " #d", " 1.ts").places, [2, 3]);
});

test("a mistake is found on its line, or one above or below", () => {
  const at = (...lines) => lines.map((line) => ({ line, severity: "error", why: "" }));
  for (const line of [4, 5, 6]) assert.equal(found(at(line), [5]), true, `line ${line}`);
  for (const line of [3, 7, 0, -5]) assert.equal(found(at(line), [5]), false, `line ${line}`);
  assert.equal(found(at(1, 9), [5, 8]), true);
  assert.equal(found(at(1, 11), [5, 8]), false);
  assert.equal(found([], [5]), false);
});
