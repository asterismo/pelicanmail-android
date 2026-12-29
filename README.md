# PelicanMail para Android

Cliente de correo libre y liviano para IMAP y SMTP. Es la versión Android de
[PelicanMail de escritorio](https://github.com/asterismo/pelicanmail), con el estilo de
[OtterNews para Android](https://github.com/asterismo/otternews-android).

**Está en construcción.** Por ahora abre, muestra la pantalla de inicio y poco más: todavía
no se pueden agregar cuentas.

## Qué va a tener la 0.1.0

- Varias cuentas IMAP y SMTP, con copia local y «Todas las Entradas»
- Filtro por asunto, remitente, destinatarios y contenido, con búsqueda en el servidor
- Carpetas: crear, renombrar, borrar, vaciar, sacar de la Entrada y unir duplicadas
- Texto plano o HTML, con las imágenes remotas bloqueadas, y adjuntos
- Redactar, responder y reenviar, con libreta de direcciones
- OpenPGP: firmar, cifrar, verificar y descifrar
- Respaldo compatible con el de escritorio, en las dos direcciones
- Aviso de correo nuevo, con una revisión cada 15 minutos
- Siempre SSL/TLS o STARTTLS: nunca una conexión sin cifrar

En inglés, español, portugués, francés, italiano y alemán. Desde Android 8.0.

## Compilar

Hace falta el JDK 17 y el SDK de Android (plataforma 35).

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/
```

GitHub Actions compila cada cambio y deja el APK en la corrida. El de depuración se instala
al lado de la versión firmada, como otra app.

### Pruebas

El protocolo está en `mail/`, en Kotlin sin nada de Android, así que se prueba sin el SDK.
Las pruebas de IMAP usan un Dovecot de verdad, que se levanta como root:

```sh
sudo apt install dovecot-imapd
sudo mail/src/test/dovecot/iniciar.sh /tmp/dovecot
DOVECOT_DIR=/tmp/dovecot ./gradlew -p mail test
```

Sin `DOVECOT_DIR` corren solo las demás.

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
| `mail/` | protocolo, sin dependencias de Android (TLS, IMAP, SMTP, MIME y el registro de conexiones) |
| `app/` | la app: pantallas en Jetpack Compose, tema y textos |
| `.github/` | compilación, pruebas y anotación de errores |

## Licencia

GNU GPL v3 o posterior. Ver [LICENSE](LICENSE). Copyright © 2026 Santiago Roland Alvarez (@asterismo).
