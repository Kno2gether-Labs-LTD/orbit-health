#!/usr/bin/env bash
# Install (or re-run) Orbit Server with Docker Compose. Run it from a clone:
#
#   git clone <repo-url> orbit-health && cd orbit-health/deploy && ./install.sh
#
# Modes (asked for when no flag is given):
#   --domain orbit.example.com --email you@example.com   public VPS: Caddy + Let's Encrypt on 80/443
#   --tailscale [--ts-name host.tailnet-name.ts.net]     private: Caddy on this machine's Tailscale IP only
#   --local                                              this machine only: https://127.0.0.1:8443
#
# Other options:
#   --usda-key KEY   optional USDA FoodData Central key for food estimates (stored in .env only)
#   --force          replace values already in deploy/.env (otherwise they are kept)
#   --no-start       write deploy/.env only; don't build or start
#   -y, --yes        never prompt (fail instead when something is missing)
#
# Safe to run again: an existing deploy/.env is kept (only missing values are added), and the build
# and `up` are idempotent. Secrets go only into deploy/.env (mode 600). Never uses sudo.
set -euo pipefail

# shellcheck source=lib.sh
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

usage() { sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

MODE='' DOMAIN='' EMAIL='' TS_NAME='' USDA_KEY='' FORCE=0 START=1 ASSUME_YES=0
while [ $# -gt 0 ]; do
  case $1 in
    --domain) [ $# -ge 2 ] || die "--domain needs a value"; MODE=domain; DOMAIN=$2; shift 2 ;;
    --domain=*) MODE=domain; DOMAIN=${1#*=}; shift ;;
    --email) [ $# -ge 2 ] || die "--email needs a value"; EMAIL=$2; shift 2 ;;
    --email=*) EMAIL=${1#*=}; shift ;;
    --tailscale) MODE=tailscale; shift ;;
    --ts-name) [ $# -ge 2 ] || die "--ts-name needs a value"; TS_NAME=$2; shift 2 ;;
    --ts-name=*) TS_NAME=${1#*=}; shift ;;
    --local) MODE=local; shift ;;
    --usda-key) [ $# -ge 2 ] || die "--usda-key needs a value"; USDA_KEY=$2; shift 2 ;;
    --usda-key=*) USDA_KEY=${1#*=}; shift ;;
    --force) FORCE=1; shift ;;
    --no-start) START=0; shift ;;
    -y|--yes) ASSUME_YES=1; shift ;;
    -h|--help) usage 0 ;;
    *) warn "unknown option: $1"; usage 1 ;;
  esac
done

interactive() { [ "$ASSUME_YES" = 0 ] && [ -t 0 ]; }
ask() { # ask VAR "Prompt" [default]
  local reply
  if [ -n "${3:-}" ]; then printf '%s [%s]: ' "$2" "$3"; else printf '%s: ' "$2"; fi
  IFS= read -r reply || true
  printf -v "$1" '%s' "${reply:-${3:-}}"
}

if [ "$(id -u)" = 0 ] && [ -z "${SUDO_USER:-}" ]; then
  warn "running as root. That works, but a user in the docker group is enough."
fi

say "${C_BLD}Orbit Server installer${C_OFF}"
require_docker
ok "docker and docker compose $(docker compose version --short) found"

# ---- Mode ------------------------------------------------------------------------------------
EXISTING_MODE=$(current_mode || true)
if [ -z "$MODE" ]; then MODE=$EXISTING_MODE; fi
if [ -z "$MODE" ]; then
  interactive || die "choose a mode: --domain NAME --email ADDRESS, --tailscale or --local (see --help)"
  say ""
  say "Where will Orbit Server run?"
  say "  1) Public VPS with a domain name (Caddy gets a Let's Encrypt certificate)"
  say "  2) Private, on your Tailscale network (nothing public)"
  say "  3) This machine only, https://127.0.0.1:8443 (to try it out)"
  choice=2; ask choice "Choose 1, 2 or 3" 2
  case $choice in 1) MODE=domain ;; 2) MODE=tailscale ;; 3) MODE=local ;; *) die "no such choice: $choice" ;; esac
fi
if [ -n "$EXISTING_MODE" ] && [ "$MODE" != "$EXISTING_MODE" ] && [ "$FORCE" = 0 ]; then
  die "deploy/.env is set up for the '$EXISTING_MODE' mode. To switch to '$MODE', run again with --force."
fi
ok "mode: $MODE"

TS_IP=
case $MODE in
  domain)
    [ -n "$DOMAIN" ] || DOMAIN=$(env_get ORBIT_DOMAIN)
    [ "$DOMAIN" = orbit.example.com ] && DOMAIN=
    [ -n "$EMAIL" ] || EMAIL=$(env_get ACME_EMAIL)
    [ "$EMAIL" = you@example.com ] && EMAIL=
    if [ -z "$DOMAIN" ]; then interactive || die "--domain is required"; ask DOMAIN "Domain name (its A record must point here)"; fi
    if [ -z "$EMAIL" ]; then interactive || die "--email is required"; ask EMAIL "Email for Let's Encrypt expiry notices"; fi
    case $DOMAIN in *[!A-Za-z0-9.-]*|''|.*|*.) die "not a valid domain name: $DOMAIN" ;; esac
    case $EMAIL in *@*.*) ;; *) die "not a valid email address: $EMAIL" ;; esac
    if have getent && ! getent ahostsv4 "$DOMAIN" >/dev/null 2>&1; then
      warn "$DOMAIN does not resolve yet. Caddy needs its A record pointing at this server to get a certificate."
    fi
    ;;
  tailscale)
    have tailscale || die "the tailscale command is not installed. Install Tailscale on this machine first: https://tailscale.com/download"
    [ -S /var/run/tailscale/tailscaled.sock ] || die "/var/run/tailscale/tailscaled.sock not found. Caddy needs the host's tailscaled socket (is tailscaled running?)."
    TS_IP=$(tailscale ip -4 2>/dev/null | head -n1 || true)
    [ -n "$TS_IP" ] || die "this machine has no Tailscale IPv4 address. Run 'tailscale up' first."
    # The name Tailscale issues certificates for (CertDomains), else this machine's MagicDNS name.
    ts_json=$(tailscale status --json 2>/dev/null || true)
    TS_CERT=
    if have jq; then
      TS_CERT=$(printf '%s' "$ts_json" | jq -r '(.CertDomains // [])[0] // empty' 2>/dev/null || true)
      [ -n "$TS_NAME" ] || TS_NAME=$(printf '%s' "$ts_json" | jq -r '.Self.DNSName // empty' 2>/dev/null || true)
    elif have python3; then
      TS_CERT=$(printf '%s' "$ts_json" | python3 -c 'import json,sys; print((json.load(sys.stdin).get("CertDomains") or [""])[0])' 2>/dev/null || true)
      [ -n "$TS_NAME" ] || TS_NAME=$(printf '%s' "$ts_json" | python3 -c 'import json,sys; print((json.load(sys.stdin).get("Self") or {}).get("DNSName",""))' 2>/dev/null || true)
    fi
    [ -n "$TS_NAME" ] || TS_NAME=$TS_CERT
    TS_NAME=${TS_NAME%.}
    if [ -z "$TS_NAME" ]; then
      interactive || die "could not read this machine's MagicDNS name; pass --ts-name host.tailnet-name.ts.net"
      ask TS_NAME "This machine's MagicDNS name (host.tailnet-name.ts.net)"
    fi
    case $TS_NAME in *.ts.net) ;; *) die "expected a *.ts.net MagicDNS name, got: $TS_NAME" ;; esac
    if { have jq || have python3; } && [ -z "$TS_CERT" ]; then
      warn "Tailscale reports no certificate domains. Turn on MagicDNS and HTTPS Certificates in the Tailscale admin console (DNS page)."
    fi
    DOMAIN=$TS_NAME
    [ -n "$EMAIL" ] || EMAIL=$(env_get ACME_EMAIL)
    [ -n "$EMAIL" ] || EMAIL=you@example.com   # required by the Caddyfile, unused for ts.net certificates
    ok "Tailscale: $TS_NAME on $TS_IP"
    ;;
  local) ;;
  *) die "unknown mode: $MODE" ;;
esac

# ---- deploy/.env -----------------------------------------------------------------------------
# set_env KEY VALUE: adds KEY, or replaces it only with --force. Empty VALUE leaves the file alone.
set_env() {
  local key=$1 val=$2 cur
  [ -n "$val" ] || return 0
  case $val in *$'\n'*|*\"*|*\'*|*' '*) die "$key must not contain spaces, quotes or newlines" ;; esac
  if grep -q "^[[:space:]]*$key=" "$ENV_FILE"; then
    cur=$(env_get "$key")
    [ "$cur" = "$val" ] && return 0
    if [ "$FORCE" = 0 ]; then
      if [ "$key" = USDA_FDC_API_KEY ]; then warn "keeping the USDA key already in .env (use --force to replace it)"
      else warn "keeping $key=$cur from .env (use --force to replace it)"; fi
      return 0
    fi
    local tmp; tmp=$(mktemp "$DEPLOY_DIR/.env.XXXXXX")
    awk -v k="$key" -v v="$val" 'BEGIN{done=0} $0 ~ "^[[:space:]]*"k"=" { if (!done) print k"="v; done=1; next } { print }' "$ENV_FILE" > "$tmp"
    chmod 600 "$tmp"; mv "$tmp" "$ENV_FILE"
  else
    printf '%s=%s\n' "$key" "$val" >> "$ENV_FILE"
  fi
}
# unset_env KEY: comments a key out (with --force only; used when switching modes).
unset_env() {
  [ "$FORCE" = 1 ] || return 0
  grep -q "^[[:space:]]*$1=" "$ENV_FILE" || return 0
  local tmp; tmp=$(mktemp "$DEPLOY_DIR/.env.XXXXXX")
  sed "s/^\([[:space:]]*$1=\)/# \1/" "$ENV_FILE" > "$tmp"; chmod 600 "$tmp"; mv "$tmp" "$ENV_FILE"
}

umask 077
if [ ! -f "$ENV_FILE" ]; then
  {
    say "# Orbit Server deploy settings, written by install.sh. Keep this file private (mode 600)."
    say "# Re-running install.sh keeps these values; pass --force to replace them. See .env.example."
  } > "$ENV_FILE"
  ok "created deploy/.env"
else
  ok "using the existing deploy/.env"
fi
chmod 600 "$ENV_FILE"

case $MODE in
  domain)    COMPOSE_FILE_VAL=docker-compose.yml ;;
  tailscale) COMPOSE_FILE_VAL=docker-compose.yml:docker-compose.tailscale.yml ;;
  local)     COMPOSE_FILE_VAL=docker-compose.local.yml ;;
esac
set_env ORBIT_MODE "$MODE"
set_env COMPOSE_FILE "$COMPOSE_FILE_VAL"
if [ "$MODE" = local ]; then
  unset_env ORBIT_DOMAIN; unset_env ACME_EMAIL; unset_env TAILSCALE_IP
else
  set_env ORBIT_DOMAIN "$DOMAIN"
  set_env ACME_EMAIL "$EMAIL"
  if [ "$MODE" = tailscale ]; then set_env TAILSCALE_IP "$TS_IP"; else unset_env TAILSCALE_IP; fi
fi
set_env USDA_FDC_API_KEY "$USDA_KEY"

# Re-read what is now in effect (existing values win without --force).
if [ "$(env_get COMPOSE_FILE)" != "$COMPOSE_FILE_VAL" ]; then
  die "deploy/.env has COMPOSE_FILE=$(env_get COMPOSE_FILE), which does not match the '$MODE' mode. Fix it or run with --force."
fi
if [ "$MODE" = tailscale ] && [ "$(env_get TAILSCALE_IP)" != "$TS_IP" ]; then
  warn "deploy/.env has TAILSCALE_IP=$(env_get TAILSCALE_IP) but this machine's Tailscale IP is $TS_IP. Run with --force to update it."
fi

if [ "$START" = 0 ]; then
  ok "deploy/.env is ready. Start with: cd \"$DEPLOY_DIR\" && docker compose up -d --build"
  exit 0
fi

# ---- Build and start -------------------------------------------------------------------------
if [ "$MODE" = tailscale ]; then
  # Never publish 80/443 on every address by accident: check the merged config first.
  cfg=$(dc config) || die "docker compose config failed; check deploy/.env"
  published=$(printf '%s\n' "$cfg" | grep -cE '^[[:space:]]+published:' || true)
  pinned=$(printf '%s\n' "$cfg" | grep -cE "^[[:space:]]+host_ip: \"?$TS_IP\"?\$" || true)
  if [ "$published" -eq 0 ] || [ "$published" != "$pinned" ]; then
    die "the Compose config would publish a port on an address other than $TS_IP. Check: docker compose config"
  fi
fi

say ""
say "Building the server image and starting it. The first build downloads Gradle and the"
say "dependencies, which takes a few minutes; later builds are faster."
dc up -d --build

say ""
say "Waiting for Orbit Server to answer its health check..."
if wait_health 180; then
  ok "Orbit Server is up"
else
  bad "Orbit Server did not answer /health within 3 minutes. Recent log lines:"
  dc logs --tail 40 orbit >&2 || true
  die "see the log above, then run ./doctor.sh"
fi

if [ "$MODE" != local ] && have curl; then
  ip=127.0.0.1; [ "$MODE" = tailscale ] && ip=$TS_IP
  d=$(env_get ORBIT_DOMAIN)
  say "Checking HTTPS through Caddy for $d (the first certificate can take a minute)..."
  waited=0 tls_ok=0
  while [ "$waited" -lt 90 ]; do
    if curl -fsS --max-time 10 --resolve "$d:443:$ip" "https://$d/health" 2>/dev/null | grep -q '"ok":true'; then tls_ok=1; break; fi
    sleep 5; waited=$((waited + 5))
  done
  if [ "$tls_ok" = 1 ]; then ok "https://$d/ has a valid certificate"
  else warn "https://$d/ is not answering with a valid certificate yet. Check DNS and the firewall, then run ./doctor.sh (and see: docker compose logs caddy)."
  fi
fi

URL=$(public_url)
say ""
if code=$(setup_code); then
  if [ -n "$code" ]; then
    say "${C_BLD}Next:${C_OFF} open ${C_BLD}${URL}setup${C_OFF} and enter this one-time setup code:"
    say ""
    say "    $code"
    say ""
    say "It works once and expires in 24 hours. For a new one, run ./install.sh again."
    [ "$MODE" = local ] && say "Your browser will warn about the self-signed certificate; that is expected on 127.0.0.1."
    say "Then choose an admin password, pick a model under Agent, and pair your phone (Pair a phone)."
  else
    ok "already set up: sign in at $URL"
  fi
else
  warn "could not read a setup code. Run: docker compose exec orbit /opt/orbit-server/bin/orbit-server setup-code"
fi
say "Guide: docs/self-hosting.md. Checks: ./doctor.sh. Backups: ./backup.sh. Upgrades: ./upgrade.sh."
