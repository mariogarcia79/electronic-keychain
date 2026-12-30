# Despliegue en el VPS

Ojos se despliega en el mismo VPS que stealthdebug, pero **separado**:

- Va con su propio usuario de Linux (`deploy-personal`), así que tiene su propio Podman sin root, sus propios quadlets y su
  propio systemd de usuario.
- Tiene su propio nginx dentro de su pod, publicado en el puerto **8001** del VPS.
- Cloudflare manda `cdn.stealthdebug.org` a ese puerto.

> **Por qué un usuario aparte.** El `deploy.sh` de stealthdebug borra `~/.config/containers` entero en cada
> despliegue. Con el mismo usuario, cada despliegue del blog se llevaría por delante los quadlets de Ojos. Con un
> usuario aparte, ninguno puede tocar al otro, y mover Ojos a otro VPS es copiar este repositorio y el volumen.

## 1. Usuario y sistema (como root, una vez)

```bash
useradd -m -s /bin/bash deploy-personal
loginctl enable-linger deploy-personal            # sus servicios arrancan sin sesión abierta
grep deploy-personal /etc/subuid /etc/subgid      # useradd suele crear los rangos; si no: usermod --add-subuids/--add-subgids
```

Opcional pero recomendable: en el cortafuegos, deja el 8001 abierto solo a las IP de Cloudflare
(`https://www.cloudflare.com/ips/`). nginx ya rechaza cualquier conexión sin el certificado de Cloudflare.

## 2. Cloudflare

1. DNS: registro `cdn` (A/AAAA a la IP del VPS) **con proxy** (nube naranja).
2. Rules → **Origin Rules** → nueva regla: *Hostname equals `cdn.stealthdebug.org`* → **Destination Port: 8001**.
3. SSL/TLS: modo **Full (strict)** y **Authenticated Origin Pulls** activado (ya lo están para stealthdebug).
4. Certificado de origen: el de stealthdebug vale si cubre `*.stealthdebug.org` (los de Cloudflare suelen incluir
   el dominio y el comodín). Si no, crea uno nuevo para `cdn.stealthdebug.org` en SSL/TLS → Origin Server.

## 3. Como usuario `deploy-personal`

```bash
sudo -iu deploy-personal
git clone https://github.com/mariogarcia79/ojos ~/ojos
mkdir -p ~/.certs ~/.env && chmod 700 ~/.certs ~/.env
# Certificados (los mismos nombres que en stealthdebug):
#   ~/.certs/cloudflare-origin.pem, ~/.certs/cloudflare-origin.key, ~/.certs/cloudflare-pull.pem
cp ~/ojos/server/ojos.env.example ~/.env/ojos.env && chmod 600 ~/.env/ojos.env
```

Credenciales del panel (contraseña + TOTP de Aegis):

```bash
cd ~/ojos && podman build -t ojos-api:latest ./server
podman run --rm -it localhost/ojos-api:latest node dist/cli/adminInit.js
```

Pega en `~/.env/ojos.env` las dos líneas que imprime (`ADMIN_PASSWORD_HASH`, `ADMIN_TOTP_SECRET`). Rellena también:

- `RELEASE_PUBLIC_KEY`: ver [RELEASES.md](RELEASES.md).
- `ANDROID_CERT_SHA256`: la huella del certificado de la app (`keytool -printcert -jarfile ojos-app.apk`, línea
  SHA256, con los dos puntos), para que Android abra los enlaces de pareja directamente con la app.
- `ADMIN_ALLOWED_IPS`: opcional; si la pones, el panel solo existe para esas IP.

## 4. Desplegar

```bash
cd ~/ojos && ./deploy.sh
```

El script:

1. Copia los datos del volumen.
2. Copia la configuración, los certificados y los quadlets a `~/.config/containers`.
3. Construye la imagen y reinicia el pod.
4. Comprueba que responde y, si algo falla, vuelve atrás.

Después, `https://cdn.stealthdebug.org/admin/`.

Útil:

```bash
systemctl --user status ojos-pod.service
podman logs -f ojos-api
podman logs -f ojos-nginx
./scripts/backup-data.sh       # copia a mano (también cada noche con ojos-backup.timer)
```

## Recursos

El VPS tiene 1 GB de RAM: la API está limitada a 256 MB y nginx a 64 MB (`PodmanArgs` en los quadlets). Todo vive
en el volumen `ojos-data`:

- Cuentas y parejas.
- Avisos (60 días como mucho).
- Sobres de regalos, que se borran al descargarlos o a los 30 días.
- Publicaciones.

El total tiene un tope configurable (`STORAGE_MAX_BYTES`, 2 GB por defecto).
