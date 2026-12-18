# UCUCraft Auth

Logins for the Sundered Sea. On their first join every player registers a password and links a Telegram account. After that, each player picks how they log in:

| Mode | On every join |
|---|---|
| `password` | type `/login <password>` |
| `telegram` | press **Approve** on the message the bot sends to their Telegram |
| `ip` | from a trusted IP they join straight in; any other IP gets an Approve message in Telegram, with **Approve and trust this IP** |

The server decides which modes are on offer (`login.modes`) and the mode of new accounts (`login.default-mode`, `telegram` by default). To force one mode on everybody, leave only that one in the list. Accounts whose mode is taken away use the default mode.

Until a player logs in they wait at spawn with an empty inventory, and they can't move, chat, run other commands, interact or be hurt. The inventory and position are written to `limbo/<uuid>.yml` before anything changes and come back on login, so someone who joins with another player's name sees neither their items nor where their base is. Passwords are stored as PBKDF2-SHA256 hashes, and `/login`, `/register` and `/auth password` lines are kept out of the console log.

Works in offline mode (on its own or behind a proxy) and in online mode, where it adds a second factor. In offline mode it also refuses a second connection with the name of a player who is already on, so nobody can kick someone by typing their name. It refuses the same name in different letter case too.

## Setting up Telegram

1. Create a bot with [@BotFather](https://t.me/BotFather) and put its token in `telegram.bot-token`.
2. Give this plugin a bot of its own. Telegram lets only one program read a bot's messages, so a token shared with UcucraftTickets breaks both.
3. `/auth reload`. The console says `Telegram bot @name is connected.`

With no token, Telegram is off: nobody is asked to link, `telegram` mode is unavailable, and accounts already in it log in by password.

## Playing

- **First join.** `/register <password> <password>`, then link Telegram. The chat shows a code and a link that opens the bot with the code filled in. Sending the code (or `/start <code>`) to the bot links the account and lets the player in.
- **Telegram approval.** The bot's message names the account, the server and the IP. **Deny** kicks the player.
- **Forgot the password.** At the login prompt, `/auth forgot` sends an approval to the linked Telegram instead.
- **Sessions.** Rejoining from the same IP within `login.session-minutes` (10) skips the login in `password` and `telegram` modes. `/auth logout` ends the session.
- **Not me.** After a password login the bot messages the player's Telegram with a **Not me** button. Pressing it kicks whoever is on, ends the session and switches the account to Telegram approval.
- **Telegram down.** With `telegram.password-fallback` on (the default), the password works while the bot can't be reached. When it is off, players whose mode needs Telegram are kicked until it is back.
- **The bot.** Besides link codes it answers any message with the accounts linked to that Telegram and how each logs in. It works in private chats only.

## Commands

| Command | Permission | What it does |
|---|---|---|
| `/auth`, `/auth help` | | the commands; before login only the login ones |
| `/register <password> <password>` (`/reg`, `/auth register`) | | create your account on the first join |
| `/login <password>` (`/l`, `/auth login`) | | log in |
| `/auth forgot` | | at the login prompt: log in by Telegram approval instead |
| `/auth link` | | show the Telegram link code (again) |
| `/auth mode [password\|telegram\|ip]` | `ucucraft.auth.use` | show or change how you log in |
| `/auth ip [list\|add\|remove <ip>]` | `ucucraft.auth.use` | your trusted IPs; `add` adds the current one |
| `/auth password <new> <new>` | `ucucraft.auth.use` | change your password |
| `/auth logout` | `ucucraft.auth.use` | leave and end your session |
| `/auth info <player>` | `ucucraft.auth.admin.info` | mode, Telegram, trusted IPs, registration and last login |
| `/auth setmode <player> <mode>` | `ucucraft.auth.admin.setmode` | change a player's mode |
| `/auth unlink <player>` | `ucucraft.auth.admin.unlink` | remove a player's Telegram link, for a lost phone; they link again on the next join |
| `/auth unregister <player>` | `ucucraft.auth.admin.unregister` | delete an account and kick the player |
| `/auth reload` | `ucucraft.auth.admin.reload` | reload config and language; restarts the bot if the token changed |

## Permissions

| Permission | Default | What it allows |
|---|---|---|
| `ucucraft.auth.use` | everyone | `/auth mode`, `ip`, `password` and `logout` after logging in |
| `ucucraft.auth.admin` | op | every admin node below |
| `ucucraft.auth.admin.info` | op | `/auth info` |
| `ucucraft.auth.admin.setmode` | op | `/auth setmode` |
| `ucucraft.auth.admin.unlink` | op | `/auth unlink` |
| `ucucraft.auth.admin.unregister` | op | `/auth unregister` |
| `ucucraft.auth.admin.reload` | op | `/auth reload` |

Logging in, registering, `/auth forgot` and `/auth link` need no permission, so a permission setup can never lock players out. There is no bypass permission.

## Messages

- Prefix `[Auth]` in Telegram blue `#2aabee`. Text in `lang/en.yml` and `lang/uk.yml`.
- Chat: login prompts (repeated every 20 seconds while waiting), command replies.
- Action bar: the countdown to log in, marked under the shared action bar rule.
- Kick screens for timeouts, wrong passwords, denials and refused joins.
- The `tg.*` keys and `modes.*` are what the bot sends in Telegram: plain text, no MiniMessage.
- Exception to the conventions: `/login` and `/register` are second root commands for the most frequent player action, as `/auth login` and `/auth register` are.

## API

Other plugins can read the Telegram links through the Bukkit services manager: `Bukkit.getServicesManager().load(net.ucucraft.auth.api.AuthApi.class)`.
- `accountsOf(telegramUserId)` returns the linked Minecraft accounts.
- `telegramOf(uuid)` returns a player's Telegram user id.

Both are read-only and safe from any thread. A Telegram user id is the same for every bot, which is how UcucraftTickets' bot recognises linked players.

## Files

- `accounts.json`: every account (name, password hash, mode, Telegram chat id, trusted IPs, registration and last login). If it can't be read, every join is refused and the file is never overwritten until it is fixed.
- `limbo/<uuid>.yml`: the inventory and position of a player who hasn't logged in yet.

## Building

`sh gradlew build` (Java 25). Tests cover the login decision for every mode, password hashing, the log filter, link codes and that both language files have every key the code uses.
