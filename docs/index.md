---
layout: default
title: EarLoft
---

<img src="icon.png" alt="EarLoft app icon" width="96" height="96">

**EarLoft** is an open-source audio player for Android and Wear OS for your *own* collection: **music**, **podcasts**
and **audiobooks**. It plays the files on your phone together with your self-hosted music server (Navidrome, Jellyfin,
Emby or Plex) and your Audiobookshelf server in one app – on your phone, on your Wear OS watch and in Android Auto.
Podcasts come straight from their public RSS feeds. No streaming subscription, no account with a third party (except Plex, if your music is there).

## What the app does

- **Music** from your own server or from the device: library, playlists, favorites, synchronized lyrics, offline
  downloads.
- **Podcasts** from RSS and Atom feeds: subscriptions, automatic downloads, "Continue listening", speed and silence
  trimming per podcast, listening statistics.
- **Audiobooks** from your Audiobookshelf server, from ARD Sounds or from the device, with chapters, bookmarks and a
  sleep timer.
- **Wear OS:** keep music, episodes and books on the watch and listen without the phone.
- **Android Auto**, Chromecast and home screen widgets.

## Sync between devices (optional)

If you use EarLoft on more than one phone or tablet, it can keep your podcast subscriptions, listening progress,
starred episodes, bookmarks, listening statistics and music listening history in step between them. You can use a gpodder-compatible
server, or your own Google Drive.

With Google Drive, EarLoft asks only for access to its own hidden app folder in your Drive
(`drive.appdata`). It cannot see, open or change any other file in your Drive. It stores one small file per device
and one per month of music you played there, which only your devices running EarLoft read. The developer never receives this data. Sync is off until you
turn it on in **Settings → Sync and backup → Sync between devices**, and you can disconnect at any time. Details are in the
privacy policy.

## Help

First steps, servers, watch, car, Chromecast and moving to a new phone:

- [Help and FAQ](help/)
- [Hilfe und häufige Fragen (German)](help-de/)

## In detail

- [Features](features/): everything the app does, area by area
- [Sources and servers](sources/): Navidrome, Jellyfin, Emby, Plex, Audiobookshelf, WebDAV, feeds and the optional
  online lookups
- [Getting started](getting-started/): installation and first steps
- [Permissions](permissions/): what each one is needed for, and what happens without it
- [Known limitations](limitations/)

## Privacy

The developer does not track you, does not collect personal data and does not operate any server of their own.

- [Privacy policy](privacy/)
- [Datenschutzerklärung (German)](privacy-de/)

## Download and source code

EarLoft is free software under the GNU GPL v3.

- [Google Play](https://play.google.com/store/apps/details?id=de.kleinabersmart.earloft)
- [Source code on GitHub](https://github.com/TinyScripter/EarLoft)
- [Releases](https://github.com/TinyScripter/EarLoft/releases)
