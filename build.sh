#!/data/data/ai.antigem/files/usr/bin/bash
# Build VenomStudio.apk with the AntiGem/Termux Android toolchain.
set -e
H=/data/user/0/ai.antigem/files/home
P="$H/projects/venomstudio"
SDK="${TMPDIR:-/data/user/0/ai.antigem/files/usr/tmp}/sdk/android-35/android.jar"
LIBS="$P/libs/litert"
CP="$SDK:$(find "$LIBS" -name '*.jar' | tr '\n' ':')"
OUT="$P/out"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "== javac =="
javac -source 11 -target 11 -classpath "$CP" -d "$OUT/classes" $(find "$P/src" -name '*.java') 2>&1 | grep -v 'bootstrap class path'
test ${PIPESTATUS[0]} -eq 0 || { echo "JAVAC FAILED — aborting build"; exit 1; }

echo "== d8 =="
d8 --lib "$SDK" --min-api 21 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') $(find "$LIBS" -name '*.jar')

echo "== aapt (assets: $(du -sh "$P/assets" | cut -f1)) =="
aapt package -f --min-sdk-version 21 --target-sdk-version 28 -M "$P/AndroidManifest.xml" -S "$P/res" -A "$P/assets" -I "$SDK" -F "$OUT/base.apk"

echo "== add dex =="
(cd "$OUT/dex" && zip -q -u "$OUT/base.apk" classes.dex)

echo "== rust lib =="
RUSTSO="$P/rust/venomcore/target/release/libvenomcore.so"
if [ -f "$RUSTSO" ]; then
  mkdir -p "$OUT/lib/arm64-v8a"
  cp "$RUSTSO" "$OUT/lib/arm64-v8a/libvenomcore.so"
  aarch64-linux-android-strip "$OUT/lib/arm64-v8a/libvenomcore.so" 2>/dev/null || true
  (cd "$OUT" && zip -q -u "$OUT/base.apk" lib/arm64-v8a/libvenomcore.so)
  zipalign -f 4 "$OUT/base.apk" "$OUT/aligned.apk" && mv "$OUT/aligned.apk" "$OUT/base.apk"
  echo "bundled libvenomcore.so"
else
  echo "no Rust lib found (skipping) — build with: cd rust/venomcore && cargo build --release"
fi

echo "== sign =="
if [ ! -f "$P/keystore.jks" ]; then
  keytool -genkeypair -keystore "$P/keystore.jks" -alias venomstudio \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass venomstudio -keypass venomstudio \
    -dname "CN=VenomStudio, OU=dev, O=dev, L=City, ST=State, C=US"
fi
KSPASS="$(cat "$P/keystore-pass.txt" 2>/dev/null || printf %s "$KEYSTORE_PASS")"
apksigner sign --ks "$P/keystore.jks" --ks-pass "pass:$KSPASS" \
  --key-pass pass:venomstudio --out "$P/VenomStudio.apk" "$OUT/base.apk"

apksigner verify "$P/VenomStudio.apk" && echo SIGNATURE_OK
ls -lh "$P/VenomStudio.apk"
