// What the page about players says. No DOM here: the build uses it for the example on /features, and tools/players.test.mjs tests it.

/** The players of the analyzer, by where people watch. */
export const PLACES = [["On a web page", ["hls.js", "shaka", "video.js"]], ["On phones and computers", ["apple", "android"]], ["On TVs", ["cast", "webos", "tizen"]]];
export const SAYS = { YES: "Plays", PARTLY: "Plays in part", MAYBE: "May play", NO: "Doesn’t play" };

const listed = (names) => names.length < 2 ? names.join("") : `${names.slice(0, -1).join(", ")} and ${names.at(-1)}`;

/** The answer for all players in a few words, and which of them are different. {@code known} has knownPlayers() of the module by id. */
export function summary(reports, known) {
  const those = (plays) => reports.filter((r) => r.plays === plays).map((r) => r.name), yes = those("YES").length, all = reports.length;
  const title = yes === all ? `All ${all} players play it` : yes ? `${yes} of ${all} players ${yes === 1 ? "plays" : "play"} it` : those("NO").length === all ? `None of the ${all} players plays it` : "No player is sure to play it";
  const newer = reports.filter((r) => r.plays === "YES" && r.year > known.get(r.id)?.oldest).map((r) => `With ${r.name} from ${r.year}.`);
  const others = [["PARTLY", "Only in part with"], ["MAYBE", "Maybe with"], ["NO", "Not with"]].filter(([plays]) => those(plays).length).map(([plays, word]) => `${word} ${listed(those(plays))}.`);
  return { title, rest: [...newer, ...those("NO").length === all ? [] : others].join(" ") };
}

/** What the TVs of each model year do with a stream. {@code ask} is players() of the module for this stream. */
export const years = ({ id, oldest, newest }, ask) => Array.from({ length: newest - oldest + 1 }, (_, i) => ({ ...ask(`${id}:${oldest + i}`)[0], year: oldest + i }));

/** How many years a TV comes after the first one that is known, so that the same year is in the same place for all of them. */
export const later = ({ oldest }, known) => oldest - Math.min(...[...known.values()].flatMap((p) => p.oldest ?? []));

/** The verdict on a player, with the first model year when older TVs don't play it. */
export const verdict = (report, known) => report.plays !== "NO" && report.year > known?.oldest ? `${SAYS[report.plays]} from ${report.year}` : SAYS[report.plays];
