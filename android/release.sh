#!/usr/bin/env bash
# The Android release, in the three steps CI runs (.github/workflows/android.yml); nobody runs it by hand.
#   ./release.sh plan [app…]     the apps to release, as a JSON list: those named, or every app that changed since its
#                                own last release (all of them the first time)
#   ./release.sh build <app>     builds one app's release APKs, checks them and signs them into out/<app>/
#                                ("server" is Coco's server, workers/coco, which Coco Cloud downloads: out/server/coco-server.bin)
#   ./release.sh publish <dir>   publishes each <dir>/<app>/ as the GitHub release tagged <app>, then moves the tag here
# and one for the session that owns an app, before it pushes a version for everybody (README, "Versions"):
#   ./release.sh version <app>   writes the next version into apps/<app>/VERSION. CI then also publishes that build as the release
#                                <app>-v<number>, which never changes: F-Droid builds that tag and compares.
# One release per app, tagged <app> and moved to each new build, so its link always gives the newest APK:
#   https://github.com/<repo>/releases/download/<app>/coco-<app>.apk   (Coco Cloud: coco-cloud.apk, which can use Google's push, and coco-cloud-foss.apk
# without Google's code; the server: coco-server.bin, whose every version also stays as server-v<number>). Signed with the key every Coco app shares (README, "Keystores").
# build needs ANDROID_HOME, VERSION_CODE, COCO_KEYSTORE and COCO_KEYSTORE_PASSWORD (files);
# publish needs GH_TOKEN.
set -euo pipefail
cd "$(dirname "$0")"
KEY=${COCO_KEY_SHA256:-4852d9ae1b8f36ff1a64a5ad986943795e817783b5774a0606bb930f61e04ad1} # SHA-256 of the shared key's certificate

# Whether app $1 changed since its last release: its own folder, or anything every app is built from. The server: any worker or package.
changed() {
  git rev-parse -q --verify "refs/tags/$1" > /dev/null || return 0
  if [ "$1" = server ]; then
    ! git diff --quiet server HEAD -- ../packages ../workers ../package-lock.json ../scripts/bundle-server.mjs signing/SignServer.java ':(exclude)*.md' ':(exclude)*/test/*'
    return
  fi
  [ -n "$(git diff --name-only "$1" HEAD -- . ':(exclude)apps' ':(exclude)signing/SignServer.java' ':(exclude)*.md')$(git diff --name-only "$1" HEAD -- "apps/$1" ':(exclude)*.md')" ]
}

plan() {
  local apps=("$@")
  if [ ${#apps[@]} = 0 ]; then
    for app in server $(ls apps); do if changed "$app"; then apps+=("$app"); fi; done
  fi
  for app in "${apps[@]}"; do [ "$app" = server ] || [ -d "apps/$app" ] || { echo "No app $app in apps/" >&2; exit 1; }; done
  printf '%s\n' "${apps[@]}" | python3 -c 'import json, sys; print(json.dumps([a for a in sys.stdin.read().split() if a]))'
}

# Signs APK $2 of app $1 and checks it. An app that had its own key once brings that key's approval of this one (its
# lineage), without which Android would refuse the update; `v3` is the first signature that can carry it. Nothing else in the file may change
# (alignment-preserved): F-Droid puts this signature on its own build.
sign() {
  local apksigner lineage=()
  apksigner=$(ls "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)
  [ ! -f "signing/$1.lineage" ] || lineage=(--lineage "signing/$1.lineage")
  "$apksigner" sign --ks "$COCO_KEYSTORE" --ks-pass "file:$COCO_KEYSTORE_PASSWORD" "${lineage[@]}" --min-sdk-version 28 --rotation-min-sdk-version 28 \
    --v1-signing-enabled false --v2-signing-enabled false --v4-signing-enabled false --alignment-preserved true "$2"
  "$apksigner" verify --min-sdk-version 28 --print-certs "$2" | grep -c "certificate SHA-256 digest: $KEY" > /dev/null ||
    { echo "$2 isn't signed with the shared key." >&2; exit 1; }
}

# Fails when APK $1 has $2 in it: class names in the code, and addresses anywhere (`unzip -p` puts out every file). No early end (-q): pipefail.
lacks() {
  if [ "$(unzip -p "$1" | sed 's/login\.cocoparrot\.com//g' | grep -acF "$2")" != 0 ]; then echo "$2 is in $1" >&2; exit 1; fi
}

# The number of the version of app $1 for everybody that isn't published yet, if there is one.
pending() {
  local code status=0
  [ -f "apps/$1/VERSION" ] || return 0
  code=$(sed -nE 's/^0\.1\.([0-9]+)$/\1/p' "apps/$1/VERSION")
  [ -n "$code" ] || { echo "apps/$1/VERSION isn't like 0.1.974211" >&2; return 1; }
  git ls-remote --exit-code origin "refs/tags/$1-v$code" > /dev/null || status=$?
  case $status in 0) ;; 2) echo "$code" ;; *) return 1 ;; esac
}

version() {
  [ -d "apps/$1" ] || { echo "No app $1 in apps/" >&2; exit 1; }
  # Minutes, as in the workflow: above every build made so far, and below those to come.
  echo "0.1.$(( $(date +%s) / 60 - 29000000 ))" | tee "apps/$1/VERSION"
}

# For a trial with a made-up key set COCO_KEY_SHA256 too; Coco Cloud takes only what the shared one signed.
build_server() {
  rm -rf out/server && mkdir -p out/server
  node ../scripts/bundle-server.mjs --out out/server.gz --version "$VERSION_CODE"
  java signing/SignServer.java "$COCO_KEYSTORE" "$COCO_KEYSTORE_PASSWORD" "$KEY" out/server.gz out/server/coco-server.bin
  rm out/server.gz
  echo "$VERSION_CODE" > out/server/version
  # Coco Cloud looks at this first.
  cp out/server/version out/server/coco-server.version
  touch out/server/everybody
}

build() {
  if [ "$1" = server ]; then build_server; return; fi
  local app=$1 dir=out/$1 name everybody
  everybody=$(pending "$app")
  export VERSION_CODE=${everybody:-$VERSION_CODE}
  name=coco-$app
  ./gradlew ":apps:$app:assembleRelease"
  rm -rf "$dir" && mkdir -p "$dir"
  if [ -d "apps/$app/build/outputs/apk/foss" ]; then
    cp "apps/$app/build/outputs/apk/full/release/"*.apk "$dir/$name.apk"
    cp "apps/$app/build/outputs/apk/foss/release/"*.apk "$dir/$name-foss.apk"
  else
    cp "apps/$app/build/outputs/apk/release/"*.apk "$dir/$name.apk"
  fi
  # No servers of ours: the page that leads back from Cloudflare (workers/login) is the one address. Google's code is only in Coco Cloud.
  for apk in "$dir"/*.apk; do
    lacks "$apk" cocoparrot.com
    if [ "$apk" != "$dir/coco-cloud.apk" ]; then lacks "$apk" com/google/firebase; lacks "$apk" com/google/android/gms; fi
  done
  for apk in "$dir"/*.apk; do sign "$app" "$apk"; done
  echo "$VERSION_CODE" > "$dir/version"
  [ -z "$everybody" ] || touch "$dir/everybody"
}

publish() {
  local sha repo app title version files
  sha=$(git rev-parse HEAD)
  repo=${GITHUB_REPOSITORY:-oxcl/cocoparrot}
  for dir in "$1"/*/; do
    app=$(basename "$dir")
    version=$(cat "$dir/version")
    files=("$dir"coco-*)
    title="Coco ${app^} 0.1.$version"
    # Before the one that moves: when this fails, the next run makes both again.
    if [ -f "$dir/everybody" ]; then
      gh release create "$app-v$version" "${files[@]}" --target "$sha" --latest=false --title "$title" --notes "Built from $sha. This version stays as it is."
    fi
    if gh release view "$app" > /dev/null 2>&1; then
      gh release upload "$app" "${files[@]}" --clobber
      # What isn't built any more would stay at its last version.
      for old in $(gh release view "$app" --json assets --jq '.assets[].name'); do
        [ -f "$dir$old" ] || gh release delete-asset "$app" "$old" --yes
      done
      gh release edit "$app" --title "$title" --notes "Built from $sha."
    else
      gh release create "$app" "${files[@]}" --target "$sha" --latest=false --title "$title" --notes "Built from $sha."
    fi
    # Last: the tag says what was released, so a release that failed is made again by the next run.
    git tag -f "$app" "$sha" && git push -f origin "refs/tags/$app"
    echo "Released: https://github.com/$repo/releases/tag/$app"
  done
}

case ${1:-} in
  plan) shift; plan "$@" ;;
  version) version "$2" ;;
  build) build "$2" ;;
  publish) publish "$2" ;;
  *) echo "Use: $0 plan [app…] | version <app> | build <app> | publish <dir>" >&2; exit 1 ;;
esac
