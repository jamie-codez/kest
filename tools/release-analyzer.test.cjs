// Run with: node --test tools/release-analyzer.test.cjs
// The expected values were recorded from @semantic-release/commit-analyzer (preset conventionalcommits, with the
// perf, refactor and build(deps) rules in .releaserc.cjs). Website commits are the one deliberate difference: they release nothing.
const test = require("node:test");
const assert = require("node:assert/strict");
const { releaseFor, analyzeCommits } = require("./release-analyzer.cjs");

const cases = [
  ["feat(orm): add a query", "minor"],
  ["fix(http): answer 413", "patch"],
  ["perf(core): cache lookups", "patch"],
  ["refactor(core): split a module", "patch"],
  ["build(deps): bump a library", "patch"],
  ["build: change a script", null],
  ["docs: explain pagination", null],
  ["chore: tidy", null],
  ["ci(release): publish from dev", null],
  ["not a conventional message", null],
  ["feat(orm)!: drop an overload", "major"],
  ["fix(cli): change an option\n\nBREAKING CHANGE: remove --old", "major"],
  ["fix(cli): change an option\n\n  BREAKING CHANGE: remove --old", "major"],
  ["fix(cli): change an option\n\nbreaking change: remove --old", "major"],
  ["fix(cli): change an option\n\nBREAKING-CHANGE: remove --old", "major"],
  ["fix: x\n\nBreaking change in prose is not a note", "major"],
  ["feat(orm): a\n\nbreaking changes are rare", "minor"],
  ['Revert "feat(orm): add a query"\n\nThis reverts commit a1.', "patch"],
  ["revert: feat(orm): add a query", null],
  // website: never releases, not even when breaking, reverted, or mixed with a releasable commit
  ["feat(website): sitemap", null],
  ["feat(website)!: drop a page", null],
  ["docs(website): explain", null],
  ['Revert "docs(website): explain"\n\nThis reverts commit a2.', null],
  ["revert(website): explain", null],
];

test("releaseFor matches the recorded release types", () => {
  for (const [message, expected] of cases) {
    assert.equal(releaseFor(message), expected, JSON.stringify(message));
  }
});

test("the highest release wins across a batch", () => {
  const commits = (...messages) => ({ commits: messages.map((message) => ({ message })) });
  assert.equal(analyzeCommits({}, commits("fix: a", "feat(orm): b")), "minor");
  assert.equal(analyzeCommits({}, commits("fix: a", "feat(orm)!: b")), "major");
  assert.equal(analyzeCommits({}, commits("feat(website): a", "fix: b")), "patch");
  assert.equal(analyzeCommits({}, commits("feat(website): a", "docs: b")), null);
});
