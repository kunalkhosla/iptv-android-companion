<p align="center">
  <img src="docs/banner.svg" alt="Khouch Potato" width="100%">
</p>

# Khouch Potato for Android: TV, phone and tablet

Native clients for [Khouch Potato](https://github.com/kunalkhosla/iptv-webui), a
self-hosted front end for an Xtream Codes IPTV panel. You need a running
`iptv-webui` server; there is no standalone mode. The apps are thin clients, so
profiles, history, filtering, transcoding and TMDB data come from the server and
stay in step with the web.

| App | Module | UI |
|---|---|---|
| Android TV | `:app` | Compose for TV, D-pad |
| Phone and tablet | `:app-phone` | Material 3, touch, adaptive |

Kotlin, media3 / ExoPlayer, min SDK 26.

> Every screenshot below uses a fake server with invented titles, channels,
> people and generated artwork.

## Screenshots

### TV

| Home | Focused tile expanding into its preview |
|---|---|
| ![TV home](docs/screenshots/tv-home.png) | ![Tile preview](docs/screenshots/tv-tile-preview.gif) |

| Top 10 in your house | Preview card |
|---|---|
| ![Top 10](docs/screenshots/tv-top10.png) | ![Preview card](docs/screenshots/tv-preview.png) |

| Title page | Live guide |
|---|---|
| ![Title page](docs/screenshots/tv-title.png) | ![Guide](docs/screenshots/tv-guide.png) |

### Phone

| Home | Title page | Trailer playing | Live |
|---|---|---|---|
| ![Home](docs/screenshots/phone-home.png) | ![Title](docs/screenshots/phone-title.png) | ![Trailer](docs/screenshots/phone-trailer.gif) | ![Live](docs/screenshots/phone-live.png) |

### Tablet

![Tablet home](docs/screenshots/tablet-home.png)

## Features

Which features appear also depends on the server's configuration and on whether
you are the server's owner. Details and limits:
[iptv-webui docs](https://github.com/kunalkhosla/iptv-webui/tree/main/docs).

### Both apps

| Area | What you get |
|---|---|
| Profiles | Picker, kids profiles, parental PIN |
| Browse | Mixed Home, Movies, Series, Live; Continue Watching (long-press to remove), Top 10, New episodes, New trailers, For You, collections, "See all" |
| Search | Titles, programmes and people; "Watch in" picker for language and quality copies |
| Title pages | Resume, My List (TV) or Watch Later (phone), thumbs, trailer, cast and director, more like this, season and episode details |
| Live | Time-grid guide, reminders, match alerts, buffering rescue with undo, rewind on archived channels |
| Playback | Speed 0.75x to 1.5x (not at the live edge), subtitles, audio tracks, skip intro / credits, scrub thumbnails, autoplay with "Still watching?", pause keep-alive |
| Extras | Movie night, Notify me |

Limits worth knowing:

- Rewind / catch-up has only been tested against a fake panel; behaviour with a
  real provider is unverified.
- Skip markers and scrub thumbnails exist only for some titles.
- Most panels allow one stream, so a second viewer displaces the first.

### TV only

| Feature | Notes |
|---|---|
| Top bar | Home, Movies, Series, Live, Library (My List, server library, History) |
| Focused-tile previews | Settings > Previews: on / off, delay (1.5, 2.5 or 4 s), sound. OK on a stream preview continues into the player |
| Trailer previews | On the hero and title pages |
| Remote | On-demand: LEFT / RIGHT seek. Live: channel up / down, number keys jump to favourites, LEFT returns to the previous channel |
| Subtitle style | Size, background and colour, per device |
| Unlock by phone | The PIN pad shows a QR code and a 4-letter code |
| Play-on-TV target | Accepts titles and controls from the phone app |

### Phone and tablet only

| Feature | Notes |
|---|---|
| Play on TV | Send a title to a Khouch TV and control it |
| Continue here | Take over what another device is playing |
| Chromecast | Pick a device, then play; no subtitles while casting; not for kids profiles |
| Offline downloads | 720p copies prepared by the server |
| Save to home server (Disk) | Owner account, adult profile |
| Unlock | Approve a TV's PIN screen, or open a locked profile with a fingerprint. Any fingerprint enrolled on the phone works |
| Trailer previews | Muted; Settings > Trailers: Wi-Fi only (default), Always, Off |
| Title links | `https://<your-server>/open/...` opens the title, when built with your host (see Build); never auto-plays |
| Player | Immersive, touch gestures, picture-in-picture, episodes sheet |
| Tablet layout | Navigation rail, wide billboard, adaptive grids |

## Build

JDK 17 and the Android SDK (platform 34).

```bash
./gradlew :app:assembleDebug :app-phone:assembleDebug
```

| Output | Use |
|---|---|
| `app/build/outputs/apk/debug/app-debug.apk` | TV development build (slow on weak devices) |
| `app/build/outputs/apk/tv/app-tv.apk` (`:app:assembleTv`) | Optimised TV build for daily use |
| `app-phone/build/outputs/apk/debug/app-phone-debug.apk` | Phone and tablet |

Optional build-time settings for the TV app's `debug` and `tv` builds only, empty
by default (environment variable or Gradle property): `DEFAULT_SERVER_URL`,
`AUTO_LOGIN_USER`, `AUTO_LOGIN_PASS`. Do not share an APK built with credentials
in it.

Phone title links: the host is not in the source. Build with
`-PappLinkHost=<your-host>` or the environment variable `APP_LINK_HOST` (without
either, the host of an https `DEFAULT_SERVER_URL` is used, else a placeholder
that opens no links) and set `ANDROID_APP_LINKS` on the server.

## Install

Enable developer options and USB or network debugging on the device (wireless
debugging uses a paired port instead of 5555), then:

```bash
adb connect <device-ip>:5555
adb install -r app/build/outputs/apk/tv/app-tv.apk                      # TV
adb install -r app-phone/build/outputs/apk/debug/app-phone-debug.apk    # phone / tablet
```

First run: enter the server URL, sign in with your server account, pick a
profile. The session is remembered; the TV app keeps the sign-in encrypted on
the device so it can renew an expired one.

### Older Fire TV Sticks (API 25)

The TV app needs API 26. For a Fire OS 6 stick that stops at API 25, build with
`./gradlew :app:assembleDebug -PminSdk=25`.

## Layout

| Path | Contents |
|---|---|
| `app/` | TV app, including its own copy of the data layer |
| `app-phone/` | Phone and tablet app |
| `core/` | API, repository, models and shared logic used by the phone app |
| `fonts/` | Bebas Neue, Manrope and the shared icons |
| `docs/architecture/` | Background notes, partly older than this page: [Modules](docs/architecture/modules.md), [clients and server](docs/architecture/clients-and-server.md), [building](docs/architecture/building.md) |

An API change in `iptv-webui` has to be made in both `core/` and the TV app's
data layer.
