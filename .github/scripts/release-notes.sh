#!/usr/bin/env bash
# Writes the GitHub release notes (Markdown) for one build to stdout.
#   release-notes.sh <version-name> <kind: release|test> <apk-file-name> <commit-sha>
# The "What's new" section is the matching "## <x.y.z>" section of CHANGELOG.md.
set -euo pipefail

VERSION_NAME="$1"   # e.g. 1.0.0-build.46 or 1.0.0
KIND="$2"
APK="$3"
SHA="$4"
BASE="${VERSION_NAME%%-*}"            # 1.0.0
# Changelog heading for this build: 1.0.0-beta.53 -> 1.0.0-beta, 1.0.0-build.46 -> 1.0.0
CHAN="$(echo "$VERSION_NAME" | sed -E 's/-build\.[0-9]+$//; s/(-beta)\.[0-9]+$/\1/')"
BETA=no; case "$VERSION_NAME" in *-beta*) BETA=yes ;; esac
# Automatic releases (v1.0.1, v1.0.2…) are the public beta build.
[ "${CHANNEL:-}" = "beta" ] && BETA=yes
REPO="${GITHUB_REPOSITORY:-Hm589158/ps4-SmartCheat}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"

FILES="https://github.com/${REPO}/releases/download/v${VERSION_NAME}"
IOS="PS4-SmartCheat-v${VERSION_NAME}"

changes="$(awk -v v="## ${BASE}" -v full="## ${VERSION_NAME}" -v chan="## ${CHAN}" '
  $0 == v || index($0, v " ") == 1 || $0 == full || index($0, full " ") == 1 || $0 == chan || index($0, chan " ") == 1 { on = 1; next }
  on && /^## / { exit }
  on { print }
' "$ROOT/CHANGELOG.md")"
# No section for this exact version: use the newest section (the current changes).
[ -n "${changes//[[:space:]]/}" ] || { changes="$(awk '/^## / { n++; if (n == 2) exit; if (n == 1) { next } } n == 1 { print }' "$ROOT/CHANGELOG.md")"; CHAN="$(grep -m1 '^## ' "$ROOT/CHANGELOG.md" | sed 's/^## //')"; }
[ -n "${changes//[[:space:]]/}" ] || changes="See [CHANGELOG.md](https://github.com/${REPO}/blob/main/CHANGELOG.md)."

# Links inside the repository work in CHANGELOG.md but not on the release page.
changes="$(sed "s#](docs/#](https://github.com/${REPO}/blob/main/docs/#g" <<< "$changes")"

if [ "$KIND" != release ]; then
  cat <<EOF
> [!NOTE]
> Test build, signed with a debug key. If Android reports a signature conflict, uninstall the previous build first.

EOF
fi

cat <<EOF
## What's new

${changes}

## Download

| Your phone | File |
|:--|:--|
| Android 8.0 or newer | [${APK}](${FILES}/${APK}) |
| iPhone or iPad on iOS 14.0 to 16.6.1, 16.7 RC or 17.0 | [${IOS}.tipa](${FILES}/${IOS}.tipa), installed with TrollStore |
| iPhone or iPad on any other version from iOS 15.0 | [${IOS}.ipa](${FILES}/${IOS}.ipa), installed with SideStore |

The [iPhone guide](https://github.com/${REPO}/blob/main/docs/IOS.md) explains both ways step by step. The iPhone files
carry no signature, TrollStore or SideStore adds it on your phone. On Android the app installs over the previous version
and keeps your cheats and settings.

You also need the latest [ps4debug-NG](https://github.com/Pharaoh2k/ps4debug-NG/releases/latest) by Pharaoh2k running on
the PS4. Other ps4debug payloads are not supported. New here? Follow the
[install guide](https://github.com/${REPO}#install).

## Supported firmware

5.05 to 14.05, [see the full list](https://github.com/${REPO}#supported-firmware).

EOF
if [ "$BETA" = yes ]; then
  cat <<EOF
SmartCheat is in beta and most tools still need testing on real consoles. If something works or breaks for you, please
[send a report](https://github.com/${REPO}/issues/new?template=hardware_report.yml).

EOF
fi
echo "<sub>Built from <a href=\"https://github.com/${REPO}/commit/${SHA}\">${SHA:0:7}</a></sub>"
