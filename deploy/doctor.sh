#!/usr/bin/env bash
# Check an Orbit Server deploy for the common faults and say how to fix each one.
#
#   ./doctor.sh          run every check
#   ./doctor.sh --fix    also restart Caddy when its tailscaled socket is stale (the only automatic fix)
#   ./doctor.sh --quiet  print only problems
#
# Checks: Docker and Compose, deploy/.env, containers up, /health, HTTPS through Caddy and the
# certificate's expiry, Caddy's tailscaled socket (stale after tailscaled restarts), disk space and
# database size. Exits 1 when a check fails. Never changes anything without --fix; never uses sudo.
set -uo pipefail

# shellcheck source=lib.sh
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

FIX=0 QUIET=0 FAILS=0 WARNS=0
while [ $# -gt 0 ]; do
  case $1 in
    --fix) FIX=1; shift ;;
    --quiet) QUIET=1; shift ;;
    -h|--help) sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown option: $1 (see --help)" ;;
  esac
done

pass() { [ "$QUIET" = 1 ] || ok "$*"; }
fail() { bad "$*"; FAILS=$((FAILS + 1)); }
note() { warn "$*"; WARNS=$((WARNS + 1)); }
info() { [ "$QUIET" = 1 ] || say "     $*"; }

# ---- Docker and settings ---------------------------------------------------------------------
( require_docker ) || exit 1
pass "docker and docker compose $(docker compose version --short)"

if [ ! -f "$ENV_FILE" ]; then
  fail "deploy/.env not found. Run ./install.sh."
  exit 1
fi
perm=$(stat -c %a "$ENV_FILE" 2>/dev/null || stat -f %Lp "$ENV_FILE" 2>/dev/null)
if [ "$perm" = 600 ] || [ "$perm" = 400 ]; then pass "deploy/.env is private (mode $perm)"
else fail "deploy/.env is mode $perm; it may hold your USDA key. Fix: chmod 600 \"$ENV_FILE\""; fi

MODE=$(current_mode)
DOMAIN=$(env_get ORBIT_DOMAIN)
TS_IP=$(env_get TAILSCALE_IP)
pass "mode: ${MODE:-unknown}${DOMAIN:+ ($DOMAIN)}"
if [ "$MODE" = tailscale ] && have tailscale; then
  now_ip=$(tailscale ip -4 2>/dev/null | head -n1)
  if [ -n "$now_ip" ] && [ "$now_ip" != "$TS_IP" ]; then
    fail "TAILSCALE_IP in .env is $TS_IP but this machine's Tailscale IP is $now_ip. Fix: ./install.sh --tailscale --force"
  fi
fi

# ---- Containers --------------------------------------------------------------------------------
services=orbit
[ "$MODE" = local ] || services="orbit caddy"
for s in $services; do
  cid=$(dc ps -aq "$s" 2>/dev/null | head -n1)
  if [ -z "$cid" ]; then fail "$s: no container. Fix: docker compose up -d"; continue; fi
  state=$(docker inspect -f '{{.State.Status}} restarts={{.RestartCount}}' "$cid")
  case $state in
    running*) pass "$s is running ($state)" ;;
    *) fail "$s is not running ($state). Fix: docker compose up -d $s; logs: docker compose logs --tail 50 $s" ;;
  esac
done

# ---- Health ------------------------------------------------------------------------------------
if health_once; then pass "orbit answers /health"
else fail "orbit does not answer /health. Logs: docker compose logs --tail 50 orbit"; fi

# ---- Caddy's tailscaled socket -----------------------------------------------------------------
# The socket is bind-mounted by inode. When tailscaled restarts it creates a new socket file, and
# the container keeps the old, dead one: Caddy can no longer get *.ts.net certificates and TLS
# handshakes fail until Caddy is restarted.
SOCK=/var/run/tailscale/tailscaled.sock
if [ "$MODE" = tailscale ]; then
  stale=0
  if [ ! -S "$SOCK" ]; then
    fail "$SOCK is missing on the host. Is tailscaled running?"
  else
    host_ino=$(stat -L -c %i "$SOCK" 2>/dev/null || stat -L -f %i "$SOCK" 2>/dev/null)
    ctr_ino=$(dc exec -T caddy stat -L -c %i "$SOCK" 2>/dev/null | tr -d '\r')
    if [ -n "$ctr_ino" ] && [ -n "$host_ino" ] && [ "$ctr_ino" != "$host_ino" ]; then
      stale=1
    fi
    if dc logs --since 6h caddy 2>/dev/null | grep -i 'tailscale' | grep -qiE 'connection refused|no such file|dial unix|context deadline'; then
      [ "$stale" = 1 ] || note "Caddy logged tailscale socket errors in the last 6 hours (see: docker compose logs caddy | grep -i tailscale)"
    fi
  fi
  if [ "$stale" = 1 ]; then
    if [ "$FIX" = 1 ]; then
      say "Caddy's tailscaled socket is stale; restarting Caddy..."
      if dc restart caddy >/dev/null; then pass "Caddy restarted with a fresh socket"; else fail "docker compose restart caddy failed"; fi
    else
      fail "Caddy's tailscaled socket is stale (tailscaled restarted after Caddy started), so TLS fails. Fix: docker compose restart caddy (or ./doctor.sh --fix)"
    fi
  else
    [ -S "$SOCK" ] && pass "Caddy's tailscaled socket is current"
  fi
fi

# ---- HTTPS and certificate expiry --------------------------------------------------------------
if [ "$MODE" != local ] && [ -n "$DOMAIN" ]; then
  ip=127.0.0.1; [ "$MODE" = tailscale ] && ip=$TS_IP
  if have curl; then
    if curl -fsS --max-time 15 --resolve "$DOMAIN:443:$ip" "https://$DOMAIN/health" 2>/dev/null | grep -q '"ok":true'; then
      pass "https://$DOMAIN/ answers with a valid certificate"
    else
      err=$(curl -sS --max-time 15 --resolve "$DOMAIN:443:$ip" -o /dev/null "https://$DOMAIN/health" 2>&1 | head -n1)
      fail "https://$DOMAIN/ fails through Caddy: ${err:-unexpected reply}. Logs: docker compose logs --tail 50 caddy"
      [ "$MODE" = tailscale ] && info "After a tailscaled restart: docker compose restart caddy"
    fi
  else
    note "curl is not installed; skipped the HTTPS check"
  fi
  if have openssl; then
    end=$(openssl s_client -connect "$ip:443" -servername "$DOMAIN" </dev/null 2>/dev/null | openssl x509 -noout -enddate 2>/dev/null | cut -d= -f2)
    if [ -n "$end" ]; then
      end_s=$(date -d "$end" +%s 2>/dev/null || date -j -f '%b %e %T %Y %Z' "$end" +%s 2>/dev/null || echo)
      if [ -n "$end_s" ]; then
        days=$(( (end_s - $(date +%s)) / 86400 ))
        if [ "$days" -lt 7 ]; then fail "the certificate expires in $days days ($end). Caddy renews by itself; check: docker compose logs caddy"
        elif [ "$days" -lt 20 ]; then note "the certificate expires in $days days ($end); Caddy should renew it soon"
        else pass "certificate valid for $days more days"; fi
      fi
    else
      note "could not read the certificate from $ip:443"
    fi
  fi
fi

# ---- Disk and database -------------------------------------------------------------------------
root=$(docker info -f '{{.DockerRootDir}}' 2>/dev/null)
for path in "$root" "$DEPLOY_DIR"; do
  [ -n "$path" ] && [ -e "$path" ] || continue
  use=$(df -P "$path" 2>/dev/null | awk 'NR==2 { gsub("%", "", $5); print $5 }')
  avail=$(df -Ph "$path" 2>/dev/null | awk 'NR==2 { print $4 }')
  [ -n "$use" ] || continue
  if [ "$use" -ge 95 ]; then fail "disk holding $path is ${use}% full ($avail free). SQLite and builds fail on a full disk; free space (docker image prune, old backups)."
  elif [ "$use" -ge 85 ]; then note "disk holding $path is ${use}% full ($avail free)"
  else pass "disk holding $path: ${use}% used, $avail free"; fi
done

db=$(dc exec -T orbit sh -c 'du -ck /data/orbit.db /data/orbit.db-wal 2>/dev/null | tail -n1' 2>/dev/null | awk '{ print $1 }')
if [ -n "$db" ]; then
  if [ "$db" -ge 1048576 ]; then note "database is $((db / 1024)) MB; that is large for one person (backups take longer)"
  else pass "database size: $((db / 1024)) MB"; fi
fi

if [ -d "$DEPLOY_DIR/backups" ]; then
  loose=$(find "$DEPLOY_DIR/backups" -maxdepth 1 -type f \( -perm -004 -o -perm -040 \) 2>/dev/null | head -n1)
  [ -z "$loose" ] || fail "backup readable by other users: $loose. Fix: chmod 600 \"$DEPLOY_DIR\"/backups/*"
  # Names sort by date and time.
  latest=$(find "$DEPLOY_DIR/backups" -maxdepth 1 -name 'orbit-server-backup-*.tgz' 2>/dev/null | sort | tail -n1)
  if [ -n "$latest" ]; then pass "latest backup: $(basename "$latest")"; else note "no backups yet. Run ./backup.sh"; fi
else
  note "no backups yet. Run ./backup.sh"
fi

# ---- Summary -----------------------------------------------------------------------------------
if [ "$FAILS" -gt 0 ]; then
  bad "$FAILS problem(s), $WARNS warning(s)"
  exit 1
fi
[ "$QUIET" = 1 ] || ok "all checks passed ($WARNS warning(s))"
exit 0
