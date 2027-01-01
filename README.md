# EarLoft

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Wear OS](https://img.shields.io/badge/Wear_OS-3%2B-4285F4?logo=wearos&logoColor=white)
![Navidrome](https://img.shields.io/badge/Navidrome-supported-00A4EF)
![Jellyfin](https://img.shields.io/badge/Jellyfin-supported-00A4DC?logo=jellyfin&logoColor=white)
![Emby](https://img.shields.io/badge/Emby-supported-52B54B?logo=emby&logoColor=white)
![Plex](https://img.shields.io/badge/Plex-supported-E5A00D?logo=plex&logoColor=white)

**EarLoft** is an audio player for your *own* collection: **music**, **podcasts** and **audiobooks**. It plays the
files on your phone together with your self-hosted music server ([Navidrome](https://www.navidrome.org),
[Jellyfin](https://jellyfin.org), [Emby](https://emby.media) or [Plex](https://www.plex.tv)), your
[Audiobookshelf](https://www.audiobookshelf.org) server and plain WebDAV shares in **one app** – on your phone, on your Wear OS watch and in
Android Auto. Podcasts come straight from their public RSS feeds. No streaming subscription, no account with a third
party.

Why do you need yet another media player? Well, you don't. I built this app primarily for myself, because this is the way
I like to listen to music, podcasts and audiobooks. There are a lot of good apps that deliver a fantastic experience in
one or two of these areas, but not in all three. Or they want subscription money. Or, if they do cover all three, they
don't support Android Auto or Wear OS, or they can't keep all your media offline on the watch. That's why this app
exists.

<p>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/1_library.png"><img src="media/readme/phone_1_library.jpg" alt="Phone: music, podcasts and audiobooks in one app" width="150"></a>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/2_player.png"><img src="media/readme/phone_2_player.jpg" alt="Phone: player with synchronized lyrics" width="150"></a>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/3_podcasts.png"><img src="media/readme/phone_3_podcasts.jpg" alt="Phone: podcast episodes" width="150"></a>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/4_audiobooks.png"><img src="media/readme/phone_4_audiobooks.jpg" alt="Phone: audiobook player with speed, sleep timer and chapters" width="150"></a>
</p>
<p>
  <a href="fastlane/metadata/android/en-US/images/tenInchScreenshots/2_player.png"><img src="media/readme/tablet10_2_player.jpg" alt="10-inch tablet: player with the lyrics next to it" width="280"></a>
  <a href="fastlane/metadata/android/en-US/images/tenInchScreenshots/4_audiobooks.png"><img src="media/readme/tablet10_4_audiobooks.jpg" alt="10-inch tablet: audiobook player with the chapter list next to it" width="280"></a>
  <a href="fastlane/metadata/android/en-US/images/wearScreenshots/1_watch_home.png"><img src="media/readme/watch_1_watch_home.png" alt="Watch: what is on the watch" width="110"></a>
  <a href="fastlane/metadata/android/en-US/images/wearScreenshots/4_phone_playback.png"><img src="media/readme/watch_4_phone_playback.png" alt="Watch: controlling the phone's playback" width="110"></a>
</p>

*Phone, 10-inch tablet and Wear OS watch. Click a screenshot to see it in full size.*

## Features

- **Music** from Navidrome and other Subsonic servers, Jellyfin, Emby, Plex, WebDAV shares and your phone – one library
  without duplicates, gapless playback, ReplayGain, synchronized lyrics, mixes and statistics. Favorites, playlists and
  play counts sync with your server.
- **Podcasts** from any RSS or Atom feed, found in Apple Podcasts, Podcast Index, fyyd or ARD Sounds – automatic
  downloads, an editable "Continue listening" queue, chapters and transcripts, speed and silence trimming per podcast.
  Import and export as OPML, or as a database compatible with AntennaPod.
- **Audiobooks** from Audiobookshelf (API key or OpenID), WebDAV shares, ARD Sounds and your phone – progress and
  bookmarks sync with your server, chapters, speed per audiobook, sleep timer.
- **Offline first:** download anything; the library, covers and pictures stay on the device.
- **Wear OS:** load music, episodes and audiobooks onto the watch and listen with Bluetooth headphones, without the
  phone – or use the watch as a remote control.
- **Android Auto, Chromecast, home screen widgets** and voice search.
- **Sync between devices** (optional) through your own Google Drive or a gpodder server.
- **Private:** no ads, no analytics, no EarLoft server. Available in English and German.

➜ **[All features in detail](https://earloft.kleinabersmart.de/features/)**

## Installation

<a href="https://play.google.com/store/apps/details?id=de.kleinabersmart.earloft"><img src="media/readme/google-play-badge.png" alt="Get it on Google Play" height="80"></a>

Get EarLoft on [Google Play](https://play.google.com/store/apps/details?id=de.kleinabersmart.earloft). For the watch,
install it from the Play Store on your watch. You can also download the APKs from the
[Releases page](https://github.com/TinyScripter/EarLoft/releases) or build it yourself (see
[CONTRIBUTING.md](CONTRIBUTING.md)). Requires Android 8.0 or newer; the watch app needs Wear OS 3 or newer and the phone
app.

The Play Store builds are signed differently from the APKs on GitHub, so one can't update the other. To switch, create a
backup file under **Settings → Sync and backup → Create backup**, uninstall the app, install the other build and restore the backup.

At the first start a short setup guides you through your sources. Step by step: [Getting started](https://earloft.kleinabersmart.de/getting-started/).

## Documentation

- [Features](https://earloft.kleinabersmart.de/features/) – everything the app does, area by area
- [Sources and servers](https://earloft.kleinabersmart.de/sources/) – Navidrome, Jellyfin, Emby, Plex, Audiobookshelf, WebDAV, feeds, optional online
  lookups
- [Getting started](https://earloft.kleinabersmart.de/getting-started/) and [Help and FAQ](https://earloft.kleinabersmart.de/help/)
- [Permissions](https://earloft.kleinabersmart.de/permissions/) – what each one is needed for, and what happens without it
- [Known limitations](https://earloft.kleinabersmart.de/limitations/)
- [Privacy policy](PRIVACY.md) ([German](PRIVACY.de.md)) – in short: your data stays on your device and your own
  servers, optional online services are off until you switch them on
- [CONTRIBUTING.md](CONTRIBUTING.md) – tech stack, architecture and building from source

## Designed and tested by me, coded by Claude
The whole App has been coded with Claude Code. All final tests were made by me on my Pixel 10 Pro, Pixel Watch 3 and
Galaxy Tab S8.

## Contributing

Bug reports and ideas are welcome in the [issue tracker](https://github.com/TinyScripter/EarLoft/issues). For code
changes, please read [CONTRIBUTING.md](CONTRIBUTING.md) first.

## License

EarLoft is free software, licensed under the **GNU General Public License v3.0** ([LICENSE](LICENSE)), and comes
without any warranty. Third-party libraries keep their own licenses; the list is shown in the app under
**Settings → About → Licenses**.
