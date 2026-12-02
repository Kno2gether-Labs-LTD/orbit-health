#!/usr/bin/env bash
# Back up Orbit Server's data volume to deploy/backups/orbit-server-backup-<date-time>.tgz.
#
#   ./backup.sh            stop orbit, archive the volume, start orbit again
#   ./backup.sh --dir DIR  write the archive to DIR instead of deploy/backups
#
# The archive holds your health data, master.key (which decrypts the saved model API key) and the
# TLS key. It is written by this shell, not by a container, so it belongs to you (the user who ran
# sudo, if you did) and is mode 600 inside a mode 700 folder. An archive written from inside a
# container would be root-owned and world-readable. Encrypt it before you copy it anywhere.
set -euo pipefail

# shellcheck source=lib.sh
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

OUT_DIR="$DEPLOY_DIR/backups"
while [ $# -gt 0 ]; do
  case $1 in
    --dir) [ $# -ge 2 ] || die "--dir needs a value"; OUT_DIR=$2; shift 2 ;;
    -h|--help) sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown option: $1 (see --help)" ;;
  esac
done

require_docker
[ -f "$ENV_FILE" ] || die "deploy/.env not found. Run ./install.sh first."

cid=$(orbit_container)
[ -n "$cid" ] || die "no orbit container found for this deploy. Is Orbit Server installed here?"
volume=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Name}}{{end}}{{end}}' "$cid")
image=$(docker inspect -f '{{.Image}}' "$cid")
[ -n "$volume" ] || die "the orbit container has no /data volume"

umask 077
mkdir -p "$OUT_DIR"
chmod 700 "$OUT_DIR"
file="$OUT_DIR/orbit-server-backup-$(date +%Y%m%d-%H%M%S).tgz"
tmp="$file.partial"

was_running=$(docker inspect -f '{{.State.Running}}' "$cid")
restart() { if [ "$was_running" = true ]; then dc start orbit >/dev/null; fi; }
cleanup() { rm -f "$tmp"; restart; }
trap cleanup EXIT

if [ "$was_running" = true ]; then
  say "Stopping orbit for a consistent copy of the database..."
  dc stop orbit >/dev/null
fi

# tar runs in a throwaway container from the server's own image, as its unprivileged user (uid 10001,
# the owner of /data), with no network, and streams to this shell, which writes the file.
docker run --rm --network none --entrypoint tar -v "$volume:/data:ro" "$image" -czf - -C /data . > "$tmp"
gzip -t "$tmp" || die "the archive is damaged; nothing was kept"
mv "$tmp" "$file"
chmod 600 "$file"
if [ "$(id -u)" = 0 ] && [ -n "${SUDO_USER:-}" ]; then
  chown "$SUDO_USER" "$OUT_DIR" "$file"
fi

trap - EXIT
restart
[ "$was_running" = true ] && say "orbit started again."
ok "backup written: $file ($(du -h "$file" | cut -f1), mode 600)"
say "It contains master.key and your health data: encrypt it (for example with age) before copying it off this machine."
