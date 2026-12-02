#!/usr/bin/env bash
# Upgrade Orbit Server: back up, optionally pull the latest code, rebuild and restart orbit, check health.
#
#   ./upgrade.sh             back up, rebuild from the code you have checked out, restart orbit
#   ./upgrade.sh --pull      also run `git pull --ff-only` first
#   ./upgrade.sh --no-backup skip the backup (not recommended)
#
# Database migrations run by themselves on the first start and only add tables and columns, but
# take the backup anyway: it is the only way back. Caddy is left alone (its image is pinned).
set -euo pipefail

# shellcheck source=lib.sh
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

PULL=0 BACKUP=1
while [ $# -gt 0 ]; do
  case $1 in
    --pull) PULL=1; shift ;;
    --no-backup) BACKUP=0; shift ;;
    -h|--help) sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown option: $1 (see --help)" ;;
  esac
done

require_docker
[ -f "$ENV_FILE" ] || die "deploy/.env not found. Run ./install.sh first."

if [ "$BACKUP" = 1 ]; then
  if [ -n "$(orbit_container)" ]; then "$DEPLOY_DIR/backup.sh"; else warn "no orbit container yet, so nothing to back up"; fi
fi

if [ "$PULL" = 1 ]; then
  have git || die "git is not installed"
  say "Pulling the latest code..."
  git -C "$DEPLOY_DIR/.." pull --ff-only
fi

if [ "$(env_get ORBIT_DOCKERFILE)" = Dockerfile.prebuilt ]; then
  warn "ORBIT_DOCKERFILE=Dockerfile.prebuilt: the image packages server/build/install/orbit-server as it is now. Run ./gradlew :server:installDist first if you have not."
fi

say "Rebuilding and restarting orbit..."
dc up -d --build orbit

say "Waiting for the health check..."
if wait_health 180; then
  ok "Orbit Server is up"
else
  bad "Orbit Server did not answer /health within 3 minutes. Recent log lines:"
  dc logs --tail 40 orbit >&2 || true
  die "restore the backup if needed (docs/server.md, Backups), then run ./doctor.sh"
fi
"$DEPLOY_DIR/doctor.sh" --quiet || warn "doctor found problems; see above"
