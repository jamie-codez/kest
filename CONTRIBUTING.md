# Contributing to Kest

## Commit messages drive releases

Every push to `dev` is built, tested and passed to [semantic-release](https://semantic-release.gitbook.io), which reads the commit messages and decides the next version by itself. `dev` publishes prereleases; `prod` does not release while the project is in alpha/beta. See [Branches and releases](#branches-and-releases). So commit messages must follow **Conventional Commits**:

```
<type>(<optional scope>): <short summary>

<optional body: what and why>

<optional footer: BREAKING CHANGE: ... , Closes #123>
```

| Type | Use for | Release |
|---|---|---|
| `feat` | a new feature | **minor** (0.1.0 to 0.2.0) |
| `fix` | a bug fix | **patch** (0.1.0 to 0.1.1) |
| `perf`, `refactor` | faster or cleaner, same behaviour | patch |
| `docs`, `test`, `chore`, `ci`, `build`, `style` | everything else | no release |
| any type with `!` (`feat!: ...`) or a `BREAKING CHANGE:` footer | an incompatible change | **major** |
| any type with scope `website` (`docs(website): ...`) | the documentation site | **no release**, whatever the type |

Examples:

```
feat(graphql): generate interfaces and unions from @GqlInterface
fix(http): answer 413 for an upload above the body limit
docs: explain cursor pagination
feat(orm)!: drop the deprecated findAll(Sort) overload

BREAKING CHANGE: use findAll(Pageable) instead
```

Use the **scope** for the package (`core`, `http`, `orm`, `graphql`, `cli`, `docs`...). Pull request titles are checked against the same rules, and the title becomes the commit message when you squash-merge.

## Building and testing

```bash
./gradlew build                      # compile, run the processor, run the tests
tools/test-infra.sh up all           # start PostgreSQL, MySQL, MongoDB, Redis, brokers, Loki, Prometheus, Tempo, Grafana in Docker
./gradlew build --rerun-tasks        # tests that need those servers skip themselves when they are not running
tools/test-infra.sh down
```

JDK 21 is required (`JAVA_HOME`). The `:examples:platform-tests` task also needs a JDK 21 toolchain: its graceful-shutdown tests start a subprocess on Java 21, and the task fails if Gradle cannot find one. The docs site is in `website/` (`pnpm install && pnpm dev`). Docs pages are hand-written MDX in `website/content/`: edit them directly. `bash tools/gen-pages.sh` rebuilds the sidebar and checks the links. It never rewrites a page.

## Branches and releases

Work lands on `main`, is promoted to `dev`, and then to `prod`:

1. Open a pull request into `main`. Its title must be a Conventional Commit, because it becomes the commit message on squash-merge.
2. Merge `main` into `dev`. The push publishes a prerelease such as `1.0.0-dev.12`, if it has a releasable commit.
3. Stable releases are paused while the project is in alpha/beta. `prod` is deployed (the docs site) but does not publish a version. When the project is ready for a stable release, the release workflow goes back on `prod`, and this step returns.

Nothing is released by hand. The `release` workflow publishes every package and the BOM to GitHub Packages, builds the `kest` CLI, tags the version and creates the GitHub release with the CLI attached. The rules are in `.releaserc.cjs` and the commit analyzer is `tools/release-analyzer.cjs`; the build that JitPack runs is in `jitpack.yml`.
