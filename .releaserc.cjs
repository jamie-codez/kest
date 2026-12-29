// Only dev publishes releases, as prereleases (for example 1.0.0-dev.12), marked as pre-releases on GitHub.
// The project is in its alpha/beta stage, so prod does not release: release.yml runs only on pushes to dev.
// Stable versions return when the project leaves that stage. main is the integration branch and is not released.
// Work flows main -> dev -> prod, and website.yml deploys the docs from prod.
//
// The analyzer is tools/release-analyzer.cjs: the Conventional Commits rules, except that a commit scoped
// to "website" never releases.
//
// CHANGELOG.md is only written on prod. A changelog commit on dev would conflict with prod's
// every time dev is merged into prod, so dev skips that plugin and its commit step finds nothing to commit.
const branch = process.env.GITHUB_REF_NAME || "";
const stable = branch === "prod";

const plugins = [
  ["./tools/release-analyzer.cjs", {}],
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
