#!/bin/bash
# deploy.sh — deploys Ojos on the VPS as user "deploy-personal" (separate from stealthdebug).
#
# Run by hand from the repository clone (~/ojos):
#   ./deploy.sh                 # latest origin/main
#   DEPLOY_SHA=abc123 ./deploy.sh
#
# Before touching anything it backs up the data volume (scripts/backup-data.sh; SKIP_DATA_BACKUP=1 skips it).
# If anything fails, it goes back to the previous configuration, commit and image.
#
# Needs (see docs/DEPLOY.md):
#   ~/.certs/cloudflare-origin.pem, ~/.certs/cloudflare-origin.key, ~/.certs/cloudflare-pull.pem
#   ~/.env/ojos.env
set -euo pipefail

if [ "$EUID" -eq 0 ]; then
  echo "No lo ejecutes como root: usa el usuario deploy-personal"
  exit 1
fi

if [ -z "${DEPLOY_LOCK_HELD:-}" ]; then
  export DEPLOY_LOCK_HELD=1
  exec flock -o -w 600 -E 75 "$HOME/.deploy.lock" "$0" "$@"
fi

CFG="$HOME/.config/containers"
BACKUP_DIR="$HOME/.config/containers.backup.$(date +%s)"

for f in "$HOME/.certs/cloudflare-origin.pem" "$HOME/.certs/cloudflare-origin.key" "$HOME/.certs/cloudflare-pull.pem" "$HOME/.env/ojos.env"; do
  [ -f "$f" ] || { echo "Falta $f (docs/DEPLOY.md)"; exit 1; }
done

PREV_COMMIT=${DEPLOY_PREV_COMMIT:-$(git rev-parse HEAD)}
PREV_IMAGE=$(podman image inspect --format '{{.Id}}' localhost/ojos-api:latest 2>/dev/null || true)

if [ -d "$CFG" ]; then
  cp -a "$CFG" "$BACKUP_DIR"
  echo "Copia de la configuración en $BACKUP_DIR"
fi

rollback() {
  trap - ERR
  echo "ERROR: el despliegue ha fallado. Volviendo al estado anterior..."
  git checkout -q --detach "$PREV_COMMIT" || echo "AVISO: no se pudo volver al commit $PREV_COMMIT"
  if [ -n "$PREV_IMAGE" ]; then podman tag "$PREV_IMAGE" localhost/ojos-api:latest || true; fi
  if [ -d "$BACKUP_DIR" ]; then
    rm -rf "$CFG"
    mv "$BACKUP_DIR" "$CFG"
    systemctl --user daemon-reload || true
    systemctl --user restart ojos-pod.service || true
    echo "Vuelta atrás completada (commit ${PREV_COMMIT:0:7})."
  fi
  exit 1
}
trap rollback ERR

git fetch --quiet origin main
git checkout -q --detach "${DEPLOY_SHA:-origin/main}"
echo "Commit $(git rev-parse --short HEAD) (antes: ${PREV_COMMIT:0:7})."

# If deploy.sh has changed, continue with the new version
if [ -z "${DEPLOY_REEXEC:-}" ] && ! git diff --quiet "$PREV_COMMIT" HEAD -- deploy.sh; then
  echo "deploy.sh ha cambiado: sigo con la versión nueva."
  trap - ERR
  rm -rf "$BACKUP_DIR"
  export DEPLOY_REEXEC=1 DEPLOY_PREV_COMMIT="$PREV_COMMIT"
  exec "$0" "$@"
fi

if [ -n "${SKIP_DATA_BACKUP:-}" ]; then
  echo "AVISO: SKIP_DATA_BACKUP: despliegue sin copia de los datos."
elif podman volume exists ojos-data; then
  ./scripts/backup-data.sh
fi

# --- Configuration --------------------------------------------------------------------------------
rm -rf "$CFG"
mkdir -p "$CFG"/{certs,nginx,env,systemd}
chmod -R 700 "$CFG"

cp "$HOME"/.certs/* "$CFG/certs/"
cp ./nginx/nginx.conf "$CFG/nginx/"
if ! ./nginx/cloudflare-ip-sync.sh; then
  if [ -f "$BACKUP_DIR/nginx/cloudflare" ]; then
    cp "$BACKUP_DIR/nginx/cloudflare" "$CFG/nginx/cloudflare"
    echo "AVISO: no se pudieron descargar las IP de Cloudflare; uso las del despliegue anterior."
  else
    echo "ERROR: no se pudieron descargar las IP de Cloudflare y no hay lista anterior."
    false
  fi
fi
cp "$HOME/.env/ojos.env" "$CFG/env/"
chmod 600 "$CFG"/certs/* "$CFG"/nginx/* "$CFG"/env/*

cp ./services/* "$CFG/systemd/"
chmod 600 "$CFG"/systemd/*
echo "Configuración copiada."

# --- Image ----------------------------------------------------------------------------------------
podman build --build-arg SECURITY_REFRESH="$(date +%G-W%V)" -t ojos-api:latest ./server/
echo "Imagen localhost/ojos-api:latest construida."

mkdir -p "$HOME/.config/systemd/user"
sed "s|@REPO@|$PWD|g" ./systemd/ojos-backup.service > "$HOME/.config/systemd/user/ojos-backup.service"
install -m 644 ./systemd/ojos-backup.timer "$HOME/.config/systemd/user/ojos-backup.timer"

systemctl --user daemon-reload
systemctl --user enable --now ojos-backup.timer
systemctl --user restart ojos-pod.service
echo "Pod ojos arrancado."

# --- Check ----------------------------------------------------------------------------------------
for i in $(seq 1 30); do
  if podman exec ojos-api node -e "fetch('http://127.0.0.1:4001/api/v1/health').then(r=>process.exit(r.ok?0:1),()=>process.exit(1))" 2>/dev/null \
     && [ "$(podman container inspect --format '{{.State.Running}}' ojos-nginx 2>/dev/null)" = "true" ]; then
    echo "Ojos responde."
    trap - ERR
    rm -rf "$BACKUP_DIR"
    ls -dt "$HOME"/.config/containers.backup.* 2>/dev/null | tail -n +4 | xargs -r rm -rf
    podman image prune -f >/dev/null || true
    echo "Despliegue terminado: $(git rev-parse --short HEAD)"
    exit 0
  fi
  sleep 2
done
echo "Ojos no responde tras 60 s"
podman logs --tail 50 ojos-api || true
podman logs --tail 50 ojos-nginx || true
false
