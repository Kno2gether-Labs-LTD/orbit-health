<p align="center">
  <img src="docs/images/banner.svg" alt="Orbit Health: your ring, your data, on your phone" width="100%">
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache-2.0" src="https://img.shields.io/badge/license-Apache--2.0-8b6bff?style=flat-square"></a>
  <img alt="Android 12+" src="https://img.shields.io/badge/Android-12%2B-b9a6ff?style=flat-square">
  <img alt="Rings: YCBT (TK5)" src="https://img.shields.io/badge/rings-YCBT%20(TK5)-ff7eb6?style=flat-square">
  <img alt="Status: beta" src="https://img.shields.io/badge/status-beta-ffb35c?style=flat-square">
  <img alt="No tracking, no accounts" src="https://img.shields.io/badge/tracking-none-3fe39a?style=flat-square">
</p>

<p align="center">
  <b>A calm, private health app and coach for cheap smart rings and scales. Sleep, heart, body, training, food and cycle, kept on your phone. No account, no vendor cloud.</b>
</p>

---

Cheap smart rings are good hardware held back by their apps. The one that ships with many of them sends your sleep, heart rate and blood oxygen to the vendor's servers, and asks for an account before it shows you anything.

**Orbit Health** talks to the ring directly over Bluetooth and keeps everything on your phone, in an encrypted database. It gives you readiness, sleep stages, heart and HRV trends, SpO₂, stress and activity in an interface that's meant to feel calm rather than clinical.

> **Part of the Orbit family**: open-source, local-first apps that keep your data on your own devices. One promise across all of them: *your hardware, your data, no vendor cloud in the middle.* Read more at **[orbitapps.space](https://orbitapps.space)**.

## Features

**Everything your ring records**
- **Sleep** with deep, light, REM and awake stages, a sleep score, the night's lowest heart rate, HRV and SpO₂.
- **Readiness** that learns your baseline over your first three nights.
- **Heart rate, HRV, SpO₂, stress and steps**, with day and week views and long-term trends.

**Your coach** (new in 0.9)
- Training and meal plans built around your goals, the places you train and the kit you have there, with guided workouts and looping exercise videos.
- The coach checks in through the day (today's plan, meals, how you feel, a weekly review) and adjusts the plan. Bigger changes are proposals you accept with a tap; nothing big changes silently.
- It runs on your phone with built-in rules, so it works offline. Pair your own Orbit Server with an AI model and the coach can write its own messages, answer your questions and remember what you tell it, on your server.

**Scales, treadmills and more devices** (new in 0.8 and 0.9)
- Bluetooth body-composition scales (Renpho ES-CS20M and QN-protocol scales) and standard Bluetooth weight, heart-rate and blood-pressure devices. Body fat and the other body numbers come from published equations and are labelled as estimates.
- Standard Bluetooth (FTMS) treadmills: connect, run desk walks or proper sessions, and track them. Speed changes always need your tap.
- Health Connect, to read from other apps.
- A food log with a quick calorie guess.

**Cycle, partner sharing and pregnancy** (new in 0.10, preview)
- Log periods, symptoms and ovulation tests in a few taps. Estimates are honest ranges worked out on your phone, never by AI, and there's no range when the log is unclear.
- Share likely fertile days or your next period with a partner as an encrypted update that you send. No server or account, and it expires. Test results are never shared.
- Pregnancy: note your dates, and Get help now lists the signs that need a call straight away. **This is a preview:** during a pregnancy the app doesn't yet change meals, calorie or weight goals, reminders or the AI coach, and it says so on screen. Ask your midwife or doctor about food, weight and exercise.

**Ring battery alerts** (new in 0.10)
- A reminder to charge before bed when the ring is low, and a notice when it may be flat or out of range, so a night isn't lost.

**Sleep the ring missed** (new in 0.7)
- When the ring didn't record a night (or a nap), Orbit Health estimates it from your heart rate and movement and **asks you to confirm or adjust** it. Confirmed estimates fill the gap and are always marked as estimates.

**Measure now**
- On-demand readings of **heart rate, SpO₂, HRV, stress and blood pressure**, with a live value while the ring measures.
- Blood pressure and stress are **estimates** from the ring's optical sensor, and always labelled ESTIMATE.

**Automatic checks**
- Choose how often the ring measures by itself, from the options your ring actually supports, and see what the ring accepted.

**Private by design**
- No analytics, ads or tracking SDKs, and no account or sign-in.
- Data lives in an encrypted on-phone database and is excluded from Android backups.
- An optional app lock (fingerprint, face or PIN).
- **Export** of all your data is coming in the next update; until then, a paired Orbit Server can export everything as JSON.
- **Updates from GitHub** (new in 0.7): the app checks this repository's releases at most once a day (you can turn that off in Me → App updates), verifies the download is signed with the same key, and installs it with your approval. Each check is listed in the app's network log.

**Your own server and AI, if you want them**
- **[Orbit Server](https://github.com/Kno2gether-Labs-LTD/orbit-server)** is a small self-hosted companion, now its own project (it also powers the OrbitWalker voice agent). Pair your phone and it pushes your data to *your* server over HTTPS with a pinned certificate. This repository keeps a copy of the server for building everything together; new server features land in [orbit-server](https://github.com/Kno2gether-Labs-LTD/orbit-server) first. Guides: [orbitapps.space/docs](https://orbitapps.space/docs/).
- From there you get a private dashboard and an **MCP endpoint**, so AI agents you run can read your health data under scopes you set, with every access logged in the app.

## Supported rings

| Family | Tested | Notes |
|---|---|---|
| **YCBT** (Yucheng protocol, vendor app *SmartHealth*) | TK5 | The app picks the ring automatically when you pair. Other YCBT rings should work; please [tell us](../../issues/new/choose). |

| Other devices | Tested | Notes |
|---|---|---|
| Renpho-protocol scales | ES-CS20M | Weight over Bluetooth. |
| QN-protocol scales | | Weight over Bluetooth. |
| Standard Bluetooth profiles | | Heart rate (0x180D), weight (0x181D) and blood pressure (0x1810). |
| FTMS treadmills | A home walking pad | Standard Fitness Machine Service; other FTMS treadmills should work. |

Orbit Health is built so that more rings, cheap and premium, can be added as separate driver modules without touching the app. See **[Adding a ring](docs/adding-a-ring.md)**.

**Before you pair, uninstall the ring's vendor app.** A ring talks to one app at a time, and while the vendor app is installed Orbit Health never clears the ring's memory, to stay out of its way.

## Self-host Orbit Server

You need a Linux machine with Docker (Compose v2.24.4 or newer) and git. No JDK is needed, because the server is built inside Docker:

```
git clone https://github.com/Kno2gether-Labs-LTD/orbit-health.git && cd orbit-health/deploy && ./install.sh
```

The installer asks whether the server is a public VPS with a domain, a private server on Tailscale, or for this machine only. It then starts the server and prints the setup address and a one-time code. [docs/self-hosting.md](docs/self-hosting.md) is the 5-minute guide, covering models, pairing, MCP, backups and upgrades. [docs/server.md](docs/server.md) is the full reference.

## Getting Orbit Health

<p align="center">
  <a href="https://github.com/Kno2gether-Labs-LTD/orbit-health/releases/latest/download/OrbitHealth.apk"><img alt="Download Orbit Health APK" src="https://img.shields.io/badge/Download-OrbitHealth.apk-8b6bff?style=for-the-badge&logo=android&logoColor=white"></a>
</p>

**[Download the latest APK](https://github.com/Kno2gether-Labs-LTD/orbit-health/releases/latest/download/OrbitHealth.apk)** (Android 12+), or see all versions under [Releases](https://github.com/Kno2gether-Labs-LTD/orbit-health/releases).

1. Open the downloaded file on your phone and allow your browser or Files app to install it. Play Protect may warn you because the app isn't from the Play Store.
2. Open Orbit Health, put your ring on, and follow the pairing steps.
3. Wear the ring tonight. Readiness appears after three nights.

Every release is signed with the same key, so updates install over the previous version. The SHA-256 checksum of each APK is listed on its release page.

**Orbit Health is not a medical device.** Its readings are for general wellbeing and are not meant to diagnose, treat or prevent any condition.

### Build it yourself

```bash
# Requirements: JDK 17+, Android SDK 35
./gradlew test
./gradlew :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Release builds read their signing key from `~/.gradle/gradle.properties` (`ORBITHEALTH_RELEASE_*` or `ORBIT_RELEASE_*`); without one they stay unsigned.

## How it works

```
ring ──Bluetooth LE──▶ ring family driver (:ring-ycbt) ──▶ ring-agnostic records (:ring-core)
                                                              │
                     encrypted on-phone database ◀── sync engine (app)
                              │                               │
                    Compose UI (Today, Plan, Coach, You)       └──▶ optional: your Orbit Server (:server)
                                                                     dashboard · MCP for your own agents
```

| Module | What's inside |
|---|---|
| `ring-core/` | The ring contract: families, registry, capabilities, measurement and monitoring, plus a fake family for tests |
| `ring-ycbt/` | The YCBT protocol: framing, CRC, commands, history decoders and the driver |
| `scale-core/`, `scale-renpho55/`, `scale-qn/` | The scale contract, body-composition equations and two scale protocols |
| `ble-profiles/` | Standard Bluetooth heart-rate, weight and blood-pressure profiles |
| `ftms/` | The Fitness Machine Service client for treadmills |
| `content/` | The exercise catalogue, programme and meal templates, and content packs |
| `coach-engine/` | The coach's plans, progression and proposals, in pure Kotlin |
| `cycle/` | Cycle estimates, in pure Kotlin |
| `app/` | Bluetooth, storage, sync and the Jetpack Compose app |
| `sync-protocol/` | Wire format shared by the app and the server |
| `server/` | Orbit Server (Ktor): pairing, dashboard, agent access and MCP |
| `deploy/` | An installer, Docker Compose and Caddy for running Orbit Server on a VPS, on Tailscale or locally |
| `tools/` | Python helpers for protocol work with a real ring from a computer |

The verified YCBT commands are documented in [docs/protocol/ycbt-settings.md](docs/protocol/ycbt-settings.md).

## Roadmap

- More ring families, starting with the most common cheap rings, then premium rings with documented protocols.
- Rings without an open protocol through Health Connect.
- The full pregnancy version: meals, calorie and weight goals, reminders and the coach that change during a pregnancy, and deleting all cycle and pregnancy data at once.
- Export of all your data from the app.
- Richer insights that stay on the phone.

## Built by Kno2gether Labs

Orbit Health and the Orbit family are designed and built by **[Kno2gether Labs LTD](https://kno2gether.com)**, the team behind **[Knotie](https://knotie-ai.pro)**.

We build apps like this one, websites, and **custom AI solutions** for businesses: from private, on-device AI to agents that work with your own data. If you'd like something built, get in touch at [kno2gether.com](https://kno2gether.com) or see what Knotie can do at [knotie-ai.pro](https://knotie-ai.pro).

## Contributing

Thank you for the interest! **Contributions aren't open yet**: the project is still being set up and maintainer time is limited, so pull requests can't be reviewed for now. Feedback is very welcome: open an issue with your ring, phone and what you saw. See [CONTRIBUTING.md](CONTRIBUTING.md).

To report a security problem privately, see [SECURITY.md](SECURITY.md).

Video guides: [youtube.com/@Kno2gether](https://www.youtube.com/@Kno2gether)

## License

[Apache-2.0](LICENSE). Third-party components are listed in [NOTICE](NOTICE).

The app bundles these works. Their full licence texts ship inside the app (Me › Open-source licences) from `app/src/main/res/raw/`.

| Work | Use | Licence | Text |
|---|---|---|---|
| [Unbounded](https://github.com/googlefonts/unbounded) (variable) | Display and headline typeface | SIL Open Font License 1.1 | `unbounded_ofl.txt` |
| [Inter](https://github.com/rsms/inter) (variable) | Text and UI typeface | SIL Open Font License 1.1 | `inter_ofl.txt` |
| Haze, OkHttp, ZXing, Jetpack and Kotlin libraries | Blur, networking, QR scanning, platform | Apache License 2.0 | `apache_2_0.txt` |
| SQLCipher | Encrypted database | BSD-style (Zetetic) | `sqlcipher_bsd.txt` |

The Orbit Server dashboard bundles its own fonts and their licences under `server/src/main/resources/web/assets/fonts/`.

Orbit Health is an independent project, not affiliated with or endorsed by any ring maker or the makers of their apps. Product names are trademarks of their owners.
