// The commit analyzer for semantic-release (see .releaserc.cjs). It replaces @semantic-release/commit-analyzer.
//
// It applies the same Conventional Commits rules, and it decides the same release type for every commit except one:
// a commit whose scope is "website", or a revert of one, never releases. The website is documentation, and it ships
// on its own (website.yml deploys it on prod), so a website change must not bump the library version.
//
//   breaking change (`type!:`, or a BREAKING CHANGE note in any case, indented or not) -> major
//   feat                                                                              -> minor
//   fix, perf, refactor, build(deps)                                                  -> patch
//   a revert (git's `Revert "..."`)                                                   -> patch
//   anything else, or a message that is not Conventional                              -> no release
//
// A revert does not cancel the commit it reverts: the commits are analysed one by one and the highest release wins,
// as in @semantic-release/commit-analyzer. This module has no dependencies, so it loads from the repository
// without an install. tools/release-analyzer.test.cjs records its expected results.

const HEADER = /^(\w+)(?:\(([^)]*)\))?(!)?:\s/;
// Git's revert message. A `revert: ...` header is only a type, and it releases nothing, as in the Conventional Commits parser.
const REVERT = /^Revert "/;
const WEBSITE = /^(?:Revert "|revert: )?\w+\(website\)/;
// The notes the Conventional Commits parser accepts: at the start of a line, in any case, indented or not,
// followed by a colon, a space or nothing.
const BREAKING_NOTE = /^\s*BREAKING[ -]CHANGE(?::|\s)/im;
const ORDER = ["patch", "minor", "major"];

function releaseFor(message) {
  const header = message.split("\n", 1)[0];
  if (WEBSITE.test(header)) return null;
  const match = HEADER.exec(header);
  if (BREAKING_NOTE.test(message) || (match && match[3])) return "major";
  if (REVERT.test(header)) return "patch";
  if (!match) return null;
  const [, type, scope] = match;
  if (type === "feat") return "minor";
  if (["fix", "perf", "refactor"].includes(type)) return "patch";
  if (type === "build" && scope === "deps") return "patch";
  return null;
}

function analyzeCommits(_pluginConfig, context) {
  let highest = null;
  for (const commit of context.commits) {
    const release = releaseFor(commit.message);
    if (release && (highest === null || ORDER.indexOf(release) > ORDER.indexOf(highest))) highest = release;
  }
  return highest;
}

module.exports = { analyzeCommits, releaseFor };
