# Friends’ Hold’em / 好友德州

A private Texas Hold’em app for Android with authority-local accounts. Play on the same Wi‑Fi through TLS-protected local discovery and a 6-digit code, or join an online room through a secure WSS invitation.

一款使用“每台服务器独立账号”的 Android 德州扑克应用。既可在同一 Wi‑Fi 下通过 TLS 保护的自动发现和 6 位邀请码加入局域网牌桌，也可通过安全的 WSS 邀请加入公网房间。

> Entertainment chips only. There are no purchases, cash-out, exchange, rake, or real-money features.
>
> 仅使用娱乐筹码，不提供购买、提现、兑换、抽水或任何真钱功能。

## Current status

Current development release: **v0.7.3**. The repository includes:

- Kotlin + Jetpack Compose Android app for 2–9 players
- Pure Kotlin No-Limit Texas Hold’em rules, hand evaluation, main/side pots, and deterministic AI test player
- Host-authoritative LAN TCP and public WSS rooms with 6-digit invite codes
- Android NSD/mDNS discovery plus manual IP:port fallback
- Action countdowns, exact raises, pot shortcuts, sit-out/return, pause/save/recover, and automatic next hands
- Optional up-to-nine-player virtual tournament preset with timed blind levels, host-approved rebuys, standings, and placement shares
- Sequential action/deal/chip animations, table sounds, chat, and encrypted hand history/replay
- English and Simplified Chinese resources

Signed APKs and self-contained Linux server bundles are published under GitHub Releases.

## Build

Requirements: JDK 21 and Android SDK 36.

```bash
export JAVA_HOME="$HOME/.local/jdks/temurin21/jdk-21.0.13.1+2/Contents/Home"
export ANDROID_HOME="/opt/homebrew/share/android-commandlinetools"
./gradlew test assembleDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`

> The default public endpoint in this private-entertainment build uses a temporary Quick Tunnel and is not a permanent production service. LAN mode remains independent. Campus Wi‑Fi with AP/client isolation may require public mode, a personal hotspot, or a private router.

## Architecture

- `core:model`: immutable cards and game models
- `core:rules`: hand evaluator, betting/order helpers and pot settlement
- `core:protocol`: bounded, versioned messages and framing
- `network`: TCP transport and NSD/mDNS room discovery
- `app`: Compose UI and Android host lifecycle

See [RULES.md](RULES.md) for the first-release rules contract.
