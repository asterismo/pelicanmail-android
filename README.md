# PelicanMail para Android

Cliente de correo libre y liviano para IMAP y SMTP. Es la versión Android de
[PelicanMail de escritorio](https://github.com/asterismo/pelicanmail), con el estilo de
[OtterNews para Android](https://github.com/asterismo/otternews-android).

**Está por salir la 0.1.0.** Las funciones ya están; falta la prueba en teléfonos de verdad.

## Descargar

**[Descargar PelicanMail.apk](https://github.com/asterismo/pelicanmail-android/releases/download/ultima/PelicanMail.apk)**

Es siempre la última compilación que pasó las pruebas, firmada; todavía no es una versión
final. Se instala encima de la anterior sin perder nada. Android pide permiso la primera vez
para instalar desde el navegador. De qué cambio salió y su SHA-256 están en
[Última compilación](https://github.com/asterismo/pelicanmail-android/releases/tag/ultima).

## Qué hace

- Varias cuentas IMAP y SMTP, con copia local y «Todas las Entradas»
- Filtro por asunto, remitente, destinatarios y contenido, con búsqueda en el servidor
- Carpetas: crear, renombrar, borrar, vaciar, sacar de la Entrada y unir duplicadas
- Texto plano o HTML, con las imágenes remotas bloqueadas, y adjuntos
- Redactar, responder y reenviar, con libreta de direcciones y borradores en el servidor
- OpenPGP sin otra app: firmar, cifrar, verificar y descifrar, con las claves en archivos `.asc`
- Respaldo compatible con el de escritorio, en las dos direcciones
- Aviso de correo nuevo, con una revisión cada 15 minutos (Android puede demorarla)
- Registro de conexiones, sin contraseñas ni contenido

## Seguridad

- Siempre SSL/TLS o STARTTLS: nunca una conexión sin cifrar. Las cuentas que llegan de un
  respaldo sin cifrado quedan deshabilitadas hasta que elijas una conexión segura.
- Se comprueba el nombre del servidor en el certificado. Uno no confiable se acepta a mano,
  por su huella SHA-256.
- Las contraseñas y las claves privadas de OpenPGP se guardan cifradas con el Keystore de
  Android, y la copia automática del sistema está desactivada.
- El HTML se muestra sin JavaScript y sin red.
- Los borradores se guardan en el servidor sin cifrar, aunque el mensaje se vaya a cifrar.

No pasa al teléfono lo que solo tiene sentido en el escritorio: las carpetas locales
(Maildir y MH), POP3 y la vista en tres columnas.

En inglés, español, portugués, francés, italiano y alemán. Desde Android 8.0.

## Compilar

Hace falta el JDK 17 y el SDK de Android (plataforma 35).

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/
```

GitHub Actions compila cada cambio y, si pasa todas las pruebas, publica el APK firmado en la
dirección de arriba. El de depuración se instala
al lado de la versión firmada, como otra app.

### Pruebas

El protocolo está en `mail/`, en Kotlin sin nada de Android, así que se prueba sin el SDK.
Las pruebas de IMAP usan un Dovecot de verdad, que se levanta como root:

```sh
sudo apt install dovecot-imapd
sudo mail/src/test/dovecot/iniciar.sh /tmp/dovecot
DOVECOT_DIR=/tmp/dovecot ./gradlew -p mail test
```

Sin `DOVECOT_DIR` corren solo las demás. Las de OpenPGP y las del respaldo usan `gpg` y `tar`.

En GitHub, además, la app se prueba en un emulador contra ese Dovecot y un SMTP mínimo:
agrega una cuenta, manda, recibe, cifra, respalda, restaura y abre todas las pantallas.

### Firma

El APK de publicación se firma si están estas variables de entorno (en GitHub salen de los
secretos `KEYSTORE_BASE64` y `KEYSTORE_PASSWORD`):

| Variable | Qué es |
| --- | --- |
| `KEYSTORE_FILE` | archivo PKCS#12 con la clave, de alias `pelicanmail` |
| `KEYSTORE_PASSWORD` | su contraseña |

## El código

| Carpeta | Qué hay |
| --- | --- |
| `mail/` | protocolo, sin dependencias de Android (TLS, IMAP, SMTP, MIME, OpenPGP, respaldo y el registro de conexiones) |
| `app/` | la app: pantallas en Jetpack Compose, tema y textos |
| `.github/` | compilación, pruebas y anotación de errores |

## Licencia

OpenPGP usa [PGPainless](https://pgpainless.org) (Apache 2.0) y
[Bouncy Castle](https://www.bouncycastle.org) (MIT).

GNU GPL v3 o posterior. Ver [LICENSE](LICENSE). Copyright © 2026 Santiago Roland Alvarez (@asterismo).
