<p align="center">
  <img src="docs/images/banner.png" alt="PS4 SmartCheat, memory scanner and cheat workbench for the PS4, on Android and iPhone" width="100%">
</p>

<p align="center">
  <a href="https://github.com/Hm589158/ps4-SmartCheat/releases/latest"><img src="https://img.shields.io/github/v/release/Hm589158/ps4-SmartCheat?sort=date&style=for-the-badge&label=release&labelColor=0b1f44&color=0070cc" alt="Latest release"></a>
  <a href="#supported-firmware"><img src="https://img.shields.io/badge/PS4_firmware-5.05_to_14.05-0070cc?style=for-the-badge&labelColor=0b1f44" alt="PS4 firmware 5.05 to 14.05"></a>
  <a href="#install"><img src="https://img.shields.io/badge/Android-8.0+-0070cc?style=for-the-badge&labelColor=0b1f44" alt="Android 8.0 or newer"></a>
  <a href="docs/IOS.md"><img src="https://img.shields.io/badge/iOS-14+-0070cc?style=for-the-badge&labelColor=0b1f44" alt="iOS 14 or newer"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-0070cc?style=for-the-badge&labelColor=0b1f44" alt="GPL-3.0"></a>
</p>

<p align="center">
  <a href="https://github.com/Hm589158/ps4-SmartCheat/releases/latest"><b>Download</b></a>
  &nbsp;·&nbsp; <a href="#install">Install</a>
  &nbsp;·&nbsp; <a href="#your-first-cheat">Your first cheat</a>
  &nbsp;·&nbsp; <a href="#what-it-can-do">Features</a>
  &nbsp;·&nbsp; <a href="#supported-firmware">Firmware</a>
  &nbsp;·&nbsp; <a href="#documentation">Docs</a>
</p>

<br>

Find a value in a running PS4 game, change it, track down the code behind it and turn the result into a GoldHEN cheat.
All of it from your phone, Android or iPhone.

SmartCheat talks over your home network to [ps4debug-NG](https://github.com/Pharaoh2k/ps4debug-NG), a debugger payload
running on the console. It is made for offline games and homebrew on a jailbroken PS4 you own.

<p align="center">
  <img src="docs/images/scanner.png" width="24%" alt="Memory scanner">
  <img src="docs/images/disassembler.png" width="24%" alt="Disassembler">
  <img src="docs/images/code-cave.png" width="24%" alt="Code cave editor">
  <img src="docs/images/cheat-library.png" width="24%" alt="Cheat library">
</p>

## Install

| You need | Where to get it |
|:--|:--|
| A jailbroken PS4 running GoldHEN | [GoldHEN](https://github.com/GoldHEN/GoldHEN) |
| The latest **ps4debug-NG** payload | [ps4debug-NG releases](https://github.com/Pharaoh2k/ps4debug-NG/releases/latest) |
| **SmartCheat** for Android 8.0 or newer | The `.apk` from the [releases](https://github.com/Hm589158/ps4-SmartCheat/releases/latest) |
| **SmartCheat** for iPhone and iPad | [Pick the file for your iOS version](docs/IOS.md) |

1. Start GoldHEN on the PS4.
2. Send the ps4debug-NG `.bin` file to your payload loader. The port is usually 9090, 9020 or 9021, depending on the
   jailbreak. From a computer:

   ```bash
   nc <PS4-IP> 9020 < ps4debug-ng.bin
   ```

3. Start the game.
4. Open SmartCheat on a phone in the same network, enter the PS4's IP address and tap **Connect**. The port is 744.

The running game is selected for you. The IP address is on the PS4 under *Settings → Network → View Connection Status*.

> [!IMPORTANT]
> Always use the latest version of **ps4debug-NG**, downloaded from the
> [official repository](https://github.com/Pharaoh2k/ps4debug-NG/releases/latest) by
> [Pharaoh2k](https://github.com/Pharaoh2k). SmartCheat is built on that project, and other ps4debug payloads are not
> supported.

## Your first cheat

Say you have 30 bullets.

1. In the **Scanner** tab, type `30` and tap **First scan**.
2. Fire a few shots, type the new number and tap **Next scan**. Repeat until only a few results are left.
3. Tap a result, enter the value you want and confirm the write.
4. Tap **+** next to the result to keep it in the game's address list, or save it as a cheat.

Looking for something without a visible number, like a health bar? Start with *Unknown initial value*, then narrow it
down with *Increased* and *Decreased*.

## What it can do

### Scan

Scans run on the PS4 itself, so only the matches cross your Wi-Fi. You can search for exact values, ranges, unknown
values and changes, in integers from 8 to 64 bits, Float and Double, plus byte patterns and text.

Once a value is found, the next scan can stay in the same part of memory. Health, stamina and ammo often sit close
together, which makes the second value much quicker to find. You choose which sections are searched.

### Edit

You see the old and new bytes before anything is written, and each write is read back to check that it worked. There is
undo, redo and freeze, and you can always go back to the original value. After a reconnect or a restart, nothing is
written again unless you ask for it.

Addresses inside the game executable survive restarts. For values that move each time, the pointer scanner finds a path
that leads back to them.

### Change the code

<img src="docs/images/debugger.png" align="right" width="230" alt="Register trace in the debugger">

*What writes* and *What accesses* show the instruction that touches an address, with its registers and call stack. From
there you can open it in the disassembler, type a replacement and switch it on or off.

When the new code needs more room, put it in a code cave. The original instructions are laid out for you to edit, and
`jmp return` takes you back to the game. A one-shot flag lets a change run only once per session.

The debugger adds breakpoints, single-stepping and a register trace. It uses hardware breakpoints, so the game's code is
left alone.

### Share it with GoldHEN

Cheats live in a library, sorted by game and version. Export them as GoldHEN JSON files and they appear in the GoldHEN
menu, with no phone needed. Before an export, SmartCheat checks for mistakes that could crash the console and leaves
those cheats out, telling you why. GoldHEN files can be imported too.

<br clear="both">

<details>
<summary><b>More screenshots</b></summary>
<br>
<p align="center">
  <img src="docs/images/tabs.png" width="24%" alt="Open tabs">
  <img src="docs/images/what-writes.png" width="24%" alt="What writes to an address">
  <img src="docs/images/pointer-scan.png" width="24%" alt="Pointer scan">
  <img src="docs/images/address-list.png" width="24%" alt="Address list">
</p>
<p align="center">
  <img src="docs/images/write-confirmation.png" width="24%" alt="Write confirmation">
  <img src="docs/images/memory-viewer.png" width="24%" alt="Memory viewer">
  <img src="docs/images/goldhen-export.png" width="24%" alt="GoldHEN export">
  <img src="docs/images/connection.png" width="24%" alt="Connection screen">
</p>
<p align="center">
  <img src="docs/images/tablet.png" width="97%" alt="Tablet layout">
</p>
</details>

<sub>Screenshots come from the automated UI tests, which use a simulated PS4.</sub>

## Supported firmware

Every firmware that ps4debug-NG 1.3.5 supports, 41 in total from **5.05 to 14.05**.

| | Versions |
|:--|:--|
| **14.xx** | 14.00, 14.02, 14.04, 14.05 |
| **13.xx** | 13.00, 13.02, 13.04, 13.50, 13.52 |
| **12.xx** | 12.00, 12.02, 12.50, 12.52 |
| **11.xx** | 11.00, 11.02, 11.50, 11.52 |
| **10.xx** | 10.00, 10.01, 10.50, 10.70, 10.71 |
| **9.xx** | 9.00, 9.03, 9.04, 9.50, 9.51, 9.60 |
| **8.xx** | 8.00, 8.03, 8.50, 8.52 |
| **7.xx** | 7.00, 7.02, 7.50, 7.51, 7.55 |
| **6.xx** | 6.71, 6.72 |
| **5.xx** | 5.05, 5.07 |

## Project status

SmartCheat is in beta. Connecting, scanning and editing have been used on a real PS4 with firmware 11.00, from an Android
phone. The iPhone app is new: it passes its tests on the iPhone simulator, but nobody has reported back from a real
iPhone yet. The other tools
and firmware versions have only been tested against the simulated PS4 so far, so reports from real consoles are very
welcome: [send a hardware report](https://github.com/Hm589158/ps4-SmartCheat/issues/new?template=hardware_report.yml).

> [!WARNING]
> ps4debug-NG accepts connections from any device on your network, so use it only on one you trust. SmartCheat connects
> to local addresses only by default and collects no data.

## Build it yourself

You need JDK 17 and the Android SDK. The iPhone app also needs a Mac, see [docs/IOS.md](docs/IOS.md#build-it-yourself).

```bash
cd android
./gradlew :app:assembleDebug              # build the APK
./gradlew :core:test                      # run the core tests, no Android SDK needed
./gradlew :mockserver:run --args="7440"   # simulated PS4, to try the app without a console
```

`core` holds the protocol, scanners and cheat logic, `ui` the interface shared by both phones (Compose Multiplatform),
`app` the Android app, `ios` the iPhone app and `mockserver` the simulated PS4. Contributions are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## Documentation

| Using the app | Under the hood |
|:--|:--|
| [iPhone and iPad](docs/IOS.md) | [Architecture](docs/ARCHITECTURE.md) |
| [Code caves](docs/CODE_CAVES.md) | [Protocol](docs/PROTOCOL.md) |
| [Watchpoints and breakpoints](docs/WATCHPOINTS.md) | [Scan performance](docs/PERFORMANCE.md) |
| [Compatibility](docs/COMPATIBILITY.md) | [Testing](docs/TESTING.md) |
| [Changelog](CHANGELOG.md) | [Release signing](docs/RELEASE_SIGNING.md) |
| | [Roadmap](docs/ROADMAP.md) |

## Credits

- [ps4debug-NG](https://github.com/Pharaoh2k/ps4debug-NG) by OSR (OpenSourcereR) and Pharaoh2k, the payload that makes
  this app possible. It builds on [ps4debug](https://github.com/jogolden/ps4debug) by jogolden and on the work of Ctn and
  SiSTRo. It is licensed under GPL-3.0 and is not included in this repository.
- [PS4CheaterNeo](https://github.com/avan06/PS4CheaterNeo) by avan06, a reference for the client and the cheat format.
- [GoldHEN](https://github.com/GoldHEN/GoldHEN) and its
  [cheat repository](https://github.com/GoldHEN/GoldHEN_Cheat_Repository).
- [iced](https://github.com/icedland/iced), the x86-64 decoder behind the disassembler.
- [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) by JetBrains, which lets one interface run
  on Android and iPhone.
- [SideStore](https://github.com/SideStore/SideStore) and [TrollStore](https://github.com/opa334/TrollStore), which make
  the iPhone app installable.

Released under the [GPL-3.0 license](LICENSE). PlayStation and PS4 are trademarks of Sony Interactive Entertainment, which
is not affiliated with this project.
