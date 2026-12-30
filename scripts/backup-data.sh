#!/bin/bash
# Backup of the Ojos data volume into ~/backups (the last 7 are kept).
# Gifts are end-to-end encrypted; the rest is names, public keys and signed releases.
# Restore:  systemctl --user stop ojos-pod.service && podman volume import ojos-data <file.tar> && systemctl --user start ojos-pod.service
set -euo pipefail
umask 077
DIR="$HOME/backups"
mkdir -p "$DIR"
OUT="$DIR/ojos-data-$(date +%Y%m%d-%H%M%S).tar"
podman volume export ojos-data --output "$OUT"
echo "Copia de los datos: $OUT ($(du -h "$OUT" | cut -f1))"
ls -t "$DIR"/ojos-data-*.tar | tail -n +8 | xargs -r rm -f
