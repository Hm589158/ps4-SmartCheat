#!/usr/bin/env python3
"""Writes the app source that SideStore and AltStore read to install and update the iPhone app.

usage: ios-source.py <ipa> <download url> <owner/repository> <output.json>

Version, build number and permissions come from the app itself, because the stores refuse an app that does not match.
"""
import datetime
import hashlib
import json
import pathlib
import plistlib
import sys
import zipfile

ipa, url, repository, out = sys.argv[1:5]
with zipfile.ZipFile(ipa) as z:
    info = plistlib.loads(z.read("Payload/SmartCheat.app/Info.plist"))
data = pathlib.Path(ipa).read_bytes()
home = f"https://github.com/{repository}"
icon = f"https://raw.githubusercontent.com/{repository}/main/ios/SmartCheat/Assets.xcassets/AppIcon.appiconset/AppIcon.png"
description = (
    "Finds and changes values in offline games on a jailbroken PS4 in your home network, and exports cheats for "
    "GoldHEN. Needs a PS4 with GoldHEN and ps4debug-NG. Not for online games."
)
source = {
    "name": "PS4 SmartCheat",
    "subtitle": "Memory scanner and cheat maker for a jailbroken PS4",
    "website": home,
    "iconURL": icon,
    "tintColor": "#0B3D91",
    "apps": [{
        "name": "SmartCheat",
        "bundleIdentifier": info["CFBundleIdentifier"],
        "developerName": repository.split("/")[0],
        "subtitle": "Memory scanner and cheat maker for a jailbroken PS4",
        "localizedDescription": description,
        "iconURL": icon,
        "tintColor": "#0B3D91",
        "category": "utilities",
        "versions": [{
            "version": info["CFBundleShortVersionString"],
            "buildVersion": info["CFBundleVersion"],
            "date": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "localizedDescription": f"See {home}/releases for what changed.",
            "downloadURL": url,
            "size": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "minOSVersion": info["MinimumOSVersion"],
        }],
        "appPermissions": {
            "entitlements": [],
            "privacy": {k: v for k, v in info.items() if k.startswith("NS") and k.endswith("UsageDescription")},
        },
    }],
    "news": [],
}
pathlib.Path(out).write_text(json.dumps(source, indent=2) + "\n")
