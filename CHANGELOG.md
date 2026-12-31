# Changelog

## 0.1.3

- Added `pastebin get`, `put` (with the `push` alias), and `run` terminal subcommands.
- Added server config for Pastebin developer/user keys, an exact-host allow-list, and a disabled-by-default remote-execution toggle.
- Extended the asynchronous HTTP layer with bounded form POST support, while preserving DNS-pinned public-address validation and redirect refusal.
- Removed the separate 512 KiB Pastebin content cap; requests remain bounded by the shared HTTP limits of 1 MiB per response and 2 MiB per POST body.
- Added command parsing/security tests and loopback mock-server tests for GET, POST, status codes, and response-size limits.
- Documented the API 23 limitations: no add-on Sigma# world-call functions, no public argument-completion hook, and no add-on wall-clock limit after a Sigma# program starts.
