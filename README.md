# Xray Client

A VPN client for a self-hosted [Xray](https://github.com/XTLS/Xray-core) server
using VLESS + REALITY.

| Client | What it is | Status |
|---|---|---|
| [Windows](windows) | Full-tunnel launcher script around `xray.exe` | In use |
| iOS | iPhone app | I am working on it |

There is also an Android app (Kotlin). Its source is not in this repo yet.

You need your own Xray server. No server or credentials are included.

## Windows setup

1. Download the Windows build of [Xray-core](https://github.com/XTLS/Xray-core/releases)
   and unzip it into `windows/xray/`, so that `xray.exe` and `wintun.dll` are both there.
2. Copy `windows/config.example.json` to `windows/config.json`. Fill in your server
   address, client UUID, REALITY public key, short ID and server name. If your server's
   client uses a flow, add `"flow"` next to `"id"`.
3. Double-click `windows/Start VPN.cmd` and accept the administrator prompt.
4. Stop with **Ctrl+C**, not by closing the window. Ctrl+C removes the route and the
   DNS rule that the script added.

`config.json` holds your credentials. Git ignores it; keep it that way.

### What the launcher does

- Pins a host route to the VPN server, so Xray's own connection does not loop back
  into the tunnel.
- Sends Windows DNS lookups to `8.8.8.8` and `8.8.4.4` through the tunnel while it is up.
- Looks up the server address on every start, so a dynamic-DNS name works.

## Credits

The tunnel itself is Xray-core (MPL-2.0) with Wintun. Claude helped prepare this repo and edited the Windows launcher for it.
