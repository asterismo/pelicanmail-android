#!/usr/bin/env python3
"""Un SMTP mínimo para las pruebas: lo que recibe lo deja en el Maildir del destinatario.

Uso, como root: smtp_de_prueba.py CARPETA_DE_DOVECOT PUERTO
Usa el certificado del Dovecot de prueba. Entra cualquiera con la contraseña «prueba».
"""
import asyncio
import base64
import os
import pwd
import re
import ssl
import sys
import time

ROOT, PORT = sys.argv[1], int(sys.argv[2])
MAIL = pwd.getpwnam("mail")
count = 0


def deliver(rcpt, data):
    global count
    count += 1
    user = re.sub(r"[^a-z0-9-]", "", rcpt.split("@")[0].lower())
    home = os.path.join(ROOT, "correo", user)
    for d in (home, home + "/Maildir", *(home + "/Maildir/" + s for s in ("tmp", "new", "cur"))):
        if not os.path.isdir(d):
            os.mkdir(d, 0o700)
            os.chown(d, MAIL.pw_uid, MAIL.pw_gid)
    name = f"{time.time_ns()}.{count}.prueba"
    tmp = f"{home}/Maildir/tmp/{name}"
    with open(tmp, "wb") as f:
        f.write(data)
    os.chown(tmp, MAIL.pw_uid, MAIL.pw_gid)
    os.rename(tmp, f"{home}/Maildir/new/{name}")


async def session(reader, writer):
    def say(text):
        writer.write(text.encode() + b"\r\n")

    say("220 prueba ESMTP")
    logged, rcpts = False, []
    while line := await reader.readline():
        cmd = line.decode("utf-8", "replace").strip()
        verb = cmd.split(" ")[0].upper()
        print(verb, flush=True)
        if verb == "EHLO":
            say("250-prueba\r\n250-AUTH PLAIN\r\n250 8BITMIME")
        elif verb == "AUTH":
            parts = cmd.split(" ")
            if len(parts) < 3:
                say("334 ")
                parts.append((await reader.readline()).decode().strip())
            logged = base64.b64decode(parts[2]).endswith(b"\0prueba")
            say("235 ok" if logged else "535 no")
        elif verb == "MAIL":
            rcpts = []
            say("250 ok" if logged else "530 primero AUTH")
        elif verb == "RCPT":
            rcpts.append(re.search(r"<(.+?)>", cmd)[1])
            say("250 ok")
        elif verb == "DATA":
            say("354 dale")
            data = b""
            while (l := await reader.readline()) not in (b".\r\n", b""):
                data += l[1:] if l.startswith(b".") else l
            for r in rcpts:
                deliver(r, data)
            say("250 ok")
        elif verb == "QUIT":
            say("221 chau")
            break
        else:
            say("250 ok")
        await writer.drain()
    writer.close()


async def main():
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(f"{ROOT}/servidor.pem", f"{ROOT}/servidor.key")
    server = await asyncio.start_server(session, "127.0.0.1", PORT, ssl=ctx, limit=2**24)
    async with server:
        await server.serve_forever()


asyncio.run(main())
