# mcauthd: a small Minecraft auth server (Java 8+, Windows and Linux)

Status: first version. Accounts, login, join / hasJoined and name lookups work in local
tests. NOT yet tried with a real Minecraft 26.4 client or server. Skins, capes,
chat signing, the web page and the console window are included.

## Run
Double-click `mcauthd.jar` (or `start.bat` / `./start.sh`) to open the console window.
`java -jar mcauthd.jar nogui` runs in a terminal; a machine with no display does this itself.
Type `help` for commands, then `adduser Steve a-long-password`.

`nogui` also works with the start scripts: `start.bat nogui`, `./start.sh nogui`.

On Linux, some desktops need "allow executing" set on the JAR before a double-click runs it.

### Port 80
The player site and the launcher address use port 80 by default, so no port is needed in the
address. Linux reserves ports below 1024; allow it once (and after each reboot, unless saved in
`/etc/sysctl.d/`):

    sudo sysctl net.ipv4.ip_unprivileged_port_start=80

On Windows, IIS or another web server may already hold port 80. To use another port, change both
`port` and `base-url`.

### Upgrading from mcauth
Put `mcauthd.jar` in the old folder. `mcauth.properties` is copied to `mcauthd.properties` on first
start (the old one is renamed to `mcauth.properties.old`). `data`, `minecraft_server` and `backups`
are used as they are. Your port is kept: to move to 80, set `port=80` and `base-url` without `:8080`,
then add the server in the launcher again.

## Web page
Open base-url in a browser to sign in, upload a skin or cape, or change your password.

## Administrator website
In the console: `adduser Boss a-long-password`, then `admin Boss`. Open http://127.0.0.1:25585.
It has its own port, so a firewall can treat it differently from the player side:

| Setting | Default | |
|---|---|---|
| `bind` / `port` | 0.0.0.0 / 80 | game, launcher and player web page |
| `admin-bind` / `admin-port` | 0.0.0.0 / 25585 | administrator website |

Both websites listen on every network card. The administrator website is plain HTTP, so on a
server reachable from the internet, allow only your own IP to port 25585 in the firewall, or set
`admin-bind=127.0.0.1` and tunnel to it (`ssh -L 25585:127.0.0.1:25585 you@server`).

## IPv4 and IPv6
`0.0.0.0` accepts both on a computer that has both (mcauthd prints what it checked at startup).
Skin and cape links contain one address, `base-url`, and every player gets the same link. Make
it a host name that has an IPv4 and an IPv6 address, for example `http://mypc` on a home
network or your own domain with A and AAAA records. A numeric address serves one kind only.
The Settings tab says what your current value offers.

## Starting the Minecraft server from mcauthd
Name the server download `minecraft_server.jar`, put it in the `minecraft_server` folder (created next to mcauthd on first start), then type `mc start` (or use the
Minecraft tab of the administrator website). mcauthd adds authlib-injector 1.2.8 by itself:

    java -Xmx2G -javaagent:authlib-injector.jar=http://127.0.0.1/authlib-injector -jar minecraft_server.jar nogui

On the first run Minecraft stops until you read and accept its EULA in `minecraft_server/eula.txt`. The Minecraft tab has buttons to edit that file and
`server.properties`.
Commands: `mc start`, `mc stop`, `mc restart`, `mc status`, `mc kill`, and `mc <command>` sends
a command to the server (`mc op Steve`). `stop` on its own stops mcauthd, and the Minecraft
server with it.

Settings are the `mc-` lines in `mcauthd.properties`: folder, jar, Java program (26.4 needs
Java 25), memory, options, your own authlib-injector (`mc-injector`) and `mc-autostart`.
The website shows them read only unless `mc-web-settings=true`, because whoever can change
them can run any program on the machine.

Keep `online-mode=true` in `server.properties`, or nobody is checked against mcauthd.
If you change mcauthd's port or bind address, restart the Minecraft server too.

With this method you do not need the `-Dminecraft.api...` flags below.

## Name shown in launchers
`server-name=mcauthd` (also on the Settings tab). A launcher that saved the old name may need the
server removed and added again.

## Links in the launcher
HMCL shows **Homepage** and **Register** in its login box. Both use `base-url` (Public address), so
that must be an address the player's computer can reach. Switches: `launcher-homepage-link` and
`launcher-register-link`. Register is left out when registration is closed and both kinds of invite
are off. Restart the launcher to pick up a change.

## Invitations
An invite link creates one account, even while registration is closed. Administrators make them
on the Invites tab or with `invite [minutes]` in the console (`admin-invites`, on by default).
Players can make their own on their account page when `user-invites=true` (off by default), up
to `user-invite-limit` unused ones at a time. Administrators choose how long each of theirs lasts
(in minutes, 0 = never); players' invites always last `user-invite-minutes` (10 by default). Turning a switch off also stops that group's unused
invites until you turn it on again. Set `base-url` to the address other people use.

## Default skin
Players who have not uploaded a skin get Steve, and removing your own skin brings it back.
Turn it off with `default-skin=false`, or point `default-skin-file` at your own 64x64 PNG.

## Restart, and changing skins from a launcher
`restart` re-reads `mcauthd.properties` and reopens the websites without closing mcauthd (the
Minecraft server keeps running). Launchers that support authlib-injector uploads, such as HMCL,
can change the skin from their account list; refresh the account there first.

## Editing settings and using the console on the website
The Server tab of the administrator website has the mcauthd console and a button to edit
`mcauthd.properties`. The same checks as on the Settings tab apply, and the `mc-` lines can
only be changed there if the file already has `mc-web-settings=true`.

## Logs
Everything shown in the console is saved to `logs/latest.log` next to `mcauthd.jar`, including the
Minecraft server's output. At each start the previous `latest.log` becomes `logs/YYYY-MM-DD-#.log.gz`
(the day it was last written; # counts up), holding `YYYY-MM-DD-#.log`, as on the vanilla server.
Nothing is deleted by mcauthd. `log-files=false` turns it off (at next start).

## Backups

Backups are **manual only**: nothing runs on a schedule, and mcauthd never deletes one by itself.
Use the **Backups** tab on the administrator website, or the console:

    backup                        all three parts
    backup world                  any of: accounts settings world
    backups                       list them
    restore <file> [parts] [nobackup]
    delbackup <file>

| Part | Holds |
|------|-------|
| accounts | logins, invites, skins, capes, signing key, discovery document |
| settings | `mcauthd.properties` |
| world | the world folder(s), `server.properties`, ops, whitelist, bans |

The server jar, plugins, mods, logs and a custom default-skin file are not included.

* Files go to `backups` next to mcauthd (`backup-dir` changes it; another drive is safest). They
  contain password hashes and the signing key, so keep them private.
* A world backup while the Minecraft server runs pauses its saving for the time it takes.
* Stop the Minecraft server before restoring a world.
* A restore first backs up what you have now, unless you untick that (`nobackup`).
* Restoring accounts signs everyone out and removes unused invites.
* On the website, restoring settings keeps the current `mc-` lines unless `mc-web-settings=true`,
  and downloading accounts or settings is off unless `backup-download=true`.

The **Open user site** button on the administrator website opens the player page in a new tab.

## Features
Each has its own switch in `mcauthd.properties`; restart after changing one:
`skins`, `capes`, `cape-upload`, `web-page`, `registration` (off by default),
`invite-code`, `chat-signing`, `skin-preview-3d`, `admin-page`.

Set `enforce-secure-profile=false` on the Minecraft server if you turn `chat-signing` off.

The first run also downloads Mojang's discovery document. If that fails (old Java
certificates, no internet), save it by hand as `data/discovery.json`; the URL is in
`mcauthd.properties`.

## Minecraft 26.4 server
Java 25. Put these before `-jar server.jar` (replace BASE with base-url):

    -Dminecraft.api.env=custom
    -Dminecraft.api.auth.host=BASE/auth
    -Dminecraft.api.account.host=BASE/account
    -Dminecraft.api.profiles.host=BASE/account
    -Dminecraft.api.session.host=BASE/session
    -Dminecraft.api.services.host=BASE/services
    -Dminecraft.api.discovery.host=BASE/discovery/minecraft/client

In server.properties: `online-mode=true`. `enforce-secure-profile=true` should work with
`chat-signing` on; use false if players are refused.

## Players
Use a launcher that supports authlib-injector accounts (Fjord Launcher or HMCL), with
server URL `BASE/authlib-injector`. If the game does not use your server, add the same
`-Dminecraft.api...` flags to that instance's Java arguments.

## Security
Over plain http, passwords cross the network unprotected. For anything beyond a test on
your own machine or LAN, put an HTTPS reverse proxy in front and set base-url to the
https address. Keep the `data` folder private (password hashes, tokens, signing key).

A custom auth server may conflict with Minecraft's license terms. Check them, and keep
it to players who own the game.

Gson 2.10 (lib/) is by Google, Apache License 2.0.

Page design adapted from minecrauth (Apache-2.0) with the Press Start 2P font (OFL); see `licenses/`.
