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

## Lobby on a Velocity proxy

The same jar also runs on a [Velocity](https://papermc.io/software/velocity) proxy, the only address players connect to. Every player first lands in the lobby, a snowy island that the plugin runs inside Velocity itself ([Minestom](https://minestom.net), no second server). Players there see each other, walk about and chat once they've logged in. They log in exactly as above, and stay until they right-click the compass: that loads the server's resource packs and takes them to the game server (`proxy.lobby.compass: false` sends them on by themselves). When the game server restarts or crashes, its players go back to the limbo with "The server is restarting", and once it is up they are sent back by themselves, a few every two seconds. They don't log in again and their resources don't reload. If a pack changed with the restart, the new one loads in the limbo before they go back, so the reload never happens in the middle of the game.

Setting it up:

1. **Velocity** (4.4.1 or newer, Java 25, about 1 GB of memory): put this jar in its `plugins/` and turn on `proxy.lobby.enabled`. In `velocity.toml` set `online-mode = false` (as the game server is now), `force-key-authentication = false`, `player-info-forwarding-mode = "MODERN"`, and the servers:
   ```toml
   [servers]
   limbo = "127.0.0.1:30066"
   game = "127.0.0.1:25566"
   try = ["limbo"]
   ```
2. **The lobby** listens on `proxy.lobby.host` and `port` (127.0.0.1:30066, the `limbo` entry above) and reads Velocity's `forwarding.secret`. It speaks exactly one Minecraft version, which must be the game server's: the jar is built for 26.4.1, and `sh gradlew build -PminestomVersion=2026.12.14a-26.4` builds it for 26.4 (versions are listed under `net.minestom:minestom` on Maven Central). To use a built world instead of the hub (it gets the items but no parkour), copy a vanilla world's `region/` folder to `plugins/ucucraft-auth/lobby-world/region/` and set `proxy.lobby.spawn-*`. With `proxy.lobby.enabled` off, any limbo server can stand at that address instead, such as [PicoLimbo](https://modrinth.com/plugin/picolimbo-java-wrapper) (it accepts every version, but players can't see each other there).
3. **The game server**: bind it to localhost (`server-ip=127.0.0.1` and its own port in `server.properties`), so only the proxy reaches it. In `config/paper-global.yml` under `proxies.velocity` set `enabled: true`, `online-mode: false` and the same `secret`. Keep this jar there with `backend.enabled: true` and `backend.accounts-file` pointing at the proxy's `plugins/ucucraft-auth/accounts.json`: the game server then holds nobody and only reads the accounts for UcucraftTickets. `/auth` typed on the game server is answered by the proxy.
4. **Resource packs**: list each pack under `proxy.packs.list` in the proxy's `plugins/ucucraft-auth/config.yml`. `fetch` is the game server's own pack host, where the proxy reads the pack to learn its hash; `url` is where players download it, with `{sha1}` for the hash:
   ```yaml
   proxy:
     packs:
       list:
         - name: items
           fetch: "http://127.0.0.1:8101/pack.zip"
           url: "http://play.example.com:8101/{sha1}.zip"
         - name: weather
           fetch: "http://127.0.0.1:8102/pack.zip"
           url: "http://play.example.com:8102/{sha1}.zip"
   ```
   Then turn off the game server's own sending: `resource-pack.send-on-join: false` in UcucraftItems and UcucraftWeather (Weather also `assume-loaded: true`), and the same for any other plugin that sends a pack. A pack missing from the list loads after the player has joined, as a second loading screen. Mobs has no such switch: list its `model-pack` with the same file, and Velocity skips the copy the game server sends. With `proxy.packs.required` (on by default) the download prompt says why the packs are needed. A player who declines is disconnected with Minecraft's own text, which a server can't change; one whose download fails is told to join again.

   With `proxy.packs.host.enabled: true` the proxy serves the packs itself, from its own Minecraft port (it tells a web request from a player by the first bytes), so no extra port has to be open and the packs still load while every game server is down. `url` is then left out, and `fetch` may list several addresses, tried in order. The proxy keeps each pack in memory and in `plugins/ucucraft-auth/packs/`, reads that copy at startup, and keeps the copy when no address answers. Players download from the address they joined with, or from `proxy.packs.host.address` (`host:port`). Switching hosting on or off needs a proxy restart; `/auth reload` applies the rest:
   ```yaml
   proxy:
     packs:
       host:
         enabled: true
       list:
         - name: items
           fetch: ["http://main.example.com:25685/pack.zip", "http://test.example.com:8101/pack.zip"]
   ```
   **Tickets on a game server with no open port.** With `telegram.forward.pickup: true` (and `forward.secret`), the proxy keeps the bot's updates that aren't about logins until UcucraftTickets fetches them from the proxy's own port, every two seconds, with `telegram.updates.mode: pickup` and `relay.url: "http://<proxy>:<port>/relay/telegram"`. The game server's copy of this plugin fetches the accounts' Telegram links the same way (`backend.links.url: ".../relay/links"`, same secret), so Tickets knows who is writing. Requests are signed with the secret and answers sealed with it (AES-GCM), so plain HTTP is enough; the two clocks must agree within two minutes. While Tickets hasn't fetched for 20 seconds, players get the "tickets are unavailable" answer. Switching pickup on needs a proxy restart.
5. **Restarts**: kicks from the game server whose text or translation key contains one of `proxy.restart-kick-messages` count as a restart. Paper's stop sends `multiplayer.disconnect.server_shutdown`, which is in the list. Any other kick, such as a ban, disconnects the player with its reason. A crash counts as a restart too. A hung server does as well: the game server's copy of this plugin sends a sign of life every two seconds through its players, and after `proxy.hung-seconds` (15) without one the proxy moves them to the lobby until the server answers again. This needs the same version of the jar on both sides; 0 turns it off.

### Several game servers

List them under `proxy.servers`, each with its name from `velocity.toml`, and the compass opens a menu to choose from instead of going straight to `proxy.game`:

```yaml
proxy:
  servers:
    - server: main
      title: "<#c77dff>Main"
      lore: ["<gray>The Sundered Sea"]
      icon: nether_star
      only: [SomePlayer]      # leave it out to let everybody in
    - server: game
      title: "<#9be8ff>Test server"
      icon: spyglass
```

`only` closes a server to everyone else: the menu shows it as closed, and neither a click nor `/server` gets through. Players return to the server they were on after a restart. One that refuses a player (its own whitelist, a ban, full) leaves them in the lobby with the reason, to pick another. All servers need the lobby's Minecraft version, the same forwarding secret, and the same plugin builds, because `proxy.packs.list` is shared. To change over while playing, use `/lobby` and the compass. `/auth reload` applies changes to the list.

With `proxy.auto-connect: main`, players go on to that server as soon as they have logged in and loaded the packs. Anyone it isn't open to stays in the lobby with the compass.

### Choosing where to start

With places under `proxy.starts.places`, the lobby shows a menu of them before a player's first visit to each game server, whether they got there by `auto-connect` or the compass. Closing it leaves them in the lobby, and the compass brings it back. The choice is kept in `starts.properties` and sent to the game server on the `ucucraft:start` channel, where [Utils](https://github.com/ucucraft/ucucraft-utils) (`spawn-choice`) puts the player at the place with that id. The ids must match Utils' own; a player who arrives without a choice gets the same menu there. Change `proxy.starts.season` and everyone is asked again: players who have started before can pick another place, or go back to where they were with the button under the places or by closing the menu. The game server moves a player at most once a season (needs Utils of the same date).

With `proxy.starts.map` on, the menu is a pixel map of the Sundered Sea and players click a region. Each place then lists its `slots` (0 to 44, rows of nine, the icon in the first), and `recommended: true` marks a place. The picture is in this jar and goes out as one more pack, so `proxy.packs.host` must be on. `tools/start_map.py` draws it from a Dynmap picture and prints the slots; run it again when the places move.

### Talking before logging in

Everyone in the lobby can chat, also players who have not logged in yet (`proxy.lobby.guest-chat`), so someone stuck at the login can ask for help. Their messages carry `[not logged in]`, since anybody can join with any name. A message that could hold a password (a long single word, letters mixed with digits, the login commands without their slash) is shown to nobody, and its sender is told why.

### Voice chat in the lobby

With `proxy.lobby.voice.enabled`, players who have the [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) mod (2.6.x, protocol 20) hear each other in the lobby too, without groups. The lobby speaks the mod's protocol itself, since the mod has no Minestom version. Players who haven't logged in yet can listen but are not heard. Open `proxy.lobby.voice.port` (24454) for **UDP** in the firewall. The game servers keep their own voice chat plugin, and each needs `voice_host` set to its own public address (with the port, if it isn't the one in `port`): left empty, the mod would look for it at the proxy. When the mod moves to a new protocol (2.7), the lobby logs it and those players have no voice in the lobby until this is updated.

### The built-in hub

The built-in lobby is a snowy island in the logo's colours under a dark blue sky with stars and falling snow: a plaza of black stone with a snowflake of lit glass, tall ice crystals in the void around it, and the UCUCraft logo itself, 124 blocks wide, ahead of the spawn (`HubLogo`, made from the item pack's `logo.png`). Everyone's health shows under their name, 20 when full. Everyone holds an unbreakable spear with Lunge III, wind charges that never run out (both push as in vanilla), and the compass. Players can rearrange these items, and the lobby remembers each player's layout until it restarts. Nobody takes damage outside the two arenas, and a fall leads back to the plaza.

- **Parkour** (east side): 44 sprint jumps up around the island. Using the spear or a wind charge ends the run.
- **Wind Run** (west side): wide gaps for the spear and high ledges for wind charges.

A run starts on leaving the first platform. The experience level counts the seconds, a fall goes back to the last checkpoint, and the ten best times of each course float over the plaza. Every player's best is kept in `parkour-times.properties` in the plugin folder.

- **Sword Arena** (the ice island in the logo's colours, south-east): step on the plate between the two ice pillars, or land on the island, to join. Everyone fights everyone with a Sharpness II diamond sword in Protection IV diamond armour, all Unbreaking III, by vanilla's rules: attack charge, critical hits, sweeps, sprint knockback, a moment of immunity after each hit, and a point of health back every four seconds. Pushing someone through a gap in the wall counts as a win, and so does their leaving within ten seconds of your hit. Whoever loses starts again at once, glowing and safe for two seconds or until they strike. A win heals, and the experience level shows wins in a row. The feather leads back to the plaza. The most wins are shown by the plate and kept in `parkour-times.properties` too.
- **Mace Arena** (its twin with a mace on the floor, south-west): the same armour and rules with a mace (Density III, Wind Burst I) and wind charges that never run out. A fall of more than 1.5 blocks turns a hit into a smash by vanilla's numbers, throws the attacker up again and pushes away everyone near the target. A critical smash from seven blocks takes about 15 of 20 health. Wind charges move only fighters of the same arena, and whoever they blow off the edge counts for the thrower. Falling never hurts. Landing outside the island counts as falling off, in both arenas.

### Opening a new world with parties

With `proxy.launch.wait` on, players who logged in stay in the lobby until an admin runs `/lobby launch`. Meanwhile they form parties:

- `/party invite <player>` starts a party or adds to yours; the invited player clicks **Accept** (`/party accept`).
- `/party` lists your party, `/party leave` leaves it, and the leader can `/party kick <player>`.
- Parties have no size limit. They close at the launch: after it, `/party` only shows who you started with.

At `/lobby launch` everyone is sent in, a few every two seconds. On the game server (backend mode, `backend.parties-file` pointing at the proxy's `parties.json`), each party gets one random safe spot on land, at least `backend.spawns.min-distance` blocks from the others. Its members start a few blocks around it, and it is their respawn point until they sleep in a bed. Everyone else, and anyone who joins later, starts at a random spot of their own. Players who played on the world before the launch keep their place. `/lobby status` shows the parties (`/lobby` alone, or `/hub`, takes any player back to the lobby), and `/lobby close` holds new players in the lobby again. Admins (`ucucraft.auth.admin.launch`, or `proxy.admins`) can go in before the launch.

Velocity has no permission defaults: everybody may use `/auth mode`, `ip`, `password` and `logout`, and the admin commands need a permissions plugin on the proxy (LuckPerms) or a name in `proxy.admins`. `/server game` is refused until the player has logged in and loaded the packs. Players who haven't logged in can't chat. When the game server refuses a player for good (whitelist, ban, full), they are disconnected with its reason instead of waiting. When the proxy itself restarts, players who were logged in get a session, so a linked account rejoins without logging in.

## Setting up Telegram

1. Create a bot with [@BotFather](https://t.me/BotFather) and put its token in `telegram.bot-token`.
2. Telegram lets only one program read a bot's messages, so don't give the token to another program that reads them. To share the bot with UcucraftTickets on the game server, fill in `telegram.forward`: every update that isn't about logins (link codes, `/accounts`, the Approve, Deny, Trust and Not me buttons) is POSTed to `url` with `secret` in `X-Relay-Secret`, one at a time and in order. Tickets runs with `telegram.updates.mode: relay` and the same token and secret ([its README](https://github.com/ucucraft/ucucraft-tickets#staff-in-telegram)). For a self-signed certificate at `url`, put its SHA-256 fingerprint in `certificate-sha256`. While `url` can't be reached, `/start` and `/help` get this plugin's help and anything else a note that tickets are unavailable.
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

- Prefix `[Auth]` in Telegram blue `#2aabee`. Text in `lang/en.yml` and `lang/uk.yml`, written to the plugin folder on first start. Keys missing from that file come from the bundled copy, so an edited file still gets new messages.
- On the proxy, the `proxy.*` keys: the restart and waiting messages, the action bar while waiting or loading packs, and the kick screens for declined or failed packs.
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
- `limbo/<uuid>.yml`: the inventory and position of a player who hasn't logged in yet (Paper on its own only).
- On the proxy all of it lives in `plugins/ucucraft-auth/` (Velocity names the folder after the plugin id), with `parties.json` (the parties and whether the world is open), `lobby-lib/` (the lobby's jars, unpacked from this one) and optionally `lobby-world/`.
- On the game server behind the proxy, `spawns.json`: the spot each party was given.

## Building

`sh gradlew build` (Java 25). One jar for both Paper and Velocity (`plugin.yml` and `velocity-plugin.json`). Tests cover the login decision for every mode, password hashing, the log filter, link codes and that both language files have every key the code uses.
