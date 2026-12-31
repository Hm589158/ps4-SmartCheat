# SmartCheat on iPhone and iPad

The iPhone app is the same app as on Android, with the same tools. What differs is how you install it, because Apple
only lets apps from the App Store stay on a phone for good. Which file you need depends on your iOS version. You find it
under *Settings → General → About*.

| Your iOS version | File | How long it stays |
|:--|:--|:--|
| 14.0 to 16.6.1, 16.7 RC or 17.0 | `.tipa` with TrollStore | For good |
| Everything else from 15.0 | `.ipa` with SideStore | 7 days at a time, SideStore renews it on the phone |

16.7 RC is build 20H18. The normal 16.7 and every version from 17.0.1 do not work with TrollStore and never will.

Both files are on the [releases page](https://github.com/Hm589158/ps4-SmartCheat/releases/latest). They are the same app.

## With TrollStore

1. Install TrollStore if you do not have it yet. The [iOS guide](https://ios.cfw.guide/installing-trollstore) shows the
   right way for your device and version.
2. Download the `.tipa` file in Safari.
3. Open it from the Files app, tap the share button and pick **TrollStore**, then **Install**.

That is all. The app needs no renewal. To update, install the new file the same way. Your cheats and settings stay.

## With SideStore

You need a computer once, for the first setup. After that everything happens on the phone.

1. Set up SideStore with its [official guide](https://docs.sidestore.io/docs/installation/prerequisites). It asks for an
   Apple account. A second one made only for this is a good idea.
2. In SideStore open **Sources**, tap **+** and add this address:

   ```
   https://github.com/Hm589158/ps4-SmartCheat/releases/latest/download/sidestore.json
   ```

3. Open the new source and install **SmartCheat**. Updates show up in SideStore too.

An app installed with a free Apple account runs for 7 days. SideStore renews it when you tap the day counter, and it also
tries on its own while its VPN is on. If the time runs out, the app does not open until you renew it. Your cheats and
settings are still there afterwards.

A free account can have three such apps at the same time, and SideStore is one of them.

If renewing every week bothers you, a paid Apple developer account (99 USD a year) signs the app for a year. SideStore
works with that account as well. Stay away from sites that sell or give away shared enterprise certificates. Apple
revokes them all the time, and you hand your phone to whoever runs the site.

## First start

At the first connection iOS asks whether SmartCheat may find devices on your local network. Allow it, then tap
**Connect** again. Without this permission the app cannot reach the PS4. You can change it later under *Settings →
Privacy & Security → Local Network*.

## What is different from Android

- **Keep the app on the screen.** iOS stops apps in the background after a few seconds. The screen stays on while you are
  connected. If you leave the app, frozen values are released and a running debugger session ends, so the game never
  stays paused. The connection comes back when you return.
- **Files.** Exports and imports use the Files app.

## Build it yourself

You need a Mac with Xcode 16.4 or newer, JDK 17, the Android SDK and Rust. If Xcode does not find the Android SDK, write
its path into `android/local.properties`, for example `sdk.dir=/Users/you/Library/Android/sdk`.

```bash
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
open ios/SmartCheat.xcodeproj            # pick your team under Signing & Capabilities, then run
ios/build-ipa.sh 1.0.0 1 dist            # or build the unsigned IPA and TIPA
ios/test.sh                              # UI test on the simulator with a simulated PS4
```
