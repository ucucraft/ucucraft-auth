# Test protocol

Use a scratch Paper 26.4 server in offline mode with its own port and a fresh world. For Telegram, use a test bot of your own, or point `telegram.api-url` at a fake Bot API.

1. **Register and link.** Join as a new name. You stand at spawn with an empty inventory and can't move, chat or run `/spawn`. `/register short short` is refused. `/register longpassword longpassword` shows a code and a link. Send the code to the bot: the bot confirms and you are in.
2. **Telegram approval.** Rejoin (with `session-minutes: 0`). The bot sends Approve/Deny. **Approve** lets you in. Rejoin and press **Deny**: you are kicked.
3. **Password mode.** `/auth mode password`, rejoin. A wrong password says how many tries are left, and the last one kicks you and messages Telegram. The right one lets you in and the bot sends **Not me**. Pressing it kicks you and the account is back in Telegram mode.
4. **IP mode.** `/auth mode ip` trusts the current IP: rejoining goes straight in. `/auth ip remove`, rejoin: the bot asks, and **Approve and trust this IP** adds it back (`/auth ip`).
5. **Forgot.** In password mode, at the prompt `/auth forgot` sends an approval to Telegram.
6. **Limbo.** Carry items and stand away from spawn, then rejoin. While waiting, the inventory is empty and you are at spawn. After login the items and the position are back. Quit while waiting, then join and log in: still all back.
7. **Sessions.** Set `session-minutes: 10` and `/auth reload`. Quit and rejoin from the same IP: you're in without logging in. `/auth logout` ends the session.
8. **Offline-mode name checks.** While you're on, a second client with your name is refused. A name that differs only in letter case is refused.
9. **Telegram down.** Stop the bot (wrong `api-url`). With `password-fallback: true`, Telegram-mode accounts get the password prompt; with `false` they are kicked.
10. **Log.** `logs/latest.log` has no `issued server command: /login`, `/register` or `/auth password` lines.
11. **Admin.** `/auth info`, `setmode`, `unlink` (the player links again on the next join) and `unregister` (kicks, then they register again).
