---
layout: default
title: "Sources and servers"
permalink: /sources/
---

[Back to the start page](../)

# Sources and servers

- **Navidrome and other Subsonic servers (music).** Add one or more [Navidrome](https://www.navidrome.org) servers
  (OpenSubsonic API; other Subsonic-compatible servers should work but are not actively tested). Sign in with your
  username and password; the password is stored encrypted with the Android Keystore.
- **Jellyfin and Emby (music).** Add a [Jellyfin](https://jellyfin.org) or [Emby](https://emby.media) server with
  your username and password. Only the music libraries are used, and the app keeps the sign-in token, not the password
  (tested with Jellyfin 12.4 and Emby 4.10).
- **Plex (music).** Add a [Plex Media Server](https://www.plex.tv) with **Sign in with Plex**: the app shows a short
  code that you confirm on the Plex page that opens (or enter at plex.tv/link on another device), then pick one of your
  servers. The app never sees your Plex password and keeps only the token; experienced users can enter the server
  address and a token instead. All music libraries are used, favorites are 5-star ratings in Plex (tested with Plex
  Media Server 1.43). Tip: enable *Prefer local metadata* for the music library in Plex (*Edit library → Advanced*,
  then *Refresh All Metadata*),
  otherwise Plex replaces titles and years with its online data and the same album may show up twice when you also
  have it on another server. Away from home the app finds the server's current address by itself (after a change of
  network, or when the stored address doesn't answer) and returns to the one at home when you are back. Without remote
  access in Plex, that is Plex's relay: songs then play converted to Opus, and downloads wait until the server can be
  reached directly again. If your router blocks `plex.direct` addresses (DNS rebind protection), the app offers the
  plain local address and asks you before using an unencrypted connection.
- **Audiobookshelf (audiobooks).** Add your [Audiobookshelf](https://www.audiobookshelf.org) server with an API key or sign
  in with OpenID, if your server offers it.
- **WebDAV shares (music and audiobooks).** Any WebDAV folder on your NAS or file server (for example Nextcloud,
  copyparty, rclone, Apache or nginx), with username and password. The app reads the tags, covers and chapters straight
  from the files – only of new or changed ones – so the first scan of a large share takes a while: it runs in the
  background, on Wi-Fi only, with a notification. Music and audiobooks are separate entries; an audiobook share can take
  over the sign-in of a music share on the same server. Favorites, play counts and progress stay in the app; progress
  and bookmarks of audiobooks sync between your devices if you switch on the sync. Casting goes through the phone, the
  watch loads directly from the share.
- **Podcast feeds.** Any public RSS or Atom feed, and feeds protected by username and password.
- **ARD Sounds (podcasts and audiobooks).** Shows, audiobooks and radio plays of the German public broadcasters. ARD Sounds
  has no official interface for apps, so this may stop working at any time.
- **Your phone.** Music from the device, audiobooks from the **Audiobooks** folder and podcasts from the **Podcasts**
  folder. Each is off until you switch it on in the settings; only then does the app ask for access to your audio
  files. New and changed files show up while the app is running. Files the player can't read (AIFF, WMA, APE and
  similar) are left out.

Servers at home (`http://192.168.x.x`) work too. The app warns you before using an unencrypted connection.

## Artist photos, album covers, author pictures and lyrics (optional, off by default)

Missing pictures and lyrics can be filled in from the internet. These options are **off by default** because they
send names to third parties, and you can switch them on in **Settings → Music → Sources** (author pictures in
**Settings → Audiobooks → Sources**):

- **Artist photos** from [Deezer](https://www.deezer.com) (artist names are sent).
- **Missing album covers** from [MusicBrainz](https://musicbrainz.org) and the
  [Cover Art Archive](https://coverartarchive.org) (album title and artist are sent).
- **Missing author pictures** from [Audnexus](https://api.audnex.us) (author names are sent).
- **Missing or synced lyrics** from [LRCLIB](https://lrclib.net) (song title, artist and length are sent).

Covers and lyrics embedded in your files or provided by your server are always used first.

