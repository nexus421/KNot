# Deployment

KNot runs as a systemd service behind a reverse proxy that does TLS. It writes no files and keeps nothing between
starts.

## Install with systemd

A server needs no clone. `master` is always the latest release, so this gets `knot.jar` with its SHA-256 sum, the
unit and the example config of the same version:

```bash
cd "$(mktemp -d)"
curl -fL --remote-name-all https://github.com/nexus421/KNot/releases/latest/download/knot.jar{,.sha256} \
  https://raw.githubusercontent.com/nexus421/KNot/master/{knot.service,config.example.json}
sha256sum -c knot.jar.sha256
```

For a fixed version replace `latest/download` with `download/v1.2.0` and `master` with `v1.2.0`. Or build the JAR
with `./gradlew buildFatJar` (`build/libs/knot.jar`). It needs Java 25 or newer, Amazon Corretto is recommended.
Then install, fill in recipients, SMTP accounts and an API key per target (`java -jar knot.jar key`), check and
start:

```bash
sudo install -Dm 0644 knot.jar /opt/knot/knot.jar
sudo install -Dm 0600 config.example.json /etc/knot/config.json
sudoedit /etc/knot/config.json
sudo java -jar /opt/knot/knot.jar config=/etc/knot/config.json check
sudo install -Dm 0644 knot.service /etc/systemd/system/knot.service
sudo systemctl daemon-reload
sudo systemctl enable --now knot
```

The unit runs KNot as a user that exists only while it runs (`DynamicUser=yes`), with the whole system read-only.
`/etc/knot/config.json` stays root's own file: systemd opens it and hands it to KNot on standard input
(`config=-`), KNot never reads the file itself. Unlike `LoadCredential` this mounts nothing, so it also works in an
unprivileged container.

Check the config before every restart:

```bash
sudo java -jar /opt/knot/knot.jar config=/etc/knot/config.json check
```

To update, replace `/opt/knot/knot.jar` and run `sudo systemctl restart knot`.

systemd restarts KNot after a failed start (exit code `1`), at most 5 times in 5 minutes, because every attempt sends
a started and a stopped mail. It does not restart after a wrong command line (`64`) or a rejected config (`78`), a
restart cannot fix either. See [Configuration](configuration.md#command-line) for all exit codes.

## Moving from the setup before 1.2.0

Before 1.2.0 KNot ran as the user `knot` from `/home/knot`, started through `run.sh`. That setup keeps working with
every newer JAR. To move to the unit above, with the new `knot.jar`, `knot.service` and the old config:

```bash
sudo systemctl stop knot
sudo install -Dm 0600 /home/knot/config.json /etc/knot/config.json
sudo install -Dm 0644 knot.jar /opt/knot/knot.jar
sudo install -Dm 0644 knot.service /etc/systemd/system/knot.service
sudo systemctl daemon-reload
sudo systemctl start knot
systemctl status knot
```

As long as the user `knot` exists, systemd runs the unit as that user instead of a dynamic one. Once KNot runs and
delivers mails, remove the old user and its home with the old copies of config, JAR and `run.sh`:

```bash
sudo systemctl stop knot
sudo userdel -r knot
sudo systemctl start knot
```

## Reverse proxy

KNot speaks plain HTTP and leaves TLS to a reverse proxy such as [Kovexy](https://github.com/nexus421/Kovexy), Caddy
or Zoraxy. Keep `listenHost` at `127.0.0.1` when the proxy runs on the same machine. If it runs elsewhere, bind to
the address the proxy reaches and allow the port only from the proxy, because the hop between them carries API keys
and mail content in plaintext.

- Let the proxy set or append `X-Forwarded-For`. KNot logs its last entry as the client address of rejected
  requests, see [Security](security.md#logging).
- If KNot is reachable from the internet, limit requests per client address in the proxy, e.g. with a rate limit
  rule or fail2ban on the proxy's access log. KNot cannot do that itself, it only sees the proxy, see
  [Security](security.md#api-keys).
- With `allowApiKeyInQuery` the key is part of the URL and may end up in the proxy's access log.

## Logs

KNot logs to stdout and stderr, systemd forwards both to the journal (`journalctl -u knot`). Libraries log through
Klogger's SLF4J provider, Ktor only from WARN on. What is logged and what never is, is described in
[Security](security.md#logging).

[Back to the README](../README.md)
