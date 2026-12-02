# Self-host Orbit Server in 5 minutes

Orbit Server is the companion to the Orbit Health app that you run yourself. It keeps a copy of your data, answers questions in the app's Ask tab, estimates food from a photo or a few words, and lets your own AI tools read your data over MCP. This page gets you from nothing to a paired phone. [server.md](server.md) is the full reference.

You need a Linux machine (a small VPS, a home server or a spare PC) with **Docker** (Engine with Compose v2.24.4 or newer) and **git**. No Java: the server is built inside Docker.

```sh
git clone <this repository's URL> orbit-health
cd orbit-health/deploy
./install.sh
```

The installer asks where the server will run, writes `deploy/.env`, builds and starts the containers, waits until the server is healthy, then prints the address to open and a one-time setup code. The first build takes a few minutes while it downloads Gradle and the libraries.

If Docker says "permission denied", add yourself to the `docker` group (`sudo usermod -aG docker "$USER"`, then log out and back in). The scripts never use `sudo` themselves.

## 1. Choose a mode

| Mode | Command | Who can reach it | Certificate |
|---|---|---|---|
| Public VPS with a domain | `./install.sh --domain orbit.example.com --email you@example.com` | Anyone on the internet (the server still needs a password and tokens) | Let's Encrypt, through Caddy |
| Private, on Tailscale | `./install.sh --tailscale` | Only devices on your tailnet | Let's Encrypt for `*.ts.net`, through Caddy and tailscaled |
| This machine only | `./install.sh --local` | Only this machine, at `https://127.0.0.1:8443` | Self-signed (good for trying it out) |

- **Domain:** create an `A` record (no `AAAA`) for the name, pointing at the server, before you run the installer, and open ports 80 and 443 in your provider's firewall. Docker-published ports bypass `ufw`, so the provider's firewall is the one that counts.
- **Tailscale:** install Tailscale on the machine and run `tailscale up`. In the Tailscale admin console, turn on MagicDNS and HTTPS Certificates. The installer reads the machine's Tailscale address and its `host.tailnet-name.ts.net` name, checks that `/var/run/tailscale/tailscaled.sock` exists, and publishes port 443 on the Tailscale address only. Pass `--ts-name host.tailnet-name.ts.net` if it can't find the name.
- **Local:** nothing to prepare. Your browser will warn about the self-signed certificate.

Other options:

- `--usda-key KEY` adds a USDA key (see [step 4](#4-optional-usda-fooddata-central)).
- `--force` replaces values already in `deploy/.env`, for example to switch modes.
- `--no-start` writes `.env` only.
- `-y` never prompts.

Running the installer again is safe. It keeps `deploy/.env` (mode 600) as it is, adds only what is missing, and rebuilds and restarts only what changed.

## 2. Set the admin password

There is no default password. Open the address the installer printed, followed by `/setup`, for example `https://orbit.example.com/setup`. Enter the one-time setup code and choose an admin password (10 to 72 bytes; plain letters, digits and symbols count one byte each). The code works once and expires after 24 hours. For a new one, run `./install.sh` again, or:

```sh
docker compose exec orbit /opt/orbit-server/bin/orbit-server setup-code
```

Run `docker compose` commands in `deploy/`, so that they read `.env`.

## 3. Choose a model

The agent, the food estimates and the dashboard's **Test** button need a model. Open **Agent** in the dashboard:

- **Anthropic (Claude API):** set the provider to `anthropic` and paste an API key from console.anthropic.com. The default model is `claude-sonnet-5-5`.
- **Any OpenAI-compatible gateway:** set the provider to `openai_compat`, then set the base URL, the model name and the key:
  - OpenRouter: `https://openrouter.ai/api/v1`
  - Inworld: `https://api.inworld.ai/v1`
  - A local Ollama or LM Studio also works (see [server.md](server.md#choose-a-model)).
- **Vision model (photo estimates):** optional. Food photos go to this model, or to the main model when it is blank, so it must accept images. On OpenRouter, `google/gemini-3.5-flash` is a good choice, and `google/gemini-3.1-flash-lite` is cheaper.
- **Zero data retention:** for OpenRouter only. With this on, the server asks OpenRouter to route every request (chat and photos) only to providers that keep nothing. It is on by default for a new setup. Some caveats:
  - Not every model has such a provider. If calls fail while this is on, the app and the **Test** result say so; pick another model or turn the switch off.
  - It only affects OpenRouter. Other hosts never get the setting, so check their own retention terms.
  - Anthropic's API has its own data policy and is not affected by this switch.

Saved keys are encrypted on the server and never shown again. Changing the provider or host removes the saved key. **Test** asks a sample question and shows the answer and the tools it used.

What leaves the server: for each question, only the tool results that question needs go to the model you chose. A food photo goes to the vision model. Food photos and descriptions are never stored or logged on the server.

## 4. Optional: USDA FoodData Central

With a free [data.gov key](https://fdc.nal.usda.gov/api-key-signup), food estimates use USDA's per-100 g values when the match is confident, and foods you rename or add in the app can be looked up. Only the food's search words are sent to USDA, never the photo.

```sh
./install.sh --usda-key YOUR_KEY            # or --force to replace a key already set
```

This sets `USDA_FDC_API_KEY` in `deploy/.env` and restarts the server.

## 5. Pair your phone

1. In the dashboard, open **Pair a phone**. It shows a QR code that works once, for 10 minutes.
2. In Orbit Health, open **Me → Agent & sync**, choose what to share (heart, sleep, activity, stress, SpO₂, ring & profile), tap **Scan pairing code** and scan it.
3. The app shows **Secured · public certificate** (domain and Tailscale modes) and starts pushing your data after each ring sync. **Sync now** pushes at once.

In local mode, the phone can only reach `127.0.0.1` through a tunnel of your own; use the Tailscale or domain mode for a phone.

## 6. Switch on the extra data (opt-in)

Some data is never shared until you switch it on, both for new pairings and for existing ones. In the app, under **Me → Agent & sync → More you can share**, choose any of these:

- **Body:** weigh-ins, body composition and waist.
- **Food:** the food log and water.
- **Goals & streaks:** goals, targets, plan completions and streaks.
- **Night breathing:** overnight SpO₂ per night.

The server needs protocol 2 for these (this version has it). An older server refuses them, and the app says "Your Orbit Server needs an update".

## 7. Connect Claude Code or another MCP client

In the dashboard, create a token under **Agent tokens** and give it only the scopes it needs. The token is shown once. Then:

```sh
claude mcp add --transport http orbit https://orbit.example.com/mcp \
  --header "Authorization: Bearer <token>"
```

Ask, for example, "Using orbit, how did I sleep this week?". Every read appears in the dashboard's access log under the token's name. Other clients (Claude Desktop, Cursor) use the same URL and header; see [server.md](server.md#connect-claude-code-or-any-mcp-client). Over Tailscale, use your `https://host.tailnet-name.ts.net/mcp` address from a device on the tailnet.

## 7a. Optional: install the content pack

The app's coach works without it (a starter pack is built in), but exercise videos and stills, and any new exercises or programmes, come from a content pack on your server. Copy a pack directory (built with `tools/build_content_pack.py`) to the host, then:

```sh
docker compose cp ./pack-2 orbit:/tmp/pack-2
docker compose exec orbit /opt/orbit-server/bin/orbit-server content import /tmp/pack-2
```

The dashboard's **Devices** page then shows "Content pack v2". Phones pick it up on their next refresh. See [server.md](server.md#content-packs-exercises-programmes-meals).

## 8. Backups, upgrades and checks

Run these in `deploy/`:

```sh
./backup.sh            # stops orbit for a moment, writes backups/orbit-server-backup-<date-time>.tgz (mode 600)
./upgrade.sh --pull    # backup, git pull, rebuild and restart orbit, health check
./doctor.sh            # checks containers, health, HTTPS, certificate expiry, disk and database size
```

- **Backups** hold your health data and `master.key`, which decrypts your saved model key. The archive belongs to you and only you can read it. Encrypt it (for example with `age`) before you copy it anywhere. To restore one, see [server.md](server.md#backups).
- **Upgrades** apply database changes by themselves on the first start. These changes only add tables and columns, but the backup comes first anyway. Use `./upgrade.sh` without `--pull` to rebuild the code you already have checked out.
- **Tailscale:** after tailscaled restarts on the host (an upgrade, for example), Caddy keeps a dead copy of its socket and HTTPS stops working. `./doctor.sh` detects this, and `./doctor.sh --fix` (or `docker compose restart caddy`) repairs it.

## One click (not yet available)

These options need the maintainer to publish something first:

- **A prebuilt image.** `.github/workflows/server-image.yml` builds a multi-arch (amd64, arm64) image and pushes it to `ghcr.io/<owner>/orbit-server` when a `server-v*` tag is pushed. Once the maintainer has pushed a tag and made the package public, the build step could become a `docker pull`, taking a few seconds instead of minutes. Until then, the installer builds from source.
- **A cloud "deploy" template.** A cloud-init file or a provider's one-click template would clone the repository and run `./install.sh --domain … --email … -y` on first boot. None is published yet. Until then, the commands at the top of this page do the same on any fresh VPS.
