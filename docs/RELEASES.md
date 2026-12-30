# Publicar firmware y app

La clave privada de publicación está **solo en tu ordenador**. Si alguien entrara en el servidor no podría publicar
nada, porque la app comprueba la firma con la clave pública que lleva dentro.

## Una vez

```bash
node tools/release/sign-release.js keygen ~/.ojos-release      # crea release-private.pem (guárdala bien)
```

La clave pública que imprime va en:

- `RELEASE_PUBLIC_KEY` de `~/.env/ojos.env` en el VPS;
- `android/app/src/main/res/values/release.xml` (la app). Si la cambias, hay que instalar a mano una vez la app nueva.

## Cada publicación

```bash
# Firmware: el .zip de OTA (versión X.Y.Z; el versionCode se calcula solo: 2.1.0 → 20100)
node tools/release/sign-release.js sign --key ~/.ojos-release/release-private.pem \
  --kind firmware --version 2.1.0 --file ojos2_ota.zip --notes "Regalos y reencuentro"

# App: el APK firmado con el mismo certificado de siempre; --code es su versionCode
node tools/release/sign-release.js sign --key ~/.ojos-release/release-private.pem \
  --kind app --version 2.2.0 --code 9 --file ojos-app.apk
```

Cada orden crea `<archivo>.release.json`. En el panel (`/admin/` → Publicaciones) sube el archivo y su
`.release.json`. El servidor comprueba la firma, el tamaño, el hash y que la versión sea mayor que la última, y avisa a
todos. Las apps lo descargan en la siguiente consulta:

- **App**: se instala al entrar en Ojos. La primera vez Android pide permiso para instalar apps. Desde Android 12, una
  vez que Ojos se ha actualizado a sí misma, las siguientes actualizaciones ya no piden confirmación.
- **Firmware**: se instala solo por Bluetooth en cuanto el llavero está conectado con la app abierta.

En los dos casos, la copia del móvil se borra después.
