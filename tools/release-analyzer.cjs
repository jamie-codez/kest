// The commit analyzer for semantic-release (see .releaserc.cjs). It replaces @semantic-release/commit-analyzer.
//
// It reads the same Conventional Commits rules, and it decides the same release type for every commit except one:
// a commit whose scope is "website" never releases. The website is documentation, and it ships on its own
// (website.yml deploys it on prod), so a website change must not bump the library version.
//
//   breaking change (`type!:` or a BREAKING CHANGE footer) -> major
//   feat                                                     -> minor
//   fix, perf, refactor, revert, build(deps)                 -> patch
//   anything else, or a message that is not Conventional      -> no release
//
// The highest release type among the commits wins, as in semantic-release. This module has no dependencies,
// so it loads from the repository without an install.

const HEADER = /^(\w+)(?:\(([^)]*)\))?(!)?:\s/;
const BREAKING_FOOTER = /^BREAKING[ -]CHANGE:/m;
const ORDER = ["patch", "minor", "major"];

function releaseFor(message) {
  const header = message.split("\n", 1)[0];
  const match = HEADER.exec(header);
  if (!match) return null;
  const [, type, scope, bang] = match;
  if (scope === "website") return null;
  if (bang || BREAKING_FOOTER.test(message)) return "major";
  if (type === "feat") return "minor";
  if (["fix", "perf", "refactor", "revert"].includes(type)) return "patch";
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
