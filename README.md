<div align="center">

<img src="assets/logo.svg" width="76" height="76" alt="">

# Veil

**A calm, private home screen for Google TV and Android TV, with a phone companion.**<br>
Big artwork, what you're watching, your apps, and a store of open-source TV apps. No ads, no "recommended for you", no tracking.

[![Latest release](https://img.shields.io/github/v/release/trbrnt/Veil?include_prereleases&sort=semver&filter=v*&label=release&color=D9FF6B&labelColor=15171C&style=flat-square)](https://github.com/trbrnt/Veil/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-D9FF6B?labelColor=15171C&style=flat-square)](LICENSE)
[![Android TV 9+](https://img.shields.io/badge/Android_TV-9%2B-D9FF6B?labelColor=15171C&style=flat-square)](#install)
[![Downloads](https://img.shields.io/github/downloads/trbrnt/Veil/total?label=downloads&color=D9FF6B&labelColor=15171C&style=flat-square)](https://github.com/trbrnt/Veil/releases)

[**Website**](https://trbrnt.github.io/Veil/) &nbsp;·&nbsp; [**Install**](#install) &nbsp;·&nbsp; [Features](#features) &nbsp;·&nbsp; [Store](#store) &nbsp;·&nbsp; [Phone companion](#phone-companion) &nbsp;·&nbsp; [Privacy](#privacy) &nbsp;·&nbsp; [Releases](https://github.com/trbrnt/Veil/releases)

<br>

<img src="screenshots/01-home.png" alt="Veil home screen: full-screen artwork of the show you're watching, Continue Watching and your apps" width="100%">

</div>

<br>

## Install

> [!NOTE]
> Veil is made and tested on the Google TV Streamer; reports from other TVs are very welcome in [Issues](https://github.com/trbrnt/Veil/issues).

<img src="assets/installer-app.png" align="right" width="290" alt="The Veil app on a phone, installing Veil on a TV: paired, connected, downloaded with the checksum verified, the TV's settings saved">

**Install it from your Android phone.** No computer, no cables, no keys: the **Veil** phone app does everything over Wi-Fi, and stays on as your [phone companion](#phone-companion) afterwards.

<a href="https://github.com/trbrnt/Veil/releases/download/installer/veil-installer.apk"><img src="assets/download-installer.svg" alt="Download the Veil app" height="54"></a><br>
<sub>Android app (APK) · free · open source ([`source/installer`](source/installer)) · always the latest version</sub>

1. **Turn on Developer options on the TV.** Settings › System › About, click *Build* 7 times. Then Developer options › **Wireless debugging** › *Pair device with pairing code*.
2. **Open the app and type the code.** It finds the TV by itself, saves its settings so everything can be undone, and installs the latest [release](https://github.com/trbrnt/Veil/releases) with its checksum verified. About two minutes.
3. **Set up Veil, right in the app.** Pick your tracker, ad blocking, weather and theme. From then on Veil **updates itself**, and so does the app.

<sub>Your phone may ask you to allow installing apps from your browser first. To remove Veil later, open the app, tap the gear and choose **Remove Veil**: it puts back the TV's own home screen, screensaver and settings.</sub>

<br clear="right">

<details>
<summary><b>No Android phone? Install from a computer instead</b></summary>
<br>

On a computer on the same Wi-Fi, run one command. It does the same steps; you finish by scanning the code on the TV with any phone.

```powershell
# Windows (PowerShell)
irm https://trbrnt.github.io/Veil/install.ps1 | iex
```

```sh
# macOS / Linux (Terminal)
curl -fsSL https://trbrnt.github.io/Veil/install.sh | bash
```

To remove Veil, run the same command and choose **Remove Veil**. The scripts are open source on the [`gh-pages`](https://github.com/trbrnt/Veil/tree/gh-pages) branch.

</details>

### Tested TVs

| TV or streamer | Android | Status |
|---|---|---|
| Google TV Streamer 4K | 14 | ✅ Works great (Veil is made on it) |

**Tried it on another TV?** [Tell us how it went](https://github.com/trbrnt/Veil/issues/new?template=1-tv-report.yml): it takes a minute and helps the next person.

<br>

## Features

<table>
<tr>
<td width="50%" valign="top">
<img src="screenshots/02-home-colours-from-artwork.png" alt="Continue Watching with colours from the artwork"><br>
<b>Continue watching, one press away</b><br>
<sub>Your progress from Trakt, Simkl, MDBList or WeTrakr. Press a show and it opens the exact episode in Nuvio or Stremio, ready to stream.</sub>
</td>
<td width="50%" valign="top">
<img src="screenshots/03-home-title-logo.png" alt="Title logo over full-screen artwork"><br>
<b>Cinematic artwork</b><br>
<sub>Full-screen art and title logos with a slow pan and zoom. The accent colour follows the artwork.</sub>
</td>
</tr>
<tr>
<td width="50%" valign="top">
<img src="screenshots/04-privacy-panel-nextdns.png" alt="Privacy panel with NextDNS stats"><br>
<b>One switch for ad blocking</b><br>
<sub>System-wide ad and tracker blocking with encrypted DNS (NextDNS or AdGuard DNS). Pause it for 15 minutes when a site breaks.</sub>
</td>
<td width="50%" valign="top">
<img src="screenshots/05-veil-menu.png" alt="The Veil menu"><br>
<b>Eight themes, your apps</b><br>
<sub>Pin and reorder your apps. Themes, glassy cards, soft UI sounds, snow in December.</sub>
</td>
</tr>
<tr>
<td width="50%" valign="top">
<img src="screenshots/07-music-synced-lyrics.png" alt="Synced lyrics in the screensaver"><br>
<b>Synced lyrics</b><br>
<sub>When music plays, the screensaver shows the album art with lyrics, word by word when available.</sub>
</td>
<td width="50%" valign="top">
<img src="screenshots/10-visualizer-1.png" alt="Music visualizer"><br>
<b>A visualizer that keeps the beat</b><br>
<sub>Picks out the kick, snare, hi-hats and vocals and locks onto the tempo. Landscape photos when nothing plays.</sub>
</td>
</tr>
</table>

**Made for weak TV hardware:** everything heavy is pre-rendered, and it's profiled on a real streamer. More pictures in [`screenshots/`](screenshots).

<br>

## Store

<img src="screenshots/13-store.png" alt="The Veil Store: open-source TV apps in sections like Home & photos and Tools, each with its own banner" width="100%">

Open-source TV apps, one press away. The **Store** button next to the Veil menu installs them straight from each developer's own GitHub releases and keeps them up to date. No Downloader app, no typing URLs, no account.

| | |
|---|---|
| **Checked twice** | Every new release is checked before it's listed (checksum, the developer's own signing key, the app's name), and the TV checks the download again before installing. A release signed with a different key is never offered |
| **Updates itself** | Apps the Store installed update quietly in the background (Android 12 and newer), never while you're using them. On older Android, press Update |
| **Leaves your apps alone** | An app you got from Google Play or another store keeps updating there; the Store never replaces it or installs an older version over a newer one |
| **The right file for your TV** | 32-bit or 64-bit, picked automatically |

<details>
<summary><b>The 37 apps in the Store</b></summary>
<br>

- **Watch:** TizenTube, SmartTube, NewPipe, Flow, Nuvio, Nuvio Arc, Nuvio KE, CloudStream, Jellyfin, Wholphin, Streamyfin, Moonfin, Nova Video Player, Just Player, mpv, Next Player, SmartTwitchTV, M3U, StreamVault
- **Listen:** Kreate, RadioDroid
- **Play:** Moonlight, Artemis, Lemuroid
- **Home & photos:** Immich, Home Assistant, Aves
- **Tools:** TV Bro, LocalSend, Syncthing, LeanKeyboard, Material Files, SD Maid SE, Key Mapper, Mouse Toggle, Proton VPN, Tailscale

In the Store, each section is sorted by GitHub stars, shown on every app.

The list is [`store/catalog.json`](store/catalog.json). A [GitHub Action](.github/workflows/store.yml) checks each app's new releases every 6 hours and publishes [`store.json`](https://github.com/trbrnt/Veil/blob/data/store.json) on the `data` branch, which Veil reads. Missing an app? [Suggest it in Issues](https://github.com/trbrnt/Veil/issues): it needs APKs in its GitHub releases and to work with a remote.

</details>

<br>

## Phone companion

<img src="assets/companion.png" alt="The Veil phone companion: a remote with a D-pad and typing, search that opens titles on the TV, and the More menu with settings, ad blocking, sleep timer, music, photos, guests, backup and updates" width="100%">

Your phone becomes a second screen for the TV. On the TV, open the **Veil menu → Phone companion** and scan the code (or type its 6-digit code in the Veil app). It works on **any phone**, iPhone included, in the browser; on Android the **Veil app** opens straight to it.

| | |
|---|---|
| **Playing** | Artwork, play/pause, skip, seek and TV volume for whatever is playing, in any app. Synced lyrics for songs |
| **Watch** | Your Continue Watching. Tap to play on the TV, mark watched or remove |
| **Remote** | A smooth D-pad, Back, Home and Ambient, and **typing into the TV's search fields** from your phone's keyboard. Open any app on the TV |
| **Search** | Find a movie or show and play it, or open its page, in Nuvio or Stremio |
| **Share to TV** | Share an IMDb, TMDB, Trakt or Letterboxd link from any app on Android and it opens on the TV |
| **More** | All of Veil's settings, ad blocking (pause, stats), a sleep timer, music & visualizer, **your own photos** in Ambient, guest invites, backup & restore, updates |

**Stays at home.** The phone talks straight to the TV over your Wi-Fi: no cloud, no account, no Veil server. The TV only answers devices on your home network, and only phones you paired. Guests get a time-limited invite with just the remote, what's playing and search; "Forget phones" on the TV signs every phone out.

<br>

## Privacy

- **No accounts, analytics, ads or Veil servers.** The TV talks to each service directly over HTTPS.
- **Your tracker login stays on the TV**, in Veil's private storage, excluded from Android backups.
- **Ad blocking is off until you turn it on.** It uses Android's built-in Private DNS, so it covers every app.
- **Nothing on the TV's system is removed.** Google's own home screen stays installed.
- **The Store installs only what you pick**, from each app's own GitHub releases, signed by its own developer.
- **The phone companion stays on your Wi-Fi.** Paired phones get a key the TV keeps only as a fingerprint; your photos are stored on the TV only, with location and camera details removed.
- **Install reports are opt-in and anonymous.** The installer (app or script) asks before sending one; Veil itself never does.

<details>
<summary><b>What Veil talks to, and why</b></summary>
<br>

| Service | What it gets |
|---|---|
| **TMDB** | Titles of what you're watching, to get artwork |
| **Trakt, Simkl, MDBList or WeTrakr** | Only the one you connect: reads your progress with your own login. Changes something only when you ask (mark watched, remove from Continue Watching), all undoable on the service. Checks "last activity" at most once a minute and fetches only what changed |
| **Open-Meteo** | Your chosen city, for the weather |
| **LRCLIB** | The song currently playing (title, artist, album, length), for lyrics |
| **Wallhaven** | Plain searches like "Iceland" or "storm clouds", for the Ambient photos. Nothing about you. Switch Ambient to Continue Watching to stop it |
| **NextDNS API** | Your blocked-tracker stats, if you use NextDNS |
| **GitHub** | Once a day, checks for a newer Veil. Nothing about you. Can be switched off in the Veil menu. The Veil phone app checks for its own updates the same way. The Store reads its app list from GitHub every few hours, and downloads the apps you install or update from their developers' GitHub releases |
| **Your phone** (companion) | Only over your home Wi-Fi, only paired phones. Posters in the phone's search load from TMDB's image server |

</details>

<details>
<summary><b>Install reports (installer only, if you say yes)</b></summary>
<br>

After connecting to your TV, the installer asks whether to send one anonymous report when it's done (Yes is preselected, No sends nothing). It helps the next person with the same TV: once 3 TVs of a model have Veil running, the installer shows "Works on your TV".

| Sent | Never sent |
|---|---|
| TV brand, model and codename (like *Philips 65PUS8505/12*) | Your name, accounts, Wi-Fi or IP address (not stored) |
| Android and Veil version, which installer (Windows, macOS, Linux or the phone app) | Apps, what you watch, anything from Veil's settings |
| Whether it worked, or the step and short error code where it stopped | The error message itself, or anything you typed |
| A random number made up on your computer or phone, so a TV is counted once | Anything that identifies your TV (serial number, Android ID, name) |

Reports are kept for 400 days. The code that receives them is in [`reports/`](reports), and the public list of working TVs is [`tvs.json`](https://github.com/trbrnt/Veil/blob/data/tvs.json) on the `data` branch.

</details>

<details>
<summary><b>Permissions, and why</b></summary>
<br>

A TV can't ask for these with a pop-up, so the installer grants them over ADB.

| Permission | What it's for | What it does **not** do |
|---|---|---|
| Home screen + Home-button helper (accessibility) | Makes the remote's Home button open Veil. For the phone companion: the D-pad, Back, and typing into the text field you're on | Sees only the Home key and which app is in front. Reads only the focused text field, and only when you type from your phone (never password fields). Nothing else on screen, no other keys |
| Notification access | "Now playing" (song, artist, cover) from media apps | Ignores the contents of your notifications |
| Audio (RECORD_AUDIO) | The visualizer reads the TV's **output** loudness | No microphone. Nothing is recorded, stored or sent |
| Secure settings | Turns Private DNS blocking on and off; keeps the Home helper on | Nothing else |
| Install packages | Veil's own updates from GitHub, and the Store's apps (checksum and the developer's signing key checked) | Installs nothing you didn't pick in the Store; updates only the apps the Store installed by itself |
| Uninstall requests | **Remove** in the Store opens Android's own "Uninstall?" window | Removes nothing without your OK |

</details>

<br>

## Build from source

Most people should use the installer above. If you want to change the code, Veil builds with JDK 17 and the Android SDK; Gradle comes with the repo.

<details>
<summary><b>Building it yourself</b></summary>
<br>

```sh
cd source
cp keys.properties.example keys.properties   # optional keys, see below
./gradlew assembleRelease                    # → app/build/outputs/apk/release/app-release.apk
```

No keys are required: the build uses Veil's shared TMDB and tracker apps, and everything personal is set on the TV with the phone setup. Optional keys go in `source/keys.properties` (git-ignored):

| Key | For |
|---|---|
| `TMDB_KEY` | Your own TMDB app instead of the shared one |
| `TRAKT_CLIENT_ID`, `SIMKL_CLIENT_ID`, `MDBLIST_CLIENT_ID`, `WETRAKR_CLIENT_ID` | Your own tracker app instead of the shared one |
| NextDNS profile + API key | NextDNS blocking and the blocked counter |

A build from source is signed with your own key, so it can't take official updates; switching to an official release later means uninstalling first.

**Using an AI coding agent?** Give it this repo and ask it to follow [`AGENT_INSTALL.md`](AGENT_INSTALL.md): it builds, installs and grants permissions step by step, backs up the TV first and writes an undo script.

</details>

<br>

## Credits

<details>
<summary>Services, fonts and trademarks</summary>
<br>

- Built with [Claude Code](https://claude.com/claude-code). Kotlin + Jetpack Compose for TV.
- Artwork and logos from [TMDB](https://www.themoviedb.org). *This product uses the TMDB API but is not endorsed or certified by TMDB.*
- Watch progress from [Trakt](https://trakt.tv), [Simkl](https://simkl.com), [MDBList](https://mdblist.com) or [WeTrakr](https://wetrakr.com). *Veil uses Trakt but is not endorsed or certified by Trakt.* The four services' icons are shown on the Connect screen only to identify them.
- Lyrics from [LRCLIB](https://lrclib.net), weather from [Open-Meteo](https://open-meteo.com) (CC BY 4.0).
- Ambient photos from [Wallhaven](https://wallhaven.cc), shown straight from its servers and never stored in this repo. They belong to their photographers; Veil keeps only real photos (checked by their tags) from the SFW, General category.
- QR codes are made on the TV with [ZXing](https://github.com/zxing/zxing) (Apache-2.0).
- The Veil phone app installs Veil over wireless debugging with [libadb-android](https://github.com/MuntashirAkon/libadb-android) (GPL-3.0-or-later or Apache-2.0), [Conscrypt](https://github.com/google/conscrypt) (Apache-2.0) and [Bouncy Castle](https://www.bouncycastle.org) (MIT-style license).
- [Manrope](https://github.com/sharanda/manrope) font, SIL Open Font License 1.1 ([`licenses/OFL-Manrope.txt`](licenses/OFL-Manrope.txt)).
- Google TV and Android TV are trademarks of Google LLC. NextDNS, Trakt, Simkl, MDBList, WeTrakr, TMDB, Wallhaven, IMDb, Letterboxd, Spotify, Nuvio and Stremio are trademarks of their owners. Veil isn't affiliated with any of them.

</details>

## License

[GPL-3.0](LICENSE). Use, change and share Veil freely; if you share a modified version, it has to be open source under the same license.
