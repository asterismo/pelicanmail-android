#!/bin/bash
# Uso: publicar.sh APK
# Deja el APK firmado en la versión preliminar «ultima», que tiene siempre la misma dirección:
# https://github.com/asterismo/pelicanmail-android/releases/download/ultima/PelicanMail.apk
set -euo pipefail
TAG=ultima
CERT=07b2d317e05b91af41e13fd5f0ea798dc008a1107e7cbd94070366bfa1066c0e

# Android no actualiza una app si cambia la clave: con otra firma no se publica.
apksigner=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/apksigner
huella=$("$apksigner" verify --print-certs "$1" | sed -n 's/.*certificate SHA-256 digest: //p' | sort -u)
if [ "$huella" != "$CERT" ]; then
    echo "::error title=No se publicó::El APK está firmado con otra clave: $huella"
    exit 1
fi

# Si ya hay un cambio más nuevo, lo publica su propia corrida.
if [ "$(gh api "repos/$GITHUB_REPOSITORY/commits/main" --jq .sha)" != "$GITHUB_SHA" ]; then
    echo "::notice title=No se publicó::Hay un cambio más nuevo en main."
    exit 0
fi

cp "$1" PelicanMail.apk
cat > notas.md <<FIN
APK firmado de la última compilación que pasó todas las pruebas. Se reemplaza solo con cada cambio y **todavía no es una versión final**.

- Cambio: $GITHUB_SHA
- Compilado: $(date -u '+%Y-%m-%d %H:%M') UTC
- SHA-256 del archivo: \`$(sha256sum PelicanMail.apk | cut -d' ' -f1)\`
- SHA-256 del certificado: \`$CERT\`
FIN

if gh release view "$TAG" >/dev/null 2>&1; then
    gh release upload "$TAG" PelicanMail.apk --clobber
    gh api -X PATCH "repos/$GITHUB_REPOSITORY/git/refs/tags/$TAG" -f sha="$GITHUB_SHA" -F force=true >/dev/null
    gh release edit "$TAG" --prerelease --title "Última compilación" --notes-file notas.md
else
    gh release create "$TAG" PelicanMail.apk --target "$GITHUB_SHA" --prerelease --title "Última compilación" --notes-file notas.md
fi
echo "::notice title=APK publicado::https://github.com/$GITHUB_REPOSITORY/releases/download/$TAG/PelicanMail.apk"
