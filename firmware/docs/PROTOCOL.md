# Protocolo Ojos 2

El mismo protocolo de tramas va por **USB** (puerto serie CDC, 115200 8N1) y por **Bluetooth**
(servicio propio, cifrado). La app no distingue el canal.

## Trama

```
A5 5A | cmd | seq | len (u16 LE) | payload (len bytes, máx. 4096) | CRC16 (u16 LE)
```

- CRC-16/CCITT-FALSE (polinomio 0x1021, inicial 0xFFFF) de `cmd seq len payload`.
- La respuesta lleva `cmd | 0x80`, el mismo `seq` y un primer byte de estado:
  `0` OK, `1` CRC, `2` orden desconocida, `3` argumentos, `4` sin espacio, `5` no existe,
  `6` error de flash, `7` estado incorrecto, `8` demasiados memes, `9` batería baja para actualizar.
- Por Bluetooth una trama llega en varios paquetes; si pasan 2 s a medias se descarta.
- Si una petición o su respuesta se pierde (3 s sin respuesta, o respuesta `1` CRC), la app la repite hasta dos
  veces con un `seq` nuevo antes de dar la conexión por rota. Repetir es seguro: un bloque `DATA` ya escrito se
  confirma sin escribirlo otra vez; si se repite `COMMIT` y responde `7`, la app mira la lista y, si el meme está
  con su tamaño, lo da por guardado; si se repite `DELETE` y responde `5`, ya estaba borrado. `ENTER_DFU` no se repite.
- Al subir un meme o un texto, la app lo pone después como imagen fija (`SET_KCONFIG` con `show = 1` y su id).

## Batería

- Regulador DC/DC del nRF52840 (REG1) en vez del lineal (`USE_DCDC` en `config.h`).
- Micrófono de la Sense sin alimentación (P1.10 a nivel bajo); giroscopio apagado; acelerómetro en bajo consumo a
  12,5 Hz (104 Hz solo con los ojos en pantalla, para su inercia); memoria QSPI en reposo profundo a los 1,5 s sin uso; pantalla apagada fuera de los 20 s de uso.
- La app pide al Bluetooth intervalos cortos solo mientras envía algo; el resto del tiempo, el modo equilibrado.
- NFC: el periférico NFCT del nRF52840 está apagado mientras nadie lo arranca, y este firmware no lo arranca.
- LIST y HELLO salen de una copia en memoria (se renueva al guardar o borrar): recorrer la flash en cada petición
  paraba la pantalla unas décimas.

## Integridad

- **Subidas**: el meme se escribe en `/i/tmp.bin` y solo al `COMMIT` (con su CRC32 comprobado) se renombra a su
  nombre definitivo, en una sola operación atómica de LittleFS. Si se pierde el enlace que abrió la subida
  (Bluetooth desconectado, USB desenchufado o puerto cerrado) o pasan 20 s sin bloques, el firmware la aborta y
  borra el archivo temporal: la lista de memes queda exactamente igual. Al arrancar se borra cualquier resto.
- **Ajustes** (`/ojos2.cfg` en la flash interna): `SET_KCONFIG` se aplica en pantalla y se responde al momento;
  el archivo se escribe después, desde una tarea aparte, 1,5 s después del último cambio (5 s como mucho si los
  cambios no paran), así la pantalla no espera a la flash ni se congela. Se escriben en `/ojos2.cfg.tmp` y se
  renombran encima: un corte de batería en cualquier momento deja la versión vieja o la nueva, nunca ninguna
  (antes se perdía el ID del llavero y con él el vínculo y la pareja). Un corte justo después de cambiar algo
  pierde solo ese último cambio. Antes de entrar en modo actualización o de apagarse por batería se guarda lo
  pendiente.
- **Firmware**: el cargador (Adafruit OTAFIX) es de **un solo banco**: va sobrescribiendo el firmware viejo mientras
  recibe el nuevo, y solo lo marca válido si pasa el CRC del init packet. Un firmware a medias nunca arranca: el
  llavero se queda esperando en modo actualización. Por eso:
  - `ENTER_DFU` se rechaza con `9` si no hay USB y la batería está por debajo de 3,70 V;
  - la app guarda una copia del firmware antes de empezar y no la borra hasta que el llavero vuelve a contestar
    con un firmware normal. Si la actualización se corta, al volver a tener el llavero cerca lo encuentra en el
    cargador y reinstala el firmware sola («La última actualización se cortó. Reinstalando el firmware…»).
  - Si no hay móvil a mano, también se recupera por USB: doble pulsación de reset y copiar `ojos2.uf2`.
- Todos los números van en little endian.

## Órdenes

| cmd | Nombre | Petición | Respuesta (tras el estado) |
|-----|--------|----------|----------------------------|
| 01 | HELLO | — | protocolo u8 (=3; 3 añade el texto vertical), ancho u16, alto u16, total u32, usado u32, máx. memes u16, memes u16, máx. fotogramas u16, máx. ancho de texto u16, versión (u8 + texto), **ID del llavero u32, ID de pareja u32** |
| 02 | LIST | — | n u16 y por meme: id u16, tipo u8, ancho u16, alto u16, fotogramas u16, tamaño u32, nombre (u8 + texto) |
| 03 | BEGIN | tipo u8, ancho u16, alto u16, fotogramas u16, velocidad u16, tamaño u32, nombre | id u16 |
| 04 | DATA | offset u32 + datos | — |
| 05 | COMMIT | CRC32 u32 de los datos | — |
| 06 | DELETE | id u16 (0xFFFF = todos) | — |
| 09 | STATUS | — | KStatus (16 bytes) |
| 0A | GET_KCONFIG | — | KConfig (12 bytes) |
| 0B | SET_KCONFIG | KConfig | — (se aplica al momento y se guarda en segundo plano) |
| 0C | TEST_MOOD | ánimo u8 (0 triste, 1 feliz, 2 cansado, 3 mareado), segundos u8 | — |
| 0D | READ | id u16, offset u32, longitud u16 (≤ 2048) | datos (para las miniaturas) |
| 0E | UNPAIR | — | — (el llavero olvida al móvil al desconectarse) |
| 0F | ENTER_DFU | — | — (tras responder se reinicia en el cargador, modo OTA) |
| 10 | WAKE | — | — (enciende la pantalla con la animación de despertar) |
| 11 | SHOW_GIFT | id u16 | — (regalo: estrella que crece girando, explota y descubre ese meme; se ve 10 s). NOT_FOUND si no existe |

Solo encienden la pantalla las órdenes que cambian lo que se ve (COMMIT, DELETE, SET_KCONFIG, TEST_MOOD, WAKE, SHOW_GIFT);
la app pregunta STATUS cada pocos segundos sin despertarlo.

Formato de un meme: animación = retardos u16 por fotograma y luego los fotogramas; cada fotograma 128x64 a
1 bit (filas de arriba abajo, MSB a la izquierda, 1024 bytes).

Tipos (`tipo u8`): `0` imagen fija, `1` animación, `2` línea de texto más ancha que la pantalla que se desplaza a la
izquierda, `3` **texto vertical** (protocolo 3): 128 de ancho y de 65 a 1024 filas, un solo mapa de bits y una
velocidad en píxeles por segundo. Es texto partido en líneas que no cabe en 64 filas: el llavero enseña el
principio 1,5 s, lo sube, deja 32 filas en blanco tras el final y el principio vuelve a entrar por abajo hasta
quedar arriba otra vez (`vscrollOffset` en `ItemFormat.h`; la app usa la misma fórmula en su vista previa).
La app parte siempre los textos en líneas al llegar al borde; a un llavero con protocolo 2 le manda la línea
horizontal de antes. Las miniaturas de un texto vertical son sus primeros 1024 bytes (las 64 primeras filas).

## Ojos y movimiento

Con el acelerómetro (`motion.h`): los ojos tienen inercia, como algo ligero flotando dentro de la
pantalla (solo los ojos: memes y textos no se mueven). Tienden a quedarse donde están: con un tirón a la derecha se
quedan atrás (a la izquierda de la pantalla) y, al pararlo, vuelven despacio al centro, sin rebotar ni pasarse al otro
lado (solo cruzan si de verdad se mueve en sentido contrario). Lo lejos que van sigue a la velocidad del llavero. Igual arriba y abajo, y en el eje perpendicular a la pantalla: acercándolo de golpe a la cara se quedan atrás,
más hondos, y se ven hasta un 12 % más pequeños; alejándolo, más grandes. La gravedad se resta (media lenta), así que
tenerlo inclinado no los desplaza. Mientras se ven los ojos el acelerómetro va a 104 Hz con su filtro paso bajo
interno (ODR/9, unos 11,6 Hz) y se lee 50 veces por segundo; con la pantalla apagada o con memes vuelve a 12,5 Hz.
Los ejes y signos se ajustan en `config.h` (`FLOAT_SWAP_XY`, `FLOAT_SIGN_X/Y/Z`). Agitado con fuerza 1,5 s seguidos se
marean, sea cual sea su ánimo, con la animación elegida en «Cuando los agitas mucho» (`dizzyAnim`, byte 11 de
KConfig): `0` espirales, `1` tambaleo (medio dormidos, pupilas a la deriva), `2` estrellitas girando encima, `3`
bizcos. Cada una tiene su versión para cada estilo de ojos: solo el estilo «con pupila» lleva pupilas (espiral negra
dentro del ojo, pupilas a la deriva, girando o juntándose hacia la nariz); en los demás el mareo se hace con la propia
forma del ojo (el ojo se convierte en una espiral blanca con su forma, se aplasta y estira como gelatina, o los ojos
enteros se juntan hacia la nariz y suben y bajan a destiempo). Los párpados son planos, nunca inclinados hacia la
nariz (parece enfado). `dizzy_test` lo comprueba con los cuatro estilos. Siguen mareados 4 s después de parar y luego vuelven a su ánimo. `TEST_MOOD 3` lo prueba. La app tiene la misma animación (`EyesAnimator.setDizzy/setFloat`,
comprobada píxel a píxel con `eyes_golden`). Si la placa va girada en la carcasa, los ejes se ajustan con
`FLOAT_SWAP_XY`, `FLOAT_SIGN_X` y `FLOAT_SIGN_Y` en `config.h`.

### KConfig (12 bytes)

| byte | campo | valores |
|------|-------|---------|
| 0 | qué enseña | 0 ojos, 1 un meme, 2 carrusel |
| 1-2 | meme | id para "un meme" |
| 3-4 | intervalo | segundos por meme en el carrusel (2-3600) |
| 5 | brillo | contraste de la OLED 0-255 |
| 6 | movimiento | sensibilidad al agitarlo 1 (poca) - 10 (mucha), por defecto 4; ver `shake.h` |
| 7 | estilo de ojos | 0 clásicos, 1 redondos, 2 alargados, 3 con pupila |
| 8 | animación feliz | 0 sonrisa, 1 corazones, 2 estrellas, 3 brillos |
| 9 | animación triste | 0 lágrimas, 1 lluvia, 2 suspiros, 3 nube |
| 10 | opciones | bit 1: girar 180° |
| 11 | reservado | 0 |

### KStatus (16 bytes)

| byte | campo |
|------|-------|
| 0 | ánimo (0 triste, 1 feliz, 2 cansado) |
| 1 | banderas: 1 juntos, 2 lejos, 4 USB, 8 cargando, 16 batería baja, 32 IMU ok, 64 OLED ok, 128 despierto (pantalla encendida) |
| 2-5 | segundos sin verse (0 si están juntos; 0xFFFFFFFF si no se han visto desde que arrancó) |
| 6-7 | batería en mV |
| 8 | batería en % |
| 9 | última señal de la pareja (dBm, con signo) |
| 10-13 | segundos encendido |
| 14-15 | reservado |

## Bluetooth

UUID base `e3a0XXXX-6d2f-4b8e-a1c7-0f4b2d9c5e71`:

| UUID | Característica | Permisos |
|------|----------------|----------|
| e3a00010 | servicio | |
| e3a00011 | RX: móvil → llavero (write / write without response, ≤ 244 bytes) | cifrado con MITM |
| e3a00012 | TX: llavero → móvil (notify) | cifrado con MITM |
| e3a00013 | ID del llavero (u32, lectura) | abierto |

**Anuncio** (datos de fabricante, ID 0xFFFF): `'O' 'J' 0x02 | pareja u32 | llavero u32`. Los dos llaveros de una
pareja llevan el mismo ID de pareja (`COUPLE_ID` en `config.h`) y cada uno un ID de llavero aleatorio. Un llavero se
pone feliz cuando oye el mismo ID de pareja con otro ID de llavero y la señal pasa de −72 dBm (sale a −84 dBm o
tras 20 s sin oírlo). Mientras el móvil está conectado se sigue anunciando (sin admitir conexiones), para que la
pareja lo siga viendo.

**Un solo dueño.** El emparejamiento usa un PIN de 6 cifras que sale siempre en la OLED (MITM): solo puede
emparejar quien ve el llavero. Al terminar se decide mirando qué vínculo ha guardado Bluefruit (un archivo por
móvil, con su dirección de identidad): se acepta si no había dueño, si el USB está puesto (y entonces se olvida a
cualquier otro móvil) o si es el mismo móvil que ya era dueño y rehace el vínculo. Si es otro móvil, se borra solo
su vínculo nuevo, se corta la conexión y la pantalla avisa de que ya hay dueño.

## Actualización por Bluetooth (OTA)

Cargador: [Adafruit nRF52 Bootloader OTAFIX](https://github.com/oltaco/Adafruit_nRF52_Bootloader_OTAFIX).
`ENTER_DFU` escribe 0xA8 en GPREGRET y reinicia; el cargador anuncia `XIAO_DFU` con la dirección + 1 y habla el
DFU *legacy* de Nordic (SDK 11):

1. Avisos en el punto de control `00001531-1212-efde-1523-785feabcd123`.
2. `01 04` (inicio, aplicación) y en paquetes (`…1532`) los tamaños `[sd, bl, app]` u32 → aviso `10 01 01`.
3. `02 00`, init packet (14 bytes: tipo 0x0052, rev 0xFFFF, versión 0xFFFFFFFF, 1 SoftDevice = 0xFFFE, CRC16
   de la imagen), `02 01` → `10 02 01`.
4. `08 nn nn` (aviso cada n paquetes), `03` y la imagen en paquetes de 20 bytes; avisos `11 + bytes u32`.
5. `10 03 01`, `04` (validar) → `10 04 01`, `05` (activar y reiniciar).

Los memes están en la flash QSPI y la configuración en la flash interna (LittleFS): una actualización no los borra.

## Reencuentro (2.1.0)

Al detectar a la pareja, la pantalla solo se enciende si llevaban **al menos 10 minutos separados** (o es la
primera vez desde que se encendió el llavero). Andando juntos, la señal va y viene y no debe encenderla cada vez.
Los ojos se ponen felices igualmente si la pantalla ya estaba encendida. Lógica en `firmware/ojos/reunion.h`,
probada en `firmware/host/reunion_test.cpp`.
