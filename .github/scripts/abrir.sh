#!/bin/bash
# Uso: abrir.sh APK APK_DE_PRUEBAS CERTIFICADO_DEL_SERVIDOR
# Instala la app en el emulador, la abre, comprueba que siga andando y corre las pruebas.
set -eu
PKG=io.github.asterismo.pelicanmail.debug

# Instala el APK $1, de paquete $2, y comprueba que abra.
abrir() {
    adb install -r "$1"
    adb logcat -c
    adb shell am start -W -n "$2/io.github.asterismo.pelicanmail.MainActivity"
    sleep 8
    if ! adb shell pidof "$2"; then
        msg=$(adb logcat -d -b crash | head -n 25)
        msg=${msg//'%'/'%25'}
        msg=${msg//$'\r'/}
        echo "::error title=La app se cierra al abrir ($2)::${msg//$'\n'/'%0A'}"
        exit 1
    fi
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null
    if ! adb shell cat /sdcard/ui.xml | grep -q PelicanMail; then
        echo "::error title=La pantalla de inicio no aparece ($2)::No se encontró el título en la pantalla."
        exit 1
    fi
}

# A veces el emulador termina de arrancar sin red, y sin red no hay servidor que probar.
con_red() {
    for _ in $(seq "$1"); do
        if adb shell dumpsys connectivity | grep -q 'Active default network: [0-9]'; then return 0; fi
        sleep 2
    done
    return 1
}
if ! con_red 30; then
    adb shell svc wifi disable; adb shell svc data disable; sleep 2
    adb shell svc wifi enable; adb shell svc data enable
    if ! con_red 45; then
        echo "::error title=El emulador no tiene red::No es un error de la app: hay que volver a correrlo."
        exit 1
    fi
fi

if [ -f firmado/app-release.apk ]; then
    abrir firmado/app-release.apk io.github.asterismo.pelicanmail
    adb uninstall io.github.asterismo.pelicanmail
    echo "::notice title=APK firmado::Se instala y abre en el emulador."
fi
abrir "$1" "$PKG"

adb install -r "$2"
huella=$(openssl x509 -in "$3" -outform DER | sha256sum | cut -d' ' -f1)
adb shell am instrument -w -e huella "$huella" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee pruebas.log
if ! grep -q '^OK (' pruebas.log; then
    msg=$(head -c 3000 pruebas.log)
    msg=${msg//'%'/'%25'}
    echo "::error title=Pruebas en el emulador::${msg//$'\n'/'%0A'}"
    exit 1
fi
