# KNot

[![Tests](https://github.com/nexus421/KNot/actions/workflows/test.yml/badge.svg)](https://github.com/nexus421/KNot/actions/workflows/test.yml)
[![Latest release](https://img.shields.io/github/v/release/nexus421/KNot?label=release)](https://github.com/nexus421/KNot/releases/latest)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)
![Java](https://img.shields.io/badge/Java-25%2B-ED8B00?logo=openjdk&logoColor=white)
![Ktor](https://img.shields.io/badge/Ktor-3.6-087CFA?logo=ktor&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue)

**K**otlin **Not**ification, a lean webhook-to-mail bridge. KNot accepts an HTTP webhook and sends its content as a
plain-text mail over SMTP. It is for services that can call a webhook but cannot send mail themselves: Grafana
alerts, CI/CD pipelines, uptime checks, small internal tools. One JSON config file, one fat JAR, one systemd service.

## Features

- One endpoint, `POST /hook` with a small JSON body. The API key alone selects the target
- Any number of targets, each with its own recipient, SMTP account and subject and body framing
- STARTTLS or implicit TLS with certificate and host name verification, plaintext only on request for internal relays
- Retries for transient SMTP failures, none for rejected credentials, finite SMTP timeouts
- Rate limit per target, with one system mail when a target reaches it
- System mails when KNot starts and stops
- Strict config: unknown keys and invalid values stop the start, all problems are reported at once
- `check`, `key` and `test=<target>` on the command line
- No database, no UI, no state beyond the running process

## Scope

KNot is feature complete for what it is meant to do and follows KISS. It should stay simple, in the code and in
daily use: as little configuration as possible, as much as needed. Every feature brings new settings and new things
that can break. So new features are not ruled out, but most requests will be declined, good ideas included. KNot is
maintained: security fixes, bug fixes and dependency updates keep coming.

KNot will not get:

- Templating, attachments or HTML mails
- Config hot reload
- TLS in the app, that is the reverse proxy's job
- A database, a queue or a UI

Bug reports are always welcome. Report security issues privately, see [SECURITY.md](SECURITY.md). Please open an
issue before you send a pull request for a new feature.

## Quick start

Needs Java 25. Take `knot.jar` from the [latest release](https://github.com/nexus421/KNot/releases/latest) or build
it with `./gradlew buildFatJar` (`build/libs/knot.jar`). Copy `config.example.json` to `config.json`, fill in
recipients and SMTP accounts and give every target a fresh API key from `java -jar knot.jar key`. Check the SMTP
account of a target with a test mail, then start the server:

```bash
java -jar knot.jar test=ops config=config.json
```

```bash
java -jar knot.jar config=config.json
```

Send a hook:

```bash
curl -X POST http://127.0.0.1:8080/hook \
  -H "X-API-Key: <apiKey of a target>" \
  -H "Content-Type: application/json" \
  -d '{"subject": "HighCPU firing", "body": "CPU > 90% for 5 minutes"}'
```

KNot listens on plain HTTP, by default only on `127.0.0.1`. TLS is left to a reverse proxy such as
[Kovexy](https://github.com/nexus421/Kovexy), Caddy or Zoraxy. As a service with systemd see
[Deployment](docs/deployment.md).

## Documentation

- [Usage](docs/usage.md): sending hooks, payload, responses, delivery and system mails
- [Configuration](docs/configuration.md): command line, exit codes, config file
- [Deployment](docs/deployment.md): systemd, moving from before 1.2.0, reverse proxy, logs
- [Security](docs/security.md): API keys, rate limit, request limits, SMTP transport, logging
- [Development](docs/development.md): build, tests, project layout

## Why KNot

KNot does one thing: it turns a webhook into a mail. It is reduced to what that needs and aims to be simple, stable,
secure and reliable. A feature has to earn its place, because every feature is one more thing to configure and
maintain.

It exists because I found no tool that only sends a webhook as a mail over SMTP. With KNot the SMTP credentials live
in one place instead of in every service, and my own projects offer a webhook and need no SMTP at all.

KNot is written with AI. Code, tests and documentation were created with Claude by Anthropic and fully reviewed by
me.

## License

[MIT](LICENSE), Copyright (c) 2026 Marvin Kickner.
