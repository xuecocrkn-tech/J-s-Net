# J's Net

J's Net is an add-on for J's Computers in J's Tech Series. It provides outbound HTTP(S) GET requests from in-game computers through ordinary foreground terminal commands.

## Compatibility

- Minecraft `1.21.1`
- NeoForge `21.1.248`
- Java `21`
- J's Tech Series / J's Computers `0.6.9a`
- J's Computers API `23` (the released API)

## In-game behavior

The computer must be connected to an in-game data network with a reachable, online Mainframe. The check is performed when a command is invoked. HTTP work runs asynchronously on the Minecraft server; the terminal waits for the command without blocking the server tick. There is no request-ID or polling step.

```text
wget https://example.com/
wget https://example.com/page ./page.html
curl https://example.com/
```

`wget` saves the UTF-8 response to a filename derived from the URL. When the response has `Content-Type: text/html`, the automatic filename ends in `.html` (unless it already ends in `.html` or `.htm`); a URL with no filename or a trailing slash becomes `index.html` for an HTML response. For other response types, the URL path leaf is used, or `index` if the path has no filename. An explicitly supplied destination is used as typed. The computer needs a filesystem.

`curl` prints the complete response body in the terminal, subject to the 1 MiB response limit. Output is paced at up to 16 KiB or 64 terminal lines per server tick, so longer responses continue over subsequent ticks instead of being truncated. Very long individual lines may be split into terminal-sized chunks. Both commands run as normal foreground terminal jobs; Ctrl+C interrupts the active request and returns the prompt.

### Σ / Σ# support

This API-23-compatible release does not add `JNet.Http.*` calls to Σ or Σ#. The released J's Computers API 23 has no public add-on extension point for registering new Sigma world calls; that capability was added to the upstream development tree as API 24, which is not part of the released `0.6.9a` mod. JNet can add Sigma calls once the upstream maintainer ships a compatible extension API.

## Security and limits

Requests are made by the dedicated/integrated server process. J's Net is designed not to connect to the server's loopback or hosting services: it rejects loopback, private, link-local, multicast, reserved/documentation, metadata, and non-global IPv6 addresses; validates every DNS answer and connects directly to a validated numeric address to resist DNS rebinding; allows only HTTP on port 80 and HTTPS on port 443; performs TLS hostname verification; and refuses redirects. DNS uses the host OS resolver. Responses are limited to 1 MiB, headers and trailers to 16 KiB, response reading to 20 seconds, connect attempts to 5 seconds per address, and idle socket reads to 15 seconds. There are at most four active requests per machine and four HTTP worker threads total. Only GET is currently implemented; compressed response encodings are refused.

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
./gradlew test
./gradlew runClient
./gradlew runServer
```

`build` runs the unit tests; use `test` to run them without packaging the mod. The GitHub Actions workflow checks out J's Tech Series `v0.6.9a` and publishes the required development artifacts to Maven Local before building this add-on. The add-on resolves the J's Core Gradle plugin and J's Computers development artifact from Maven Local. The built mod metadata requires both `jscore` and `jsc` at the matching upstream version; neither is bundled into J's Net.

## Mapping names

This project uses Parchment mappings for Minecraft `1.21.1`. Mojang mapping names are subject to their license; see the [Mojang mapping license](https://github.com/NeoForged/NeoForm/blob/main/Mojang.md).

## Resources

- [NeoForge documentation](https://docs.neoforged.net/)
- [J's Tech Series](https://github.com/jvpts11/js-tech-series)
