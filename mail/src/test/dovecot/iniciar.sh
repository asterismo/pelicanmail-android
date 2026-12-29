#!/bin/sh
# Levanta un Dovecot de prueba en 127.0.0.2 (IMAP 10143, IMAPS 10993).
# (Si cliente y servidor tienen la misma IP, Dovecot acepta contraseñas en claro: por eso .2.)
# Uso, como root: iniciar.sh CARPETA    (después: DOVECOT_DIR=CARPETA)
# Entra cualquier usuario con la contraseña «prueba». Para frenarlo:
#   doveadm -c CARPETA/dovecot.conf stop
set -eu
D=$1
mkdir -p "$D/correo"
cd "$D"
chmod 755 "$D"

# Una autoridad propia y un certificado para «localhost».
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=PelicanMail pruebas" \
    -keyout ca.key -out ca.pem 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=localhost" -keyout servidor.key -out servidor.csr 2>/dev/null
echo "subjectAltName=DNS:localhost" > san.txt
openssl x509 -req -in servidor.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 30 \
    -extfile san.txt -out servidor.pem 2>/dev/null
chmod 600 ca.key servidor.key
chmod 644 ca.pem servidor.pem

chown mail:mail correo
cat > dovecot.conf <<FIN
protocols = imap
listen = 127.0.0.2
base_dir = $D/run
log_path = $D/dovecot.log
ssl = required
ssl_cert = <$D/servidor.pem
ssl_key = <$D/servidor.key
disable_plaintext_auth = yes
mail_location = maildir:~/Maildir
first_valid_uid = 1
login_trusted_networks =
passdb {
  driver = static
  args = password=prueba
}
userdb {
  driver = static
  args = uid=mail gid=mail home=$D/correo/%u
}
service imap-login {
  inet_listener imap {
    port = 10143
  }
  inet_listener imaps {
    port = 10993
    ssl = yes
  }
}
FIN
dovecot -c "$D/dovecot.conf"
