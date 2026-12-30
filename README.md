# Ojos — llaveros de pareja

Dos llaveros (XIAO nRF52840 Sense + OLED de 0,96") con ojos animados: tristes cuando estáis lejos y felices
cuando os encontráis. Cada llavero se vincula con el móvil de su dueño, y desde la app **Ojos** se suben memes, se
cambian los ojos y los ajustes, y se actualiza el firmware.

Con el servidor opcional en `cdn.stealthdebug.org` además podéis **enviaros regalos** (imágenes, GIF y texto) que
aparecen en el llavero de la otra persona con una animación, y las **actualizaciones** de firmware y de la app llegan
solas. Si el servidor no existe o no responde, la app funciona exactamente igual que sin él. Desde el panel de
administración se pueden enviar **regalos de prueba** a cualquier cuenta.

En la app, el inicio tiene un selector **En el llavero: Ojos / Imagen fija / Carrusel** y dos pestañas, **Memes** y
**Texto**. Las imágenes se editan antes de subirlas o enviarlas (estilo Foto, Trama, Contraste o Dibujo; quitar el
fondo detectando el contorno de las figuras y dejarlo oscuro o claro; rellenar las figuras; encuadre; invertir) y
los textos admiten tres tamaños, negrita, cursiva y subrayado. Lo que se sube se pone en la pantalla al momento, y el llavero
pasa de unos ojos a una imagen o un texto (o al siguiente del carrusel) con una transición corta en la que las
dos pantallas siguen animándose mientras se funden. Todos los textos se parten en líneas al llegar al borde; si
no caben, suben poco a poco. Al moverlo, los ojos tienen inercia (se quedan atrás y vuelven despacio al centro, también acercándose o alejándose); si lo agitas con fuerza, se marean. La app simula la
pantalla tal cual: 128 × 64 píxeles iguales y las líneas finas que se ven entre ellos en la OLED real.

El llavero nunca queda a medias: una subida cortada no deja nada, los ajustes sobreviven a un corte de batería y
una actualización de firmware cortada se reinstala sola (ver [Integridad](firmware/docs/PROTOCOL.md#integridad)).

El código (identificadores, comentarios, pruebas y mensajes internos) está en inglés; todo lo que ve quien usa los
llaveros, la app o el panel está en español.

![Estilos y animaciones de los ojos](firmware/docs/eyes_gallery.png)

## Estructura

```
firmware/ojos/          Sketch de Arduino del llavero (C++)
firmware/host/          Pruebas y simulador en el PC: protocolo, ojos, regalo, reencuentro, agitado
firmware/docs/          Protocolo USB/Bluetooth y actualización por Bluetooth
android/                App Android «Ojos» (Kotlin, arquitectura hexagonal, sin AndroidX)
server/                 Servidor (Node 24 + TypeScript + Express, arquitectura hexagonal)
server/public/          Panel de administración y página del enlace de pareja
services/               Quadlets de Podman (pod, red, volumen y contenedores)
nginx/                  Nginx propio del pod (TLS de Cloudflare, puerto 8001 del VPS)
systemd/                Copia diaria de los datos
scripts/                Copia de seguridad del volumen
deploy.sh               Despliegue manual en el VPS (con vuelta atrás si falla)
tools/release/          Firma de publicaciones de firmware y app (en tu ordenador, no en el servidor)
tools/test-vectors/     Generadores de los vectores criptográficos comunes
tools/e2e/              Servidor de pruebas para la prueba de extremo a extremo de la app
test-vectors/           Vectores comunes (Java/Android ↔ Node) y una publicación firmada de prueba
hardware/carcasa-v5/    Carcasa impresa en 3D
docs/                   Arquitectura, API, criptografía, despliegue, publicaciones y seguridad
```

## Documentación

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): piezas, capas y flujos.
- [docs/CRYPTO.md](docs/CRYPTO.md): identidad, enlace de pareja, cifrado de regalos y firmas.
- [docs/API.md](docs/API.md): API REST.
- [docs/DEPLOY.md](docs/DEPLOY.md): puesta en marcha en el VPS, junto a stealthdebug pero separado.
- [docs/RELEASES.md](docs/RELEASES.md): cómo publicar firmware y app.
- [SECURITY.md](SECURITY.md): modelo de amenazas y medidas.
- [firmware/docs/PROTOCOL.md](firmware/docs/PROTOCOL.md): protocolo del llavero.

## Pruebas

Todo se ha hecho con pruebas primero (TDD).

```bash
# Servidor (109 pruebas: dominio, casos de uso, HTTP, panel, persistencia, seguridad)
cd server && npm ci && npm test

# Firmware en el PC (simulador del protocolo, animación de regalo, regla de los 10 minutos, integridad, transiciones
# y presentador: la misma secuencia que loop() tiene que dar una animación visible)
make -C firmware/host test

# App (pruebas JVM; incluye la prueba de extremo a extremo contra el servidor real si hay node y server/dist)
cd server && npm run build && cd ..
OJOS_SIM=firmware/host/ojos_sim android/tools/offline-build/test.sh
# o con Gradle desde Android Studio: ./gradlew test
```

## Compilar

- **Firmware**: Arduino con el núcleo «Seeed nRF52 Boards» 1.1.13, placa *Seeed XIAO nRF52840 Sense*. Abre
  `firmware/ojos/ojos.ino`. El `.uf2` se copia a la unidad `XIAO-SENSE`; el `.zip` de OTA se publica en el panel.
- **App**: Android Studio (`android/`) o `android/tools/offline-build/build.sh` sin Gradle.
  Las actualizaciones solo se instalan solas si el APK nuevo está firmado con **el mismo certificado** que el instalado.
- **Servidor**: `cd server && npm ci && npm run build && npm start` (en producción, con `deploy.sh`).
