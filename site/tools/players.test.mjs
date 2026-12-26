// node --test site/tools/players.test.mjs
// What /players says about the answers of the analyzer, and that the film it shows does what the guide says.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const { PLACES, SAYS, later, summary, verdict, years } = await import(new URL("../src/players-words.js", import.meta.url));
const known = new Map([["web", { id: "web" }], ["old", { id: "old", oldest: 2014, newest: 2016 }], ["new", { id: "new", oldest: 2015, newest: 2016 }]]);
const report = (id, plays, year) => ({ id, name: id.toUpperCase(), plays, year });

test("the answer for all players", () => {
  const say = (...reports) => { const { title, rest } = summary(reports, known); return `${title}. ${rest}`.trim(); };
  assert.equal(say(report("web", "YES"), report("old", "YES"), report("new", "YES")), "All 3 players play it.");
  assert.equal(say(report("web", "YES"), report("old", "YES", 2016), report("new", "YES")), "All 3 players play it. With OLD from 2016.");
  assert.equal(say(report("web", "YES"), report("old", "YES", 2014), report("new", "NO")), "2 of 3 players play it. Not with NEW.");
  assert.equal(say(report("web", "PARTLY"), report("old", "MAYBE"), report("new", "YES", 2016)), "1 of 3 players plays it. With NEW from 2016. Only in part with WEB. Maybe with OLD.");
  assert.equal(say(report("web", "NO"), report("old", "NO"), report("new", "NO")), "None of the 3 players plays it.");
  assert.equal(say(report("web", "NO"), report("old", "MAYBE"), report("new", "NO")), "No player is sure to play it. Maybe with OLD. Not with WEB and NEW.");
});

test("the verdict has a year only when older TVs are different", () => {
  assert.equal(verdict(report("old", "YES", 2015), known.get("old")), `${SAYS.YES} from 2015`);
  assert.equal(verdict(report("old", "YES", 2014), known.get("old")), SAYS.YES);
  assert.equal(verdict(report("old", "PARTLY", 2016), known.get("old")), `${SAYS.PARTLY} from 2016`);
  assert.equal(verdict(report("old", "NO", 2016), known.get("old")), SAYS.NO);
  assert.equal(verdict(report("web", "MAYBE"), known.get("web")), SAYS.MAYBE);
});

test("every model year is asked for once, and has the same place for all TVs", () => {
  const asked = [], all = years(known.get("new"), (names) => { asked.push(names); return [report("new", "NO", 1999)]; });
  assert.deepEqual(asked, ["new:2015", "new:2016"]);
  assert.deepEqual(all.map((y) => y.year), [2015, 2016]);
  assert.equal(later(known.get("old"), known), 0);
  assert.equal(later(known.get("new"), known), 1);
});

const module = new URL("../../web/target/hls-checker.js", import.meta.url), { existsSync } = await import("node:fs");
test("the page has a place for every player of the analyzer, and its film plays like the guide says", { skip: !existsSync(module) && "needs web/target/hls-checker.js" }, async () => {
  const checker = await import(module), players = checker.knownPlayers();
  assert.deepEqual(PLACES.flatMap(([, ids]) => ids), players.map((p) => p.id));
  const file = (url) => ({ url, text: readFileSync(new URL(`../samples/film/${url.split("/").at(-1)}`, import.meta.url), "utf8") });
  const top = file("https://example.com/master.m3u8"), docs = [top, ...checker.links(top).map((l) => file(l.url))];
  assert.equal(docs.length, 6);
  assert.deepEqual(checker.check(docs).findings, []);
  const guide = readFileSync(new URL("../../docs/players.md", import.meta.url), "utf8"), says = { YES: "yes", PARTLY: "partly", MAYBE: "maybe", NO: "no" };
  for (const r of checker.players(docs)) {
    const p = players.find((x) => x.id === r.id), name = p.oldest || !r.version ? r.name : `${r.name} ${r.version}`;
    const answer = r.plays !== "NO" && r.year > p.oldest ? `${says[r.plays]}, from ${r.year}` : says[r.plays];
    const line = guide.split("\n").find((l) => l.startsWith(`  ${name} `));
    assert.ok(line?.slice(name.length + 2).trim().startsWith(answer), `the guide says about ${name}: ${line}`);
    for (const point of r.points) assert.ok(guide.includes(point.text), `the guide doesn't say about ${name}: ${point.text}`);
    if (p.oldest) for (const y of years(p, (names) => checker.players(docs, names))) assert.equal(y.plays === "NO", r.plays === "NO" || y.year < r.year, `${name} ${y.year}`);
  }
});
