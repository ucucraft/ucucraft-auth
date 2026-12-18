# UCUCraft Auth agent guide

Paper plugin (Paper 26.4, Java 25): register and log in on joining, with a mandatory Telegram link and three login modes (password, Telegram approval, trusted IPs). No dependencies on other UCUCraft plugins.

- `Gate` decides what a joining player must do and is free of server types; `GateTest` covers every mode, sessions, outages and modes the server took away. Change the rules there first.
- `AuthPlugin` holds the flow: `Pending` players (stage REGISTER, PASSWORD, APPROVAL, LINK), link codes, approval requests, commands and the Telegram handlers. Every state change happens on the main thread; Telegram callbacks and password hashing hop back with `later()`.
- `Limbo` hides inventory and position before login and writes them to `limbo/<uuid>.yml` first. Never overwrite an existing limbo file: it holds the real state.
- `Guard` blocks everything but the login commands for pending players. `LogFilter` keeps password commands out of the log; a new command that takes a password must be added to its pattern and to `TextTest`.
- `telegram/` is a minimal Bot API client and long-poll loop. A bot token can be read by one program only, so it must not be shared with UcucraftTickets. `telegram.api-url` points it at a fake API for tests.
- `api/AuthApi` is the read-only service UcucraftTickets uses to name the player behind a Telegram user id. Changing it means changing Tickets' `identity/AuthIdentity` too.
- YAML 1.1 reads keys like `on`, `off`, `yes` and `no` as booleans, so don't use them as language keys.
- Automated in-game runs: a mineflayer 26.1 bot can join a 26.4 scratch server through ViaVersion + ViaBackwards 5.13.2, with `telegram.api-url` on a fake Bot API. The bot must not send movement packets (they arrive broken and get it kicked, with or without this plugin), so walking can't be tested that way; teleports and everything else can.
- Build and test with `sh gradlew build`. Test on a scratch Paper server with its own port, never on the running servers. TEST_PROTOCOL.md lists the in-game checks.

[Plugin conventions](https://github.com/ucucraft/ucucraft-map/blob/main/CONVENTIONS.md) · [Workspace map](https://github.com/ucucraft/ucucraft-map/blob/main/WORKSPACE_MAP.md)

- Known bugs and what is still to test live in [TESTING.md](TESTING.md), one GitHub issue per entry. Add an entry when you find a bug or leave something untested, then run `scripts/sync_issues.py` from ucucraft/.github to open its issue.
