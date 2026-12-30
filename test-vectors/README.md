# Vectores de prueba

Datos comunes para las pruebas del servidor (Node) y de la app (Kotlin), generados con `tools/test-vectors/`:

- `jca-ecdsa.json`: firmas hechas con JCA (como Android) que el servidor debe aceptar.
- `couple.json`: claves, derivación, etiquetas, código y un sobre cifrado con la implementación de referencia.
- `release/`: una publicación firmada de prueba.

**Todas las claves de esta carpeta son de prueba y públicas.** No sirven para nada real: la clave de publicación de
verdad solo está en el ordenador del administrador.
