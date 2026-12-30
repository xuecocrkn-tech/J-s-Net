# J's Net

J's Net is an add-on for J's Computers in J's Tech Series. It provides asynchronous outbound HTTP(S) GET requests from in-game computers through the terminal.

## Compatibility

- Minecraft `1.21.1`
- NeoForge `21.1.248`
- Java `21`
- J's Tech Series / J's Computers `0.6.9a`
- J's Computers API `23` (the released API)

## In-game behavior

The computer must be connected to an in-game data network that has a reachable, online Mainframe. The check is performed when the command is invoked. HTTP work runs asynchronously on the Minecraft server, not on a client, and the request ID is scoped to the originating computer. A request cannot be read from another machine, even if the ID is known.

Terminal commands:

```text
wget https://example.com/ [file]
wget --status <id> [file]
curl https://example.com/
curl --status <id>
curl --read <id>
```

`wget` queues a GET request and saves the completed response as UTF-8 text to the requested file (or a filename derived from the URL). The computer needs a filesystem. `curl` queues a GET; use `--status` to check it and `--read` to print up to 16 KiB of its text response.

### Σ / Σ# support

This API-23-compatible release does not add `JNet.Http.*` calls to Σ or Σ#. The released J's Computers API 23 has no public add-on extension point for registering new Sigma world calls; that capability was added to the upstream development tree as API 24, which is not part of the released `0.6.9a` mod. JNet can add Sigma calls once the upstream maintainer ships a compatible extension API.

## Security and limits

Requests are made by the dedicated/integrated server process. J's Net is designed not to connect to the server's loopback or hosting services: it rejects loopback, private, link-local, multicast, reserved/documentation, metadata, and non-global IPv6 addresses; validates every DNS answer and connects directly to a validated numeric address to resist DNS rebinding; allows only HTTP on port 80 and HTTPS on port 443; performs TLS hostname verification; and refuses redirects. DNS uses the host OS resolver. Responses are limited to 1 MiB, headers and trailers to 16 KiB, response reading to 20 seconds, connect attempts to 5 seconds per address, and idle socket reads to 15 seconds. Requests are asynchronous, with four active jobs per machine, four worker threads total, at most 128 retained jobs, and a five-minute result lifetime. Only GET is currently implemented; compressed response encodings are refused.

These are in-process safeguards, not a substitute for operating-system or hosting-provider network egress controls. A server operator who needs a strict outbound allowlist should enforce it at the firewall or hosting layer as well. DNS resolution itself is performed by the host resolver and is outside the socket timeouts.

## Development build

Build the matching upstream artifacts locally first (this is not a remote publish):

```sh
cd /path/to/js-tech-series
./gradlew -Prelease \
  :core:publishToMavenLocal \
  :computers:publishToMavenLocal \
  :testkit:publishToMavenLocal \
  :gradle-plugin:publishToMavenLocal
```

Then, from the J's Net repository root, use Java 21:

```sh
./gradlew build
./gradlew runClient
./gradlew runServer
```

The add-on resolves the J's Core Gradle plugin and J's Computers development artifact from Maven Local. The built mod metadata requires both `jscore` and `jsc` at the matching upstream version; neither is bundled into J's Net.

## Mapping names

This project uses Parchment mappings for Minecraft `1.21.1`. Mojang mapping names are subject to their license; see the [Mojang mapping license](https://github.com/NeoForged/NeoForm/blob/main/Mojang.md).

## Resources

- [NeoForge documentation](https://docs.neoforged.net/)
- [J's Tech Series](https://github.com/jvpts11/js-tech-series)
