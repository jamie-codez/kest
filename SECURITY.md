# Security policy

## Supported versions

Kest is a preview (0.x). Security fixes go into the latest stable release on `prod` and are not back-ported to older 0.x versions. Prereleases from `dev` are not supported: upgrade to the next stable release.

## Reporting a vulnerability

**Do not open a public issue for a security problem.** Report it privately:

- Use GitHub's **Security** tab on [jamie-codez/kest](https://github.com/jamie-codez/kest) and choose **Report a vulnerability**. This opens a private advisory that only the maintainers can see.

Please include the package and version, the smallest steps that show the problem, what you expected, and what happened. A proof of concept is welcome, but do not test against systems you do not own.

The maintainer aims to acknowledge a report within five working days, to agree a fix and a disclosure date with you, and to credit you in the advisory if you want that.

## Scope

In scope: the framework packages under `packages/` and the `kest` command line tool, including the code they generate.

Out of scope: the example applications under `examples/`, the test fixtures (for example the sample AWS keys in `examples/platform-tests`), and the documentation site under `website/`, unless a page itself causes a vulnerability.

## Deployment notes

These are not bugs, but they matter in production:

- **The API reference is public by default.** `useDocs` serves the reference without a token, because its routes skip the application's global guards. Turn it off outside development with `useDocs { enabled = ... }`.
- **Secrets belong in the environment or a secret store**, not in source files. The configuration examples use placeholders only.
- **JWT, OAuth and session settings** have defaults for local development. Set your own signing keys, token lifetimes and cookie flags before you deploy.
- **There has been no external security review** of Kest. Treat it as preview software until one is done.
