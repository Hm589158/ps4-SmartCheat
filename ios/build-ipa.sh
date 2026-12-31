#!/bin/bash
# Builds the iPhone app without a signature and packs it twice:
#   PS4-SmartCheat-v<version>.ipa   for SideStore, AltStore and other tools that sign it with your Apple ID
#   PS4-SmartCheat-v<version>.tipa  the same app for TrollStore, which signs it for good
#   ios/build-ipa.sh <version> <build number> <output folder>
set -euo pipefail
VERSION="$1"; BUILD="$2"
mkdir -p "$3"; OUT="$(cd "$3" && pwd)"
cd "$(dirname "$0")"

xcodebuild build -quiet -project SmartCheat.xcodeproj -scheme SmartCheat -configuration Release \
  -destination "generic/platform=iOS" -derivedDataPath build/derived-release \
  MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$BUILD" CODE_SIGNING_ALLOWED=NO

APP=build/derived-release/Build/Products/Release-iphoneos/SmartCheat.app
[ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$APP/Info.plist")" = "$VERSION" ]
[ "$(lipo -archs "$APP/SmartCheat")" = "arm64" ]

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
mkdir "$STAGE/Payload"
cp -R "$APP" "$STAGE/Payload/"
IPA="$OUT/PS4-SmartCheat-v$VERSION.ipa"
rm -f "$IPA" "${IPA%.ipa}.tipa"
(cd "$STAGE" && zip -qry "$IPA" Payload)
cp "$IPA" "${IPA%.ipa}.tipa"
ls -l "$OUT"
