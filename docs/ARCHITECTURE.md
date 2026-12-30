# Arquitectura

```
 Móvil A (app Ojos) ──BLE/USB── Llavero A          Llavero B ──BLE/USB── Móvil B (app Ojos)
        │                          ╲   anuncio BLE (pareja cerca)   ╱              │
        │ HTTPS (consulta periódica)                                    HTTPS      │
        ▼                                                                          ▼
   Cloudflare ── regla de origen → VPS:8001 ── pod «ojos» [nginx :8443 TLS → API Node :4001] ── volumen ojos-data
                                              (usuario «deploy-personal», separado del pod de stealthdebug)
```

## Servidor (`server/`)

Arquitectura hexagonal, igual de separada que la app:

| Capa | Carpeta | Qué hay |
| --- | --- | --- |
| Dominio | `src/domain` | Entidades, nombres, identificadores, errores. Sin dependencias. |
| Puertos | `src/ports/outbound.ts` | Interfaces: repositorios, almacén de archivos, reloj, aleatoriedad, verificación de firmas, TOTP. |
| Aplicación | `src/application` | Casos de uso: cuentas, sesiones, enlace de pareja, regalos, avisos, publicaciones, administración, mantenimiento. |
| Adaptadores | `src/adapters` | HTTP (Express), criptografía (`node:crypto`), persistencia en JSON y archivos del volumen. |
| Composición | `src/container.ts` | Une casos de uso y adaptadores. |

La persistencia actual son archivos JSON con escritura atómica (`db/*.json`) y los sobres y publicaciones en
`blobs/`, todo en el volumen `ojos-data`. Para pasar a una base de datos basta con escribir otros adaptadores que
cumplan los puertos: los casos de uso no cambian.

## App (`android/`)

Mismo esquema: `domain` (modelo, criptografía de la pareja, sobres, JSON, verificación de publicaciones),
`domain/port` (puertos de entrada y salida), `application` (`KeychainService`, `CloudService`, `CloudSync`) y
`adapter` (Bluetooth, USB, HTTP, almacén de claves de Android, caché en archivos, notificaciones, instalador).

- `CloudService`: cuenta, sesión, pareja, avisos, regalos y publicaciones. Si el servidor no existe, su estado es
  `Off` y nada más cambia.
- `CloudSync`: cuando el llavero está conectado, le pasa los regalos guardados y, si hay firmware nuevo descargado y
  comprobado, lo instala solo.
- `CloudJobService`: consulta periódica (JobScheduler, cada 15 minutos como mucho, solo con red). No hay push.

## Llavero (`firmware/`)

- `CMD_SHOW_GIFT` (0x11): animación de regalo (`gift.cpp`) y el meme 10 s.
- `reunion.h`: al reencontrarse solo se enciende la pantalla si llevaban 10 minutos separados.

## Flujos

**Alta.** La app genera dos claves P-256 en el almacén de claves (firma y ECDH), firma un reto con el nombre y las
claves públicas, y el servidor la deja pendiente. El administrador la aprueba en el panel.

**Enlace.** A crea una invitación y comparte `https://cdn.stealthdebug.org/link/<id>#<secreto>`. B la abre con la
app (App Links u `ojos://`), la acepta y cada uno deriva la clave común con ECDH + HKDF usando el secreto. Se
intercambian etiquetas de confirmación: si no coinciden, alguien cambió una clave y el enlace se deshace.
Ver [CRYPTO.md](CRYPTO.md).

**Regalo.** A prepara el meme (imagen, GIF o texto), lo cifra con AES-256-GCM y lo sube. B lo descarga en la
siguiente consulta (notificación «X te ha enviado un regalo»), el servidor borra su copia, y cuando B conecta el
llavero la app lo sube y ordena `SHOW_GIFT`. Después la copia del móvil se borra. Si no cabía, A recibe el aviso.

**Actualizaciones.** El administrador firma en su ordenador y sube el archivo y su `.release.json` al panel; el
servidor comprueba la firma y avisa a todos. Cada app lo descarga, lo vuelve a comprobar con la clave que lleva
dentro y lo guarda hasta usarlo: el APK se instala al entrar en la app, y el firmware al conectar el llavero.
Después se borra del móvil.

**Cambio de móvil.** En el móvil nuevo se pone el mismo nombre: queda una solicitud de recuperación. El
administrador compara la huella que enseña la app con la del panel y la aprueba. La cuenta pasa a las claves nuevas,
se cierran sus sesiones y hay que volver a enlazar con la pareja.
