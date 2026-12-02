# Shared helpers for install.sh, backup.sh, upgrade.sh and doctor.sh. Sourced, not run.
# shellcheck shell=bash disable=SC2034

DEPLOY_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ENV_FILE="$DEPLOY_DIR/.env"
MIN_COMPOSE=2.24.4

if [ -t 1 ]; then
  C_RED=$'\033[31m'; C_GRN=$'\033[32m'; C_YLW=$'\033[33m'; C_BLD=$'\033[1m'; C_OFF=$'\033[0m'
else
  C_RED=; C_GRN=; C_YLW=; C_BLD=; C_OFF=
fi

say()  { printf '%s\n' "$*"; }
ok()   { printf '%s[ok]%s %s\n' "$C_GRN" "$C_OFF" "$*"; }
warn() { printf '%s[warn]%s %s\n' "$C_YLW" "$C_OFF" "$*" >&2; }
bad()  { printf '%s[fail]%s %s\n' "$C_RED" "$C_OFF" "$*" >&2; }
die()  { printf '%serror:%s %s\n' "$C_RED" "$C_OFF" "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

# Every docker compose call runs in deploy/, so it reads .env (and its COMPOSE_FILE line).
dc() { (cd "$DEPLOY_DIR" && docker compose "$@"); }

# version_ge A B: true when dotted version A >= B.
version_ge() {
  [ "$(printf '%s\n%s\n' "$2" "$1" | sort -t. -k1,1n -k2,2n -k3,3n | head -n1)" = "$2" ]
}

# Docker and Compose v2.24.4+ (the Tailscale override uses `ports: !override`). Never uses sudo.
require_docker() {
  have docker || die "docker is not installed. Install Docker Engine (https://docs.docker.com/engine/install/) and run this again."
  local err
  if ! err=$(docker info 2>&1 >/dev/null); then
    case $err in
      *"permission denied"*)
        die "your user cannot reach the Docker daemon. Add yourself to the docker group (sudo usermod -aG docker \"\$USER\", then log out and in) or run this script as root. This script never uses sudo by itself." ;;
      *) die "the Docker daemon is not running or not reachable: ${err%%$'\n'*}" ;;
    esac
  fi
  docker compose version >/dev/null 2>&1 || die "docker compose (v2) is missing. Install the Compose plugin: https://docs.docker.com/compose/install/linux/"
  local v
  v=$(docker compose version --short 2>/dev/null); v=${v#v}; v=${v%%[-+]*}
  version_ge "$v" "$MIN_COMPOSE" || die "docker compose $v is too old; $MIN_COMPOSE or newer is needed."
}

# env_get KEY: the value of an uncommented KEY=... line in deploy/.env (without inline comment or quotes).
env_get() {
  [ -f "$ENV_FILE" ] || return 0
  sed -n "s/^[[:space:]]*$1=//p" "$ENV_FILE" | tail -n1 | sed -e 's/[[:space:]]#.*$//' -e 's/[[:space:]]*$//' -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"
}

# The mode recorded by install.sh (domain, tailscale or local), guessed from COMPOSE_FILE when absent.
current_mode() {
  local m cf
  m=$(env_get ORBIT_MODE)
  if [ -n "$m" ]; then say "$m"; return; fi
  cf=$(env_get COMPOSE_FILE)
  case $cf in
    *tailscale*) say tailscale ;;
    *local*) say local ;;
    *) [ -f "$ENV_FILE" ] && say domain ;;
  esac
}

# The orbit container's id (running or stopped), or empty.
orbit_container() { dc ps -aq orbit 2>/dev/null | head -n1; }

# One GET /health from inside the orbit container (plain HTTP on 8080 behind Caddy) or from the host (8443, local mode).
health_once() {
  if [ "$(current_mode)" = local ]; then
    if have curl; then
      curl -fsk --max-time 5 https://127.0.0.1:8443/health 2>/dev/null | grep -q '"ok":true'
    else # no curl on the host: is the HTTPS port open inside the container?
      dc exec -T orbit bash -c 'exec 3<>/dev/tcp/127.0.0.1/8443' 2>/dev/null
    fi
  else
    # bash's /dev/tcp, so nothing beyond the base image is needed. Runs as the orbit user.
    dc exec -T orbit bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3 && cat <&3' 2>/dev/null \
      | grep -q '"ok":true'
  fi
}

# wait_health SECONDS: polls /health until it answers or time runs out.
wait_health() {
  local limit=${1:-120} waited=0
  while [ "$waited" -lt "$limit" ]; do
    if health_once; then return 0; fi
    sleep 3; waited=$((waited + 3))
  done
  return 1
}

# The URL people open: https://<domain>/ or https://127.0.0.1:8443/.
public_url() {
  if [ "$(current_mode)" = local ]; then say "https://127.0.0.1:8443/"; else say "https://$(env_get ORBIT_DOMAIN)/"; fi
}

# setup_code: prints a fresh one-time setup code (the server's own `setup-code` command, which also invalidates
# any older code), or nothing when the admin password is already set. Return 1 when the command could not run.
setup_code() {
  local out
  if out=$(dc exec -T orbit /opt/orbit-server/bin/orbit-server setup-code 2>&1); then
    printf '%s\n' "$out" | awk '
      /one-time setup code:/ { want = 1; next }
      want && NF { print $1; exit }'
  else
    case $out in *"already set up"*) return 0 ;; *) return 1 ;; esac
  fi
}
