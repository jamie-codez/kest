// Two release channels, both built by .github/workflows/release.yml:
//   prod  -> stable versions            (v0.4.0)
//   dev   -> prereleases                (v0.4.0-dev.1), marked as pre-releases on GitHub
// main is the integration branch and is not released. Work flows main -> dev -> prod.
//
// CHANGELOG.md is only written on prod. A changelog commit on dev would conflict with prod's
// every time dev is merged into prod, so dev skips that plugin and its commit step finds nothing to commit.
const branch = process.env.GITHUB_REF_NAME || "";
const stable = branch === "prod";

const plugins = [
  ["@semantic-release/commit-analyzer", {
    preset: "conventionalcommits",
    releaseRules: [
      { type: "perf", release: "patch" },
      { type: "refactor", release: "patch" },
      { type: "build", scope: "deps", release: "patch" },
    ],
  }],
  ["@semantic-release/release-notes-generator", { preset: "conventionalcommits" }],
  ...(stable ? [["@semantic-release/changelog", { changelogFile: "CHANGELOG.md" }]] : []),
  ["@semantic-release/exec", {
    prepareCmd: "rm -rf packages/cli/build/distributions && ./gradlew --no-daemon --console=plain :cli:distZip :cli:distTar -Pversion=${nextRelease.version} && cp install.sh packages/cli/build/distributions/install.sh",
    publishCmd: "./gradlew --no-daemon --console=plain --parallel publish -Pversion=${nextRelease.version}",
  }],
  ["@semantic-release/git", {
    assets: ["CHANGELOG.md"],
    message: "chore(release): ${nextRelease.version} [skip ci]\n\n${nextRelease.notes}",
  }],
  ["@semantic-release/github", {
    assets: [
      { path: "packages/cli/build/distributions/kest-*.zip", label: "kest CLI (zip)" },
      { path: "packages/cli/build/distributions/kest-*.tar", label: "kest CLI (tar)" },
      { path: "packages/cli/build/distributions/install.sh", label: "install.sh" },
    ],
  }],
];

module.exports = {
  branches: ["prod", { name: "dev", prerelease: "dev" }],
  tagFormat: "v${version}",
  plugins,
};
