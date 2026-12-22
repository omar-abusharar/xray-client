# Xray Client

VPN clients for a self-hosted [Xray](https://github.com/XTLS/Xray-core) server
using VLESS + REALITY.

| Client | What it is | Status |
|---|---|---|
| [Android](android) | Kotlin app using `VpnService` and libv2ray | [Download 1.8](https://github.com/omar-abusharar/xray-client/releases/tag/android-1.8) |
| [Windows](windows) | Full-tunnel launcher script around `xray.exe` | In use |
| iOS | iPhone app | I am working on it |

You need your own Xray server. No server or credentials are included.

## Android

I made the Android app myself and went through a lot of versions. The latest is 1.8.
The source here is version 1.1; the source for the later versions is not in this repo.

It is a light app: under 1,000 lines of Kotlin on top of Xray-core. I also cut the APK
from 62 MB in version 1.1 to 15 MB in version 1.6.

### Install

Download `XrayClient-1.8.apk` from the
[1.8 release](https://github.com/omar-abusharar/xray-client/releases/tag/android-1.8) and
open it on your phone. Android will ask you to allow installs from that source. It needs
Android 8.0 or newer on a 64-bit ARM phone.

This download has my private server details removed and is signed with its own key. If you
have a copy of the app from somewhere else, uninstall it first.

### Use your own server

1. Press and hold **Add server**.
2. Paste your own `vless://` link and tap **Add**.
3. Tap **Connect**.

The link must be VLESS + REALITY over TCP. No login is built in.

A normal tap on **Add server** asks for a one-time access code instead. Codes do not work
in this download, because they need a code service. To use them, build the app with your
own service, see step 2 below.

### How it works

```mermaid
flowchart TD
    A[Paste a vless:// link] --> B[Server profile saved on the phone]
    B --> C[VpnService opens the TUN interface]
    C --> D[libv2ray starts Xray-core with the TUN file descriptor]
    D --> E[Xray-core reads the phone's traffic]
    E -->|private addresses| F[Local network, direct]
    E -->|everything else| G[Your server, over VLESS + REALITY]
```

The app is written from scratch in Kotlin. It is not a fork of v2rayNG. The code is six
files:

| File | Job |
|---|---|
| `MainActivity.kt` | The one screen: pick, add or delete a server, connect, disconnect |
| `VlessUri.kt` | Reads `vless://` links and rejects the ones the app cannot use |
| `ProfileStore.kt` | Saves servers in the app's private storage |
| `Provisioning.kt` | Swaps an access code for a link over HTTPS |
| `XrayConfig.kt` | Builds the Xray JSON config |
| `XrayVpnService.kt` | Runs the tunnel and its notification |

### Design choices

- **No tun2socks.** Xray-core reads the TUN device itself, so there is no second program
  between Android and the core.
- **A prebuilt core.** AndroidLibXrayLite publishes a ready `.aar`, so building the app does
  not need Go, gomobile or the NDK. The official `libXray` wrapper would have to be built
  locally.
- **The app is excluded from its own tunnel.** Otherwise Xray's connection to the server
  would loop back into the VPN.
- **Foreground service.** Android can kill a background app and the tunnel with it. The
  ongoing notification keeps the tunnel up and has a **Disconnect** button.
- **MTU 1400, not 1500.** With a value too high for the network path, the handshake works
  but large downloads stall.
- **The screen shows the server in use.** While connected, it shows the server the tunnel
  started with, not whichever one was picked last.
- **Local network stays direct.** Private addresses skip the tunnel, so printers and
  routers at home keep working.

### Build version 1.1

1. Download `libv2ray.aar` from
   [AndroidLibXrayLite v26.7.19](https://github.com/2dust/AndroidLibXrayLite/releases/tag/v26.7.19)
   and put it in `android/app/libs/`. Its SHA-256 is
   `0242df3843d59bb9aa68ddd52cb2ca443871a24b1f2bee4d5a346e74d5e4ee5d`.
2. To use access codes, set `BASE_URL` in `Provisioning.kt` to your own service. The
   service itself is not part of this repo. It must answer `POST /redeem` with
   `{"code": "..."}` by returning `{"link": "vless://..."}`.
3. Open `android/` in Android Studio and build.

For a signed release, copy `keystore.properties.example` to `keystore.properties` and
fill it in. Git ignores it and the keystore.

### Limits of the 1.1 source

- VLESS + REALITY over TCP only. The `flow` setting (XTLS Vision) is not supported.
- IPv4 only.
- No automatic reconnect when the phone switches between Wi-Fi and mobile data.
- No split tunnelling: you cannot choose which apps use the VPN.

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

The tunnel itself is [Xray-core](https://github.com/XTLS/Xray-core) (MPL-2.0), used on
Android through [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) (LGPL-3.0)
and on Windows with Wintun. Claude helped prepare this repo and replaced private server details in the code.
