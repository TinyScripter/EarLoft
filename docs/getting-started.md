---
layout: default
title: "Getting started"
permalink: /getting-started/
---

[Back to the start page](../)

# Getting started

## Installation

Install EarLoft from [Google Play](https://play.google.com/store/apps/details?id=de.kleinabersmart.earloft); on the
watch, install it from the Play Store on the watch. Alternatively, download it from the
[Releases page](https://github.com/TinyScripter/EarLoft/releases) or build it yourself (see
[Building from source](https://github.com/TinyScripter/EarLoft/blob/main/CONTRIBUTING.md#building-from-source)).

The Play Store builds are signed differently from the APKs on GitHub, so one can't update the other. To switch, create a
backup file under **Settings → Sync and backup → Create backup**, uninstall the app, install the other build and restore the backup.

**Requirements:** Android 8.0 or newer (phone), Wear OS 3 or newer (watch). The phone and watch app share one
application ID (`de.kleinabersmart.earloft`), so install both for the watch features. The watch app is set up from the
phone and does not work without it.

## First steps

1. Open the app. At the first start a short setup guides you through the sections you want (music, podcasts, audiobooks),
   their sources (servers, subscriptions, files on this device, images from the internet), notifications, the watch and
   the appearance. Its first page offers to restore a backup, its podcast page to import a podcast database. You can
   skip it at any time and open it again under **Settings → About → Show setup again**. The steps below do the same
   by hand. Access to your audio files is only asked for when you switch on music, podcasts or
   audiobooks on this device, access to your local network (from Android 17) when you add a server or one in your home
   network is already set up. See
   [Permissions](../permissions/) for what each one is needed for.
2. **Music:** switch on **Settings → Music → Sources → Use music on this device** for the music on your phone. For a server:
   **Settings → Music → Sources → Add server**, choose the server type (Navidrome / Subsonic, Jellyfin, Emby or Plex), then enter
   the address (for example `https://music.example.com`) and your credentials. For Plex, tap **Sign in with Plex**
   instead, confirm the code shown and pick your server. The first sync can take a while for large libraries.
3. **Podcasts:** switch to **Podcasts** on Home or Library and tap **Add podcast**, then search a directory or paste
   the feed address. Or copy podcast files into the **Podcasts** folder of your phone and switch on **Settings →
   Podcasts → Sources → Use podcasts on this device**.
4. **Audiobooks:** **Settings → Audiobooks → Sources → Add Audiobookshelf server**, then enter your Audiobookshelf address and either tap **Sign in with
   OpenID** (shown when your server offers it) or enter an API key (created in Audiobookshelf under *Settings → API
   Keys*). If your default browser can't hand the sign-in back to the app, EarLoft tells you which address to add in
   Audiobookshelf under *Settings → Authentication → Allowed Mobile Redirect URIs*. Or just copy audiobooks into the
   **Audiobooks** folder of your phone and switch on **Settings → Audiobooks → Sources → Use audiobooks on this device**. For audiobooks and
   radio plays from ARD Sounds, switch on **Settings → Audiobooks → Sources → ARD Sounds**.
5. Play something. On an album, playlist, audiobook or episode you can download it (download arrow) or load it onto your
   watch (watch icon). Downloads are listed under **Settings → Storage and downloads**; the watch is managed under
   **Settings → Watch** (shown once a watch with EarLoft is paired).
6. **More than one phone or tablet?** Switch on **Settings → Sync and backup → Sync between devices** on each of them, with
   the same Google account or the same gpodder account.

More questions? See [Help and FAQ](../help/).
