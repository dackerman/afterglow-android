#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android}}"
build_tools="${WALLPAPER_BUILD_TOOLS:-$sdk/build-tools/36.0.0}"
android_jar="${WALLPAPER_ANDROID_JAR:-$sdk/platforms/android-37.0/android.jar}"
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}"
output="${1:-build/afterglow.apk}"
version_code="${2:-13}"
version_name="${3:-0.10.0}"
key="${WALLPAPER_SIGNING_KEY:-build/afterglow-debug.jks}"
intermediate="$(mktemp -d)"
trap 'rm -rf "$intermediate"' EXIT
mkdir -p "$intermediate/classes" "$intermediate/dex" "$(dirname "$output")" "$(dirname "$key")"
src=app/src/main
mkdir -p "$intermediate/assets"
cp web/public/jellies/swim.{vert,frag,webp} web/public/scenes/skittish.png "$intermediate/assets/"
"$build_tools/aapt2" compile --dir "$src/res" -o "$intermediate/resources.zip"
flags=()
if [[ "$output" == *.aab ]]; then flags+=(--proto-format); fi
"$build_tools/aapt2" link "${flags[@]}" -I "$android_jar" --manifest "$src/AndroidManifest.xml" \
    --java "$intermediate" --version-code "$version_code" --version-name "$version_name" \
    -A "$intermediate/assets" -0 mp4 -o "$intermediate/unsigned.apk" "$intermediate/resources.zip"
mapfile -t sources < <(find "$src/java" -name '*.java' | LC_ALL=C sort)
"${java_bin}javac" --release 17 -classpath "$android_jar" -d "$intermediate/classes" \
    "$intermediate/com/afterglow/wallpaper/R.java" "${sources[@]}"
"${java_bin}jar" cf "$intermediate/classes.jar" -C "$intermediate/classes" .
"$build_tools/d8" --min-api 29 --lib "$android_jar" --output "$intermediate/dex" "$intermediate/classes.jar"
apk="$intermediate/unsigned.apk"
if [[ "$output" == *.aab ]]; then
    # Keep Play signing separate from local APK development keys.
    tool="${BUNDLETOOL_JAR:-build/bundletool.jar}"
    mkdir -p "$intermediate/base/manifest"
    unzip -q "$apk" -d "$intermediate/base"
    mv "$intermediate/base/AndroidManifest.xml" "$intermediate/base/manifest/"
    mv "$intermediate/dex" "$intermediate/base/"
    (cd "$intermediate/base" && zip -qr ../base.zip .)
    "${java_bin}java" -jar "$tool" build-bundle --modules="$intermediate/base.zip" --output="$output" --overwrite
    "${java_bin}java" -jar "$tool" validate --bundle="$output"
    exit
fi
(cd "$intermediate/dex" && zip -q -0 "$apk" classes.dex)
"$build_tools/zipalign" -p -f 4 "$apk" "$intermediate/aligned.apk"
if [[ ! -f "$key" ]]; then
    "${java_bin}keytool" -genkeypair -keystore "$key" -storepass android -keypass android \
        -alias androiddebugkey -dname 'CN=Afterglow development' -keyalg RSA -keysize 2048 -validity 10000
fi
"$build_tools/apksigner" sign --ks "$key" --ks-pass pass:android --ks-key-alias androiddebugkey \
    --out "$output" "$intermediate/aligned.apk"
"$build_tools/apksigner" verify "$output"
rm -f "$output.idsig"
