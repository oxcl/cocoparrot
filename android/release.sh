#!/usr/bin/env bash
# Runs every module's tests, then signs and publishes as GitHub releases the apps that changed. CI runs it on every push
# to main (.github/workflows/android.yml); nobody runs it by hand.
#   ./release.sh           every app that changed since its own last release (all of them the first time)
#   ./release.sh mail      these apps (or several: mail jobs)
# One release per app, tagged <app> and moved to each new build, so its link always gives the newest APK:
#   https://github.com/<repo>/releases/download/<app>/coco-<app>.apk   (and coco-<app>-foss.apk when it has a foss build:
# no Google code, no servers set). Signed with the key every Coco app shares (README, "Keystores").
# Needs ANDROID_HOME, GH_TOKEN, COCO_KEYSTORE and COCO_KEYSTORE_PASSWORD (files), and each app's google-services.json
# already in place for its Google push (CI writes them from the repo's secrets).
set -euo pipefail
cd "$(dirname "$0")"
KEY=4852d9ae1b8f36ff1a64a5ad986943795e817783b5774a0606bb930f61e04ad1 # SHA-256 of the shared key's certificate
APKSIGNER=$(ls "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
sha=$(git rev-parse HEAD)

# Whether app $1 changed since its last release: its own folder, or anything every app is built from.
changed() {
  git rev-parse -q --verify "refs/tags/$1" > /dev/null || return 0
  [ -n "$(git diff --name-only "$1" HEAD -- . ':(exclude)apps' ':(exclude)*.md')$(git diff --name-only "$1" HEAD -- "apps/$1" ':(exclude)*.md')" ]
}

apps=("$@")
if [ ${#apps[@]} = 0 ]; then
  for app in $(ls apps); do if changed "$app"; then apps+=("$app"); fi; done
fi
for app in "${apps[@]}"; do [ -d "apps/$app" ] || { echo "No app $app in apps/" >&2; exit 1; }; done
echo "Releasing: ${apps[*]:-nothing (no app changed since its last release)}"

# Signs APK $2 of app $1 and checks it. An app that had its own key once brings that key's approval of this one (its
# lineage), without which Android would refuse the update; `v3` is the first signature that can carry it.
sign() {
  local lineage=()
  [ ! -f "signing/$1.lineage" ] || lineage=(--lineage "signing/$1.lineage")
  "$APKSIGNER" sign --ks "$COCO_KEYSTORE" --ks-pass "file:$COCO_KEYSTORE_PASSWORD" "${lineage[@]}" --min-sdk-version 28 --rotation-min-sdk-version 28 \
    --v1-signing-enabled false --v2-signing-enabled false --v4-signing-enabled false "$2"
  "$APKSIGNER" verify --min-sdk-version 28 --print-certs "$2" | grep -c "certificate SHA-256 digest: $KEY" > /dev/null ||
    { echo "$2 isn't signed with the shared key." >&2; exit 1; }
}

# Minutes, so that of two builds the one made later installs over the other.
export VERSION_CODE=$(($(date +%s) / 60 - 29000000))
# One Gradle run, so the tests and the release builds share the configuration and run side by side.
./gradlew testDebugUnitTest $([ ${#apps[@]} = 0 ] || printf ':apps:%s:assembleRelease ' "${apps[@]}")
[ ${#apps[@]} -gt 0 ] || exit 0

for app in "${apps[@]}"; do
  dir=$OUT/$app
  mkdir "$dir"
  if [ -d "apps/$app/build/outputs/apk/foss" ]; then
    cp "apps/$app/build/outputs/apk/full/release/"*.apk "$dir/coco-$app.apk"
    cp "apps/$app/build/outputs/apk/foss/release/"*.apk "$dir/coco-$app-foss.apk"
    for unwanted in com/google/firebase com/google/android/gms cocoparrot.com; do
      # Class names in the code, and addresses anywhere: `unzip -p` puts out every file of the APK. No early end (-q): pipefail.
      if [ "$(unzip -p "$dir/coco-$app-foss.apk" | grep -acF "$unwanted")" != 0 ]; then echo "$unwanted is in the foss build of $app" >&2; exit 1; fi
    done
  else
    cp "apps/$app/build/outputs/apk/release/"*.apk "$dir/coco-$app.apk"
  fi
  for apk in "$dir"/*.apk; do sign "$app" "$apk"; done
done

repo=${GITHUB_REPOSITORY:-oxcl/cocoparrot}
for app in "${apps[@]}"; do
  title="Coco ${app^} 0.1.$VERSION_CODE"
  if gh release view "$app" > /dev/null 2>&1; then
    gh release upload "$app" "$OUT/$app"/*.apk --clobber
    gh release edit "$app" --title "$title" --notes "Built from $sha."
  else
    gh release create "$app" "$OUT/$app"/*.apk --target "$sha" --latest=false --title "$title" --notes "Built from $sha."
  fi
  # Last: the tag says what was released, so a release that failed is made again by the next run.
  git tag -f "$app" "$sha" && git push -f origin "refs/tags/$app"
  echo "Released: https://github.com/$repo/releases/download/$app/coco-$app.apk"
done
