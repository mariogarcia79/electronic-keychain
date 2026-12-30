# API REST (`https://cdn.stealthdebug.org`)

JSON salvo los regalos y publicaciones (`application/octet-stream`). Errores: `{"error": "CÓDIGO"}` sin más detalle.

| Código | HTTP |
| --- | --- |
| BAD_REQUEST | 400 |
| UNAUTHORIZED | 401 |
| FORBIDDEN, PENDING | 403 |
| NOT_FOUND | 404 |
| CONFLICT | 409 |
| TOO_LARGE | 413 |
| UNSUPPORTED_MEDIA | 415 |
| RATE_LIMITED | 429 (con `Retry-After`) |
| QUOTA | 507 |

## Sin sesión

| Método y ruta | Cuerpo | Respuesta |
| --- | --- | --- |
| `GET /api/v1/health` | — | `{ok, service: "ojos", api: 1}` (la app lo usa para saber si existe el servidor) |
| `POST /api/v1/auth/challenge` | — | `{challenge, expiresAt}` |
| `POST /api/v1/users` | `{name, signPub, dhPub, challenge, signature}` | 201 `{userId, status: "pending", recovery}` |
| `POST /api/v1/auth/session` | `{userId, challenge, signature}` | `{token, expiresAt, status, userId}` |

## Con sesión (`Authorization: Bearer <token>`)

Sin sesión, cualquier ruta bajo `/api/v1` (exista o no) responde 401: desde fuera no se puede saber qué rutas hay.

| Método y ruta | Cuerpo | Respuesta |
| --- | --- | --- |
| `GET /api/v1/me` | — | `{id, name, status, partner, coupleActive}` |
| `DELETE /api/v1/me` | — | 204 |
| `POST /api/v1/invites` | — | 201 `{inviteId, expiresAt}` |
| `POST /api/v1/invites/:id/accept` | — | `{coupleId, inviteId, role, partner: {id, name, dhPub}}` |
| `GET /api/v1/couple` | — | `{coupleId, inviteId, role, active, partner, myTag, partnerTag}` o 404 |
| `POST /api/v1/couple/confirm` | `{tag}` | 204 |
| `DELETE /api/v1/couple` | — | 204 |
| `POST /api/v1/gifts` | sobre binario + cabecera `X-Gift-Id` | 201 `{giftId}` |
| `GET /api/v1/gifts` | — | `{gifts: [{giftId, from, size, createdAt}]}` |
| `GET /api/v1/gifts/:id` | — | sobre binario |
| `POST /api/v1/gifts/:id/received` | — | 204 (el servidor borra el sobre) |
| `POST /api/v1/gifts/:id/result` | `{result: "delivered" \| "no_space"}` | 204 (aviso a quien lo envió) |
| `GET /api/v1/events?after=N` | — | `{events: [{seq, type, at, data}], last}` |
| `POST /api/v1/events/ack` | `{upTo}` | 204 |
| `GET /api/v1/releases/latest` | — | `{firmware: {manifest, signature} \| null, app: …}` |
| `GET /api/v1/releases/:kind/:versionCode/file` | — | archivo |

Las cuentas pendientes solo pueden usar `/me`, `/events` y borrar su cuenta.

Tipos de aviso: `account_approved`, `account_recovered`, `couple_linked`, `couple_updated`,
`couple_unlinked {reason, coupleId}`, `gift_received {giftId, from, size, admin?}`,
`gift_result {giftId, result: delivered|no_space|expired}`, `release {kind, version, versionCode}`.

## Otras rutas

- `GET /link/:inviteId`: página para abrir el enlace con la app si Android no lo captura.
- `GET /.well-known/assetlinks.json`: App Links (`ANDROID_CERT_SHA256`).
- `/admin/`: panel; `/admin/api/*`: su API (cookie `__Host-ojos_admin` + `X-CSRF-Token`).
- `POST /admin/api/users/:id/gifts` (panel): regalo de prueba del administrador. Cuerpo `application/octet-stream`
  con el sobre `0x02` (ver `CRYPTO.md`), cabecera `X-Gift-Id` (id de 16 bytes en b64u). El servidor comprueba la
  firma con `RELEASE_PUBLIC_KEY` antes de guardarlo; el aviso a la persona es `gift_received {..., admin: true}` con
  `from = {id: "admin", name: "Ojos"}`. El resultado (`delivered`, `no_space`, `expired`) queda en la auditoría.
