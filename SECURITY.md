# Seguridad

## Qué se protege y de quién

| Activo | Amenaza | Medida |
| --- | --- | --- |
| Contenido de los regalos | Servidor comprometido, red, Cloudflare | Cifrado de extremo a extremo (AES-256-GCM). La clave solo existe en los dos móviles: se deriva con ECDH + HKDF y un secreto del enlace que no pasa por el servidor. |
| Enlace de pareja | Servidor que cambia claves públicas (ataque de intermediario) | Etiquetas HMAC de confirmación con el secreto del enlace. Si no coinciden, el enlace se deshace. Además, código de 6 cifras para comparar a ojo. |
| Firmware y app | Servidor comprometido, publicación falsa, versión antigua | Firma ECDSA P-256 hecha fuera del servidor. La app la comprueba con su clave interna, junto con el tamaño y el SHA-256, y solo acepta versiones más nuevas. El servidor también la comprueba y no acepta versiones iguales o anteriores. |
| Regalos de prueba del panel | Servidor comprometido que se hace pasar por el administrador | El panel los firma en el navegador con la clave de publicación (el `.pem` no se sube). El servidor y la app comprueban la firma y descartan los que no la pasan. No van cifrados: el administrador ya controla el servidor. |
| Identidad | Robo de cuenta | Sin contraseñas. Dos claves P-256 no extraíbles en el almacén de Android; en Android 9-11 la de ECDH va cifrada con una clave del almacén. Se inicia sesión firmando un reto de un solo uso. El servidor guarda solo el SHA-256 del token, que caduca a las 24 h y se puede revocar. |
| Altas | Spam y llenado del disco | Las cuentas nuevas quedan pendientes hasta que las aprueba el administrador. Hay límite de pendientes, de peticiones por IP y por persona, de tamaño y número de regalos, y de almacenamiento total. |
| Panel | Fuerza bruta, CSRF, XSS, clickjacking | Contraseña (scrypt) + TOTP sin reutilización de códigos. Bloqueo por IP y global. Cookie `__Host-` Secure, HttpOnly y SameSite=Strict. Token CSRF y comprobación de `Origin` y `Sec-Fetch-Site`. CSP estricta sin scripts en línea, y nada se pinta como HTML. Sesiones de 30 min sin uso y 8 h como máximo, solo en memoria. Lista opcional de IP. |
| Servidor | Inyección de rutas, abuso | Validación estricta de cada campo y de los identificadores (también como nombres de archivo, con comprobación de la ruta final). JSON estricto de 16 KB como máximo. Los errores no dan detalles. Las rutas de la API no se distinguen sin sesión. Registro de auditoría. |
| Infraestructura | Movimiento lateral desde stealthdebug o al revés | Usuario de Linux, Podman sin root, pod, red y nginx propios. Contenedores de solo lectura, sin capacidades, con `no-new-privileges` y límites de memoria. TLS 1.3 solo con el certificado de Cloudflare (Authenticated Origin Pulls). |

## Lo que queda fuera

- El servidor sabe quién envía regalos a quién, cuándo y de qué tamaño; no su contenido (salvo los regalos de
  prueba del panel, que solo van firmados).
- Si se roba el móvil desbloqueado, se puede usar la app. Las claves no se pueden copiar a otro dispositivo.
- La página `/link/` la sirve el propio servidor. Si estuviera comprometido podría leer el secreto del enlace
  desde el navegador. Por eso la app abre los enlaces directamente (App Links) y existe el código de 6 cifras.
- El token de sesión (24 h) se guarda en las preferencias privadas de la app.

## Avisar de un problema

Escribe a la dirección de seguridad de stealthdebug.org (`/.well-known/security.txt`).
