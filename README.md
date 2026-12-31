# J's Net

J's Net is an add-on for J's Computers in J's Tech Series. It provides outbound HTTP(S) requests and Pastebin transfer/run commands from in-game computers through ordinary foreground terminal commands.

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

## Pastebin commands

Pastebin commands require an in-game network with a reachable Mainframe and a computer with a file system. Public and unlisted raw downloads require no API key; uploads require a Pastebin Developer API key configured on the server.

```text
pastebin get AbCd1234 [filename] [-f]
pastebin put main.sgs [--private|--public] [--name "Paste title"]
pastebin push main.sgs --name "Paste title"
pastebin run AbCd1234 [program arguments...] [--save]
```

`get` downloads `https://pastebin.com/raw/<code>` and saves it under the requested safe filename, or under the code when no filename is supplied. It refuses to replace an existing file unless `-f` is used. Filenames are restricted to safe leaf names; path separators and traversal are rejected. When both the developer and user keys are configured, `get` and `run` instead use Pastebin's documented authenticated `api_raw.php` POST API, allowing retrieval of private pastes available to that account. Without both keys, `get` and `run` work for public and unlisted pastes.

`put` and its `push` subcommand alias read a local text file and POST it to Pastebin's official API. The syntax format is `text`; visibility defaults to unlisted (`api_paste_private=1`), while `--public` and `--private` select public (`0`) and private (`2`). Private pastes require a configured user key. On success, the command prints the eight-character paste code and full URL.

`run` downloads a paste and starts it using the computer's ordinary Sigma# runtime, passing remaining arguments to the program. It is disabled by default. When enabled, the command prints a warning, but does not prompt for interactive confirmation. The API-23 runtime can start Sigma# programs only from a file path, so J's Net writes the downloaded source to a unique scratch file, starts the program, and removes the file immediately after the runtime has loaded it. `--save` instead keeps it as `<code>.sgs` and refuses to overwrite an existing file. The remote program receives the same permissions as any other Sigma# program on that machine; only run code you trust.

The server config is `serverconfig/jnet-server.toml` (or the corresponding server config directory in a dedicated server world):

```toml
[pastebin]
  apiDevKey = ""          # Required for put/push; keep private
  apiUserKey = ""         # Optional; required for --private and authenticated private-paste reads
  enableRemoteRun = false # Set true only if you accept the risk of remote code execution
  allowedDomains = "pastebin.com"
```

The allow-list is exact-host matching, and the command only constructs URLs for `pastebin.com`; removing that domain disables Pastebin operations. There is no separate 512 KiB Pastebin content cap: reads are bounded by the HTTP service's 1 MiB response limit, and URL-encoded POST bodies are bounded by its 2 MiB request limit. Pastebin may also enforce its own service/account limits. Requests use 5-second connect, 15-second idle-read, and 20-second total-response timeouts, refuse redirects, and are rate-limited to one request per computer every five seconds. HTTP errors such as 404, 429, invalid developer keys, and invalid user keys are reported in the terminal; authenticated API error bodies are not saved or executed as source. Credentials are sent only in the API request body and are never logged by J's Net. The server config file itself contains secrets in plaintext and should be protected accordingly.

The Sigma# runtime schedules remote programs as it does other programs; J's Net adds no independent wall-clock kill timeout after a program has started. API 23's public command interface also has no hook for subcommand/argument tab completion, so only the registered `pastebin` command name participates in normal command completion.

### Σ / Σ# support

This API-23-compatible release does not add `JNet.Http.*` or `pastebin.*` calls to Σ or Σ#. The released J's Computers API 23 has no public add-on extension point for registering new Sigma world calls. The terminal commands above are available; Sigma# script functions (`pastebin.get`, `pastebin.push`, and `pastebin.run`) are deferred until the upstream ships a compatible released extension API.

## Security and limits

Requests are made by the dedicated/integrated server process. J's Net is designed not to connect to the server's loopback or hosting services: it rejects loopback, private, link-local, multicast, reserved/documentation, metadata, and non-global IPv6 addresses; validates every DNS answer and connects directly to a validated numeric address to resist DNS rebinding; allows only HTTP on port 80 and HTTPS on port 443; performs TLS hostname verification; and refuses redirects. DNS uses the host OS resolver. Responses are limited to 1 MiB, URL-encoded request bodies to 2 MiB, and headers and trailers to 16 KiB; response reading is bounded to 20 seconds, connect attempts to 5 seconds per address, and idle socket reads to 15 seconds. There are at most four active requests per machine and four HTTP worker threads total. The existing wget/curl commands use GET; Pastebin uses GET for raw reads and a restricted URL-encoded POST to the allow-listed API host. Compressed response encodings are refused.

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
