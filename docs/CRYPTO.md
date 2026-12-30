# Criptografía de Ojos

Especificación común para la app (Kotlin) y el servidor (TypeScript). Los vectores de
`test-vectors/` los comprueban las dos partes en sus pruebas.

## Codificación

- **b64u**: base64url sin relleno (`=`).
- **Claves públicas**: SPKI DER de una clave EC P-256 (secp256r1), en b64u.
- **Firmas**: ECDSA P-256 con SHA-256, codificación DER (la de `SHA256withECDSA` en Java).
- **Identificadores** (usuario, pareja, invitación, regalo): 16 bytes aleatorios en b64u (22 caracteres,
  `^[A-Za-z0-9_-]{22}$`). **Retos**: 32 bytes en b64u (43 caracteres).
- Los mensajes que se firman son texto UTF-8 con las partes separadas por `\n`.

## Identidad de cada persona

Cada móvil genera dos pares de claves P-256 en el almacén de claves de Android y nunca salen de él:

| Clave | Uso |
| --- | --- |
| `sign` | Firmar el alta y los inicios de sesión |
| `dh` | Acordar con la pareja la clave de los regalos (ECDH) |

El servidor solo guarda las dos claves públicas y el nombre.

### Alta

1. `POST /api/v1/auth/challenge` → `{challenge}` (un solo uso, caduca a los 2 minutos).
2. `POST /api/v1/users` con `{name, signPub, dhPub, challenge, signature}`, donde la firma es de
   `ojos-register-v1\n<host>\n<challenge>\n<name>\n<signPub>\n<dhPub>`.
3. La cuenta queda **pendiente** hasta que el administrador la aprueba en el panel. Si el nombre ya existe,
   queda como **solicitud de recuperación** de esa cuenta (cambio de móvil); al aprobarla, la cuenta
   pasa a usar las claves nuevas, se cierran sus sesiones y se deshace su pareja (hay que volver a enlazar).

### Inicio de sesión

1. `POST /api/v1/auth/challenge` → `{challenge}`.
2. `POST /api/v1/auth/session` con `{userId, challenge, signature}`, firmando
   `ojos-auth-v1\n<host>\n<challenge>\n<userId>`.
3. Respuesta: `{token, expiresAt}`. El token (32 bytes) va en `Authorization: Bearer`. El servidor guarda solo
   su SHA-256 y lo puede revocar desde el panel.

`<host>` es el nombre del servidor (`cdn.stealthdebug.org`), para que una firma no valga en otro servicio.

## Enlace de la pareja

1. A crea una invitación: `POST /api/v1/invites` → `{inviteId, expiresAt}` (24 h, un solo uso).
2. A genera en el móvil un secreto `S` de 32 bytes y comparte
   `https://cdn.stealthdebug.org/link/<inviteId>#<b64u(S)>`. Lo que va tras `#` nunca llega al servidor.
3. B abre el enlace con la app: `POST /api/v1/invites/<inviteId>/accept` → `{coupleId, partner}` con la clave `dh`
   pública de A. A la recibe con `GET /api/v1/couple`.
4. Cada uno calcula:

```
Z     = ECDH(dh_propia, dh_pareja)                 // coordenada x, 32 bytes
info  = "ojos-couple-v1\n<inviteId>\n<dhPub de A>\n<dhPub de B>"
OKM   = HKDF-SHA256(ikm = Z, salt = S, info, L = 64)
K_enc = OKM[0..32]      // AES-256-GCM de los regalos
K_mac = OKM[32..64]     // solo para confirmar el enlace
tag(rol)  = b64u(HMAC-SHA256(K_mac, "ojos-confirm-v1\n<rol>\n<inviteId>"))     rol = inviter | invitee
código    = (uint32 big-endian de los 4 primeros bytes de HMAC-SHA256(K_mac, "ojos-code-v1")) mod 1 000 000, 6 cifras
```

5. Cada uno envía su `tag` (`POST /api/v1/couple/confirm`) y comprueba el de la pareja. La pareja queda activa
   cuando están los dos. Si un servidor comprometido hubiera cambiado una clave pública, no conoce `S`: las
   etiquetas no coinciden y la app deshace el enlace. El código de 6 cifras sirve para comprobarlo a ojo.

## Regalos

```
AAD       = "ojos-gift-v1\n<coupleId>\n<giftId>\n<userId de quien envía>"
sobre     = 0x01 || nonce (12 bytes aleatorios) || AES-256-GCM(K_enc, nonce, contenido, AAD)   // cifrado || etiqueta de 16 bytes
```

El servidor solo ve el tamaño del sobre y quién lo envía a quién. El contenido (dentro del sobre) es un elemento
del llavero ya preparado (`OJG1`, ver `android/.../domain/cloud/GiftCodec.kt`).

### Regalos de prueba del panel

El administrador puede enviar un regalo a cualquier cuenta desde el panel («Regalo de prueba») sin ser su pareja.
No hay clave común, así que no van cifrados: van **firmados con la clave de publicación**, la misma de las
actualizaciones. El panel firma en el navegador (WebCrypto); el archivo `.pem` no se sube a ninguna parte.

```
mensaje   = "ojos-admin-gift-v1\n<giftId>\n<userId del destinatario>\n<sha256 hex del contenido>"
sobre     = 0x02 || longitud de la firma (u16 big-endian) || firma ECDSA P-256 DER del mensaje || contenido OJG1
```

El servidor y la app comprueban la firma con la clave pública; un regalo `0x02` que no la pase se descarta. Así un
servidor comprometido no puede hacerse pasar por el administrador. Vectores en `test-vectors/admin-gift.json`.

## Publicaciones de firmware y app

Se firman en el ordenador del administrador con una clave P-256 que no está en el servidor
(`tools/release/`). El archivo `.release.json` que se sube junto al firmware o al APK es:

```json
{ "manifest": "<texto JSON>", "signature": "<b64u de la firma DER del texto del manifiesto>" }
```

y el manifiesto:

```json
{ "v": 1, "kind": "firmware" | "app", "version": "2.0.9", "versionCode": 20009,
  "file": "ojos2_ota.zip", "size": 123456, "sha256": "<hex>", "createdAt": "<ISO 8601>", "notes": "..." }
```

El servidor comprueba la firma, el tamaño, el hash y que `versionCode` sea mayor que el último publicado. La app
lleva la clave pública dentro y vuelve a comprobarlo todo antes de instalar el APK o de grabar el firmware: aunque el
servidor estuviera comprometido, no podría colar un firmware ni una app falsos.
