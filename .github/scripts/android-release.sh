#!/usr/bin/env bash
# Sube el APK firmado al Release del tag actual (vX.Y.Z), creándolo si no existe, con
# latest-android.json: {version, url, sha256, pub_date}. Las apps instaladas lo leen de
# releases/latest/download/latest-android.json para actualizarse (Updater.kt).
#
#   bash .github/scripts/android-release.sh 0.5.0
set -euo pipefail

V="$1"
TAG="$GITHUB_REF_NAME"
NAME=$(node -p 'require("./brand.json").name')
APK="$NAME-$V-android.apk"

cp "apps/mobile/app/build/outputs/apk/release/$NAME-$V-release.apk" "$APK"
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
URL="https://github.com/$GITHUB_REPOSITORY/releases/download/$TAG/$APK"
node -e '
  const [version, url, sha256] = process.argv.slice(1);
  require("fs").writeFileSync("latest-android.json", JSON.stringify({ version, url, sha256, pub_date: new Date().toISOString() }, null, 2));
' "$V" "$URL" "$SHA"

cat > notas.md <<NOTAS
**Android:** bajá \`$APK\` en el celular y abrilo. Android va a pedir permiso para instalar apps de esta fuente.

Si ya tenés la app, no hace falta: se actualiza sola.

El server se actualiza aparte, con \`deploy/deploy.sh\`.
NOTAS

# Se crea sin marcarlo como último y se marca al final: si no, las apps encuentran un último
# Release sin latest-android.json (o con el JSON y todavía sin el APK) y fallan.
if ! gh release view "$TAG" >/dev/null 2>&1; then
  gh release create "$TAG" --title "$NAME $V" --notes-file notas.md --latest=false
fi
# Primero el APK y después el JSON: si suben juntos, el JSON (chico) termina antes.
gh release upload "$TAG" "$APK" --clobber
gh release upload "$TAG" latest-android.json --clobber
gh release edit "$TAG" --latest
