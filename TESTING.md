# Testing and known bugs

This file feeds the repo's GitHub issues. Each `###` entry under **Known bugs** becomes a Bug issue, and each one under **To test** a Testing issue. After adding entries, run `python3 scripts/sync_issues.py <path to this checkout>` from [ucucraft/.github](https://github.com/ucucraft/.github). It opens the missing issues and writes their numbers after the headings. When an issue is closed, remove its entry.

## Known bugs

### Headless test bot is kicked for invalid move packets through ViaVersion · #1

A mineflayer 26.1 bot joining a Paper 26.4 server through ViaVersion and ViaBackwards 5.13.2 is kicked with "Invalid move player packet" as soon as it sends movement. This happens with no UCUCraft plugin installed, so it is a test tooling problem, not an Auth bug. Automated runs drop the bot's movement packets (see CLAUDE.md), which means walking while waiting to log in has never been exercised automatically.

- Reproduce: scratch server with only ViaVersion and ViaBackwards, join with mineflayer `version: '26.1'`, let physics run.
- Fix by finding a client library that speaks 26.4, or a Via setting that converts the 26.1 movement packet correctly.

### A hung game server disconnects players instead of sending them to the lobby · #9

Seen on 2026-12-19 with the Velocity proxy and the built-in lobby: the game server's main thread hung (a Countries self-test loop, since fixed) and Velocity dropped both players with "Your connection to game encountered a problem" (`read timed out`) instead of moving them to the lobby. A normal stop sends them to the lobby and back as designed. A crash or watchdog kill probably behaves like the hang.

- Look at whether Velocity fires `KickedFromServerEvent` for a read timeout. If it does, Router should treat it like a restart and send the player to the lobby; if not, catch the disconnect another way.
- Test by freezing the game server (for example `kill -STOP` on its Java process) with two players on.

## To test

### Full login flow with a real 26.4 client and a real Telegram bot · #2

**Kind:** Needs testing · **Environment:** scratch Paper 26.4 server, real 26.4 client, a test bot from @BotFather

Every check so far used a headless 26.1 client through ViaVersion and a fake Bot API. Run [TEST_PROTOCOL.md](TEST_PROTOCOL.md) steps 1 to 5 with the real client and real Telegram:

- [ ] Register, get a code, send it to the bot, get in
- [ ] Telegram approval: Approve lets you in, Deny kicks you
- [ ] Password mode: wrong tries, the last one kicks and messages Telegram; the right one sends **Not me**, which kicks and switches back to Telegram mode
- [ ] IP mode: trusted IP goes straight in; after `/auth ip remove`, **Approve and trust this IP** adds it back
- [ ] `/auth forgot` sends an approval
- [ ] The `t.me` link opens the bot with the code already filled in

### Waiting players can't walk, interact or get hurt · #3

**Kind:** Needs testing · **Environment:** real 26.4 client (headless bots can't move, see the known bug)

- [ ] Walking, jumping, flying with an elytra and riding are blocked until login
- [ ] Breaking and placing blocks, opening containers, dropping and picking up items are refused
- [ ] Chat and every command except `/login`, `/register` and `/auth` are refused
- [ ] Mobs and other players can't damage a waiting player
- [ ] The action bar countdown and the timeout kick work

### Limbo inventory and position survive a server crash · #4

**Kind:** Needs testing · **Environment:** scratch server

- [ ] Join carrying items, away from spawn, and kill the server process (`kill -9`) while waiting to log in
- [ ] Restart, join, log in: inventory, armour, XP and position come back from `limbo/<uuid>.yml`
- [ ] The file is deleted after a successful restore

### Rollout on a copy of the live server · #5

**Kind:** Needs testing · **Environment:** a copy of the live server's plugins and player data, never the live server

- [ ] Existing players are asked to register on their first join and keep their inventory and position
- [ ] Operators and the console still have every admin command
- [ ] Other plugins that act on join (Countries, Weather, Mobs pack prompt, Tickets) don't act on a player who hasn't logged in yet, or do so harmlessly
- [ ] The resource pack prompts and Auth's freeze don't fight

### Many players joining at once · #6

**Kind:** Needs testing · **Environment:** scratch server, 10 or more clients or bots

Password hashing runs off the main thread (PBKDF2, 600,000 iterations).

- [ ] Ten players registering or logging in within a few seconds don't drop the server's TPS
- [ ] `accounts.json` stays valid after many writes in a row and after a crash mid-write

### Ukrainian messages in game and in Telegram · #7

**Kind:** Needs testing

- [ ] With `language: uk`, read every prompt, error, kick message and bot message for wording and length
- [ ] Telegram buttons fit on a phone screen

### The Velocity lobby with real players, a real bot and the live packs · #8

**Kind:** Needs testing · **Environment:** Velocity 4.4.1 + PicoLimbo 1.16.1 + the game server on one machine, real 26.4 clients, a test bot

Checked so far on a Mac with two vanilla 26.4 clients, a scratch game server, Items and Weather packs and no Telegram: the built-in lobby (both players see each other, chat after logging in, chat before it blocked), a party formed with `/party invite` and Accept, `/lobby launch` sending both in to one random jungle spot a few blocks apart with it as their forced respawn point, a whitelist refusal disconnecting instead of retrying, and with PicoLimbo before that: registering and logging in in the limbo, `/server game` refused before login, both packs loaded in the limbo and kept on the game server with no second reload, the game server's stop sending the player back to the limbo and returning them by themselves a second after it was up, a pack changed during the restart loading in the limbo before the return, and the proxy keeping sessions over its own restart. Still to check:

- [ ] Telegram approval and linking from the limbo, and a linked account rejoining after a proxy restart without logging in
- [ ] Declining the packs shows how to enable them and disconnects; a failed download says so
- [ ] Several players at a restart come back a few at a time, in order
- [ ] A crash (kill the game server's process) sends players to the limbo like a stop does
- [ ] `/kick` and bans on the game server disconnect instead of sending to the limbo
- [ ] Simple Voice Chat works behind the proxy (it needs its own proxy setup)
- [ ] BetterModel's and Countries' packs added to `proxy.packs.list` and their own sending turned off
- [ ] UcucraftTickets still names linked players with the game server's auth in backend mode
- [ ] The built-in lobby with many players: chat, the tab list, spawns spread out, falling in the sea brings them back
- [ ] A player outside any party after `/lobby launch` gets a spot of their own, away from the party spots
- [ ] The launch with dozens of players: spots are found quickly enough and nobody waits long in the configuration screen
- [ ] A lobby world copied from a real build (`lobby-world/region/`)
- [ ] The lobby built for 26.4.1 against a 26.4.1 client and game server (only the 26.4 build was tried)
- [ ] Paper on its own (no proxy) still registers, logs in, hides the inventory and gives it back: since the login code moved into AuthCore only the unit tests have run there

### The End hub with a real client

**Kind:** Needs testing · **Environment:** real 26.4 client on the lobby (headless bots can't move or aim)

- [ ] The End sky shows, and the plaza, signs and crystals look right
- [ ] A wind charge at the feet lifts about as high as in vanilla, standing, jumping and falling
- [ ] The spear lunges about as far as in vanilla
- [ ] Both courses can be finished; checkpoints, falls, times and records work
- [ ] The resource pack prompt stays up after a quick rejoin, and comes back when it was lost
