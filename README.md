# Veil

**A calm, private home screen for Android TV.** Veil replaces your TV's home screen with a clean, cinematic
one: big artwork, what you're watching, your apps, and nothing else. No ads, no "recommended for you",
no tracking.

![Home](screenshots/01-home.png)

| | |
|---|---|
| ![Colours from the artwork](screenshots/02-home-colours-from-artwork.png) | ![Title logos](screenshots/03-home-title-logo.png) |
| ![Privacy panel](screenshots/04-privacy-panel-nextdns.png) | ![Veil menu](screenshots/05-veil-menu.png) |
| ![Synced lyrics](screenshots/07-music-synced-lyrics.png) | ![Word-by-word lyrics](screenshots/08-music-word-by-word-lyrics.png) |
| ![Visualizer](screenshots/10-visualizer-1.png) | ![Visualizer settings](screenshots/09-visualizer-settings.png) |

More in [`screenshots/`](screenshots).

## Install (beta)

One command on a computer on the same Wi-Fi as the TV. No keys, no building, no USB:

```powershell
# Windows (PowerShell)
irm https://trbrnt.github.io/Veil/install.ps1 | iex
```
```sh
# macOS / Linux
curl -fsSL https://trbrnt.github.io/Veil/install.sh | bash
```

Turn on **Developer options** on the TV first (Settings → System → About → click *Build* 7 times), then
**Wireless debugging** (or USB/Network debugging). The installer pairs with the TV using the code it shows,
saves the TV's settings so everything can be undone, installs the latest official release from
[Releases](https://github.com/trbrnt/Veil/releases) (checksum verified) and opens Veil's setup on your phone:
tracker, TMDB account, ad blocking, theme. Veil then updates itself from inside the Veil menu. Run it again
and choose **Remove Veil** to put everything back.

> **Beta:** so far it's tested on the Google TV Streamer. Feedback and issues are welcome. The installer
> scripts are open source on the [`gh-pages`](https://github.com/trbrnt/Veil/tree/gh-pages) branch.

Prefer to build it yourself (or change the code)? Give this repo to an AI coding agent and ask it to follow
**[`AGENT_INSTALL.md`](AGENT_INSTALL.md)**.

## What you get

- **Home**: full-screen artwork of the show or film you're on, with its title logo and a slow pan and zoom.
  The accent colour follows the artwork. Rows for **Continue watching** (from your **Trakt**, **Simkl**,
  **MDBList** or **WeTrakr** account, your pick; opens the episode in **Nuvio** or **Stremio**, ready to stream) and your
  **apps** (pin and reorder them). Clock and weather at the top.
- **Privacy pill**: one switch for system-wide ad and tracker blocking via encrypted DNS (NextDNS if you
  have it, otherwise AdGuard DNS), with "pause for 15 minutes / 1 hour" for sites that break. With NextDNS
  it also shows how many trackers it blocked.
- **Veil Ambient** (screensaver): a slow slideshow of dramatic landscape and nature photos (storms,
  aurora, volcanoes, the Milky Way, glaciers…), or of your Continue Watching artwork. While music plays (Spotify etc.) it shows
  the album art with **synced lyrics** (word by word when available), or a full-screen **music visualizer**
  that picks out the kick, snare, hi-hats and vocals, locks onto the tempo and pulses on the beat. In December
  it switches to a **Christmas mode**: winter presets with falling snow, stars that sparkle with the sleigh
  bells and tree lights that pulse with the music (one switch to turn it off).
- **Themes**, colours taken from the artwork, glassy cards that catch the light, soft UI sounds, seasonal
  touches (snow in December) and a wake-up intro when the TV turns on.
- **Made for weak TV hardware**: everything heavy is pre-rendered, and it was profiled on a real device.

## Requirements

- An Android TV or Google TV, **Android 9 or newer**, controllable over ADB (developer options).
- A computer (Windows, macOS or Linux), once, for the installer.

The rest of this section is for **building from source**. That needs JDK 17 and the Android SDK command-line
tools (Gradle comes with the repo, `source/gradlew`). No keys are required: the build uses Veil's shared
apps, and everything personal is set on the TV with the phone setup. Optional keys:

| Key | Needed for | Where |
|---|---|---|
| TMDB API key | Not needed: Veil's shared TMDB app is built in. Optional, to use your own | themoviedb.org → Settings → API |
| Trakt / Simkl / MDBList / WeTrakr client ID | Not needed: Veil's shared apps are built in. Optional, to use your own | trakt.tv/oauth/applications, simkl.com/settings/developer, mdblist.com/developer, wetrakr.com/profile/settings/api |
| NextDNS profile + API key | NextDNS blocking and the blocked counter (optional) | my.nextdns.io |

Keys go in `source/keys.properties` (copy `keys.properties.example`), which git ignores. Continue
Watching works out of the box through Veil's shared tracker apps (`source/trakt.properties`,
`simkl.properties`, `mdblist.properties` and `wetrakr.properties`, public on purpose: TV sign-in apps have no secret). Your
*account* is never put into the app: on the **Connect** screen you pick Trakt, Simkl, MDBList or WeTrakr and sign in
on your phone by scanning a QR code (or typing a short code), like any TV app. One tracker is connected at a
time. To use your own Trakt app instead, pick **Use your own Trakt app** on the Connect Trakt screen and
enter its Client ID with the remote, or set `TRAKT_CLIENT_ID` in `keys.properties` (likewise
`SIMKL_CLIENT_ID` / `MDBLIST_CLIENT_ID` / `WETRAKR_CLIENT_ID`).

Which app opens your shows is chosen once in the Veil menu (**Play shows with**: Nuvio or Stremio). Both
open the exact episode, ready to pick a stream.

## Permissions, and why

A TV can't ask for these with a pop-up, so they're granted over ADB (the install guide explains each one first).

| Permission | What it's used for | What it does **not** do |
|---|---|---|
| Home screen + Home-button helper (accessibility service) | Makes the remote's Home button open Veil | Sees only the Home key and which app is in front. It can't read the screen or other keys |
| Notification access | Reads "now playing" (song, artist, cover) from media apps | Ignores the contents of your notifications |
| Audio (RECORD_AUDIO) | The visualizer reads the TV's **output** loudness live | No microphone. Nothing is recorded, stored or sent |
| Secure settings (WRITE_SECURE_SETTINGS) | Turns the Private DNS blocking on and off; keeps the Home helper enabled | Nothing else |
| Internet | The services below | - |

## Privacy

- **No accounts, analytics, ads or Veil servers.** Veil talks directly to these services over HTTPS:
  - **TMDB**: titles of what you're watching, to get artwork.
  - **Trakt, Simkl, MDBList or WeTrakr** (only the one you connect): reads your watch progress with your own login
    and, only when you ask, marks items watched or removes them from Continue Watching (clears paused
    progress; for shows, Trakt hides it from progress, Simkl moves it to "On hold", MDBList marks it
    dropped, WeTrakr puts it on hold, all undoable on the service). Veil checks the service's "last activity" at
    most once a minute and only fetches the part that changed (plus a refresh every few hours for new
    airings), as the services' sync guides ask.
  - **Open-Meteo**: your chosen city, for the weather.
  - **LRCLIB**: the song currently playing (title, artist, album, length), to get lyrics.
  - **Wallhaven**: plain searches such as "Iceland" or "storm clouds", plus each result's tags, for the
    Ambient photos (a few hundred small requests once a day, then the photos themselves). Nothing about
    you is sent. Switch Ambient to Continue Watching in the Veil menu to stop it.
  - **NextDNS API**: your blocked-tracker stats, if set up.
  - **GitHub**: once a day, asks for the date of Veil's latest code change, to show "update available"
    in the Veil menu. Nothing about you is sent. Switch it off in the Veil menu, or with
    `UPDATE_CHECK=false` in `keys.properties`.
- **Your tracker login** stays on the TV, in Veil's private storage (excluded from Android backups).
  Switching to another tracker signs Veil out of the old one.
- **DNS blocking is off until you turn it on.** It uses Android's built-in Private DNS, so it covers every
  app on the TV, and it can be paused or switched off at any time.

## Updating

When a newer Veil is out, a small dot appears on the "veil" button and the Veil menu says **Update
available**. With the installer's official release, choose **Update now**: Veil downloads it from GitHub,
checks it and installs it (Android may ask you to confirm). If you built Veil yourself, ask your AI agent to
update it: it follows the *Updating Veil* section of [`AGENT_INSTALL.md`](AGENT_INSTALL.md). Your
permissions, sign-in and settings stay as they are either way.

## Undo

Run the installer again and choose **Remove Veil**: it restores the home screen, screensaver, DNS and
accessibility settings it saved before installing, and removes Veil. If you built Veil yourself, the install
guide has the agent save your TV's current settings and write an **undo script** for your TV first. Running it brings back your original home screen, screensaver, DNS and permissions. Veil itself can
then be removed with `adb uninstall dev.veil.launcher`. Nothing on the TV's system is removed or modified.

## Building

```sh
cd source
cp keys.properties.example keys.properties   # then fill in your keys
./gradlew assembleRelease                    # → app/build/outputs/apk/release/app-release.apk
```
See [`AGENT_INSTALL.md`](AGENT_INSTALL.md) for installing, permissions and performance notes.

## Credits

- Built with [Claude Code](https://claude.com/claude-code). Kotlin + Jetpack Compose for TV.
- Artwork and logos from [TMDB](https://www.themoviedb.org). *This product uses the TMDB API but is not
  endorsed or certified by TMDB.*
- Watch progress from [Trakt](https://trakt.tv), [Simkl](https://simkl.com), [MDBList](https://mdblist.com) or [WeTrakr](https://wetrakr.com).
  *Veil uses Trakt but is not endorsed or certified by Trakt.* The four services' app icons are shown on
  the Connect screen only to identify them.
- Lyrics from [LRCLIB](https://lrclib.net), weather from [Open-Meteo](https://open-meteo.com) (CC BY 4.0).
- Ambient photos from [Wallhaven](https://wallhaven.cc), shown straight from its servers and never stored
  in this repo. Wallhaven doesn't give license details for its pictures; they belong to their photographers.
  Veil keeps only real photos (checked by their tags) from its SFW, General category.
- [Manrope](https://github.com/sharanda/manrope) font, under the SIL Open Font License 1.1
  ([`licenses/OFL-Manrope.txt`](licenses/OFL-Manrope.txt)).
- NextDNS, Trakt, Simkl, MDBList, WeTrakr, TMDB, Wallhaven, Spotify, Nuvio and Stremio are trademarks of their owners. Veil isn't affiliated with any of them.

## License

[GPL-3.0](LICENSE). You're free to use, change and share Veil. If you share a modified version, it has to
be open source under the same license.
