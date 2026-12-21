# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project state

KNot (Kotlin Notification) turns a webhook into a plain-text mail over SMTP. One fat JAR, one JSON config, no
database, no UI, no state beyond the running process. Repository, README, unit and workflows follow the sister
projects Dirl, Kodic and Argos. [README.md](README.md) is the short project page, the details live in
[docs/](docs): usage, configuration, deployment, security and development (build, release, project layout). Read
[docs/security.md](docs/security.md) before changing API key handling, the hook route, mail framing or logging.

## Commands

Use the Gradle wrapper.

```bash
./gradlew test buildFatJar
```

```bash
./gradlew run --args="config=config.json"
```

The fat JAR is `build/libs/knot.jar`. After changing dependencies or the build, check that
`unzip -p build/libs/knot.jar META-INF/services/org.slf4j.spi.SLF4JServiceProvider` prints
`bayern.kickner.klogger.slf4j.KloggerServiceProvider`, CI checks the same.

## Toolchain

- Kotlin 2.5.0, Ktor 3.6 through the Ktor Gradle plugin (`buildFatJar`), Gradle 9.9.4. Toolchain Amazon Corretto 25.
- Klogger 0.5.0 (with SLF4J provider) from `https://maven.kickner.bayern/releases`, the only SLF4J provider.
- No KotNexLib: `ResultOf2` is an own copy in `ResultOf2.kt`.
- `BuildConfig` (`VERSION`, `BUILD_TIME`) is generated into `build/` on every build, never commit it.

## Scope

KNot follows KISS, see the README section "Scope" with its list of non-goals. Prefer a fixed, sensible default over
a new setting. Add features, options or settings only when the user asks for them explicitly, and check the
non-goals first.

## Rules

- The API key is the only authentication and selects the target. Compare keys in constant time
  (`MessageDigest.isEqual` in `AppConfig`), never echo or log a key or an SMTP password. `Target` and `SmtpConfig`
  leave them out of `toString`.
- The config is strict: unknown keys and invalid values stop the start, all issues in one message. A new rule goes
  into `validate` in `ConfigLoader.kt` with a case in `ConfigLoaderTest`, a new field also into
  `docs/configuration.md`. Messages never contain the JSON document.
- Recipient, sender and SMTP account come from the config only, a caller sets nothing but subject and body.
- Exit code `1` (failed start) is restarted by `knot.service`, `64` and `78` are in its `RestartPreventExitStatus`,
  see `docs/configuration.md`. The unit hands the config over on standard input (`config=-`).
- `GET /healthz` is the health check, `GET /health` stays as an alias for monitors set up before 1.2.0.

## Code style

Same conventions as [DemoAiProject](https://github.com/nexus421/DemoAiProject): `.not()` instead of `!`, small `if`s
without braces, `runCatching` by default, expected outcomes as `ResultOf2` and sealed types instead of exceptions,
`staticLog` with `private const val TAG` in top-level code and receiver helpers in classes, KDoc on every public
declaration. No em dashes, no en dashes and no semicolons in prose (README, KDoc, comments). Code, KDoc, comments,
README and docs are English.

Keep the README short: no implementation details there, they belong into docs/. Update docs/ and KDoc in the same
change as the code.
