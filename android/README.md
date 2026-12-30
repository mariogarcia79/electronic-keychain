# App Ojos (Android)

Kotlin con arquitectura hexagonal, solo el SDK de Android y kotlinx-coroutines (sin AndroidX ni XML de vistas).

```
domain/        Modelo, ojos (EyesAnimator + MonoCanvas: copia exacta de eyes.cpp y Adafruit GFX), imágenes 1 bit, puertos
application/   KeychainService (conexión USB/Bluetooth, memes, ajustes, OTA, vinculación), FirmwareFiles, memes
adapter/
  inbound/ui/  MainActivity y pantallas: Inicio, Ajustes, Vincular, hojas de meme
  outbound/
    protocol/  Tramas y cliente del protocolo (igual por USB y por Bluetooth)
    usb/       USB host CDC (XIAO, VID 0x2886)
    ble/       GattClient, enlace cifrado con el llavero, DFU legacy de Nordic (LegacyDfu) y búsqueda del cargador
    media/     Decodificar imágenes y GIF
    prefs/     SharedPreferences
```

- Compilar: `./gradlew assembleDebug`, o sin Gradle `tools/offline-build/build.sh` (ver variables en el script).
- Pruebas JVM: `tools/offline-build/test.sh` (la del simulador necesita `make -C ../firmware/host` y
  `OJOS_SIM=../firmware/host/ojos_sim`).
- `src/test/resources/eyes_golden.bin` lo genera `firmware/host/eyes_golden`: si se cambian los ojos en el firmware,
  hay que regenerarlo y portar el cambio a `EyesAnimator.kt`.

## Editor (2.3.0)

- `domain/imaging/Segmenter.kt`: quita el fondo sin redes neuronales: suaviza, saca los bordes (Sobel), mide el
  color del borde de la foto y rellena desde fuera todo lo que se parece al fondo sin cruzar un contorno. Lo que
  queda son las figuras; se pueden rellenar y el fondo pasa a negro o blanco. También da los contornos del estilo
  «Dibujo».
- `ContentComposer.composeImage`: segmenta la imagen recortada (no las bandas del encuadre), aplica el fondo y el
  estilo (`PHOTO` difusión de error, `DOTS` trama ordenada Bayer 4x4, `CONTRAST` umbral, `DRAWING` contornos).
- Textos: `TextSize` (14, 22 y 34 px), `TextStyle` (negrita, cursiva, subrayado). Si cabe quieto es una imagen
  fija; si no, una línea que se desplaza. En el llavero se guardan como memes con el nombre `txt:...`
  (`domain/model/TextItems.kt`), y la pestaña «Texto» los separa de los memes.
- Regalos de prueba del panel: `ReleaseVerifier.openAdminGift` comprueba la firma del administrador.

## Nube (opcional, desde 2.2.0)

Si `cdn.stealthdebug.org` responde, la app pide un nombre (sin usuario ni contraseña) y ofrece:

- enlazarse con la pareja mediante un enlace;
- enviar regalos (imagen, GIF o texto) cifrados de extremo a extremo;
- recibir los regalos, que esperan en el móvil hasta conectar el llavero y allí salen con la animación de la estrella;
- actualizaciones firmadas de la app y del firmware, que se instalan solas.

Si el servidor no existe o no responde, todo lo demás funciona igual.

- Código: `domain/cloud`, `application/CloudService.kt`, `application/CloudSync.kt`, `adapter/outbound/cloud`,
  `adapter/inbound/background/CloudJobService.kt`, `adapter/inbound/ui/CloudUi.kt`.
- Clave pública de publicación: `app/src/main/res/values/release.xml` (ver `docs/RELEASES.md`).
- Pruebas: vectores comunes con el servidor (`test-vectors/`) y `CloudEndToEndTest`, que levanta el servidor real
  (`tools/e2e/server.js`) y hace alta, enlace, regalos, «no cabe», firmware y un enlace manipulado.
