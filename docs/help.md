---
layout: default
title: Help and FAQ
permalink: /help/
---

[Deutsche Fassung](../help-de/) · [Back to the start page](../)

# Help and FAQ

## Getting started

### Which servers and sources does EarLoft support?

- **Music:** Navidrome and other Subsonic servers, Jellyfin, Emby and Plex, and the music on your phone.
- **Podcasts:** any RSS or Atom feed (also protected by username and password), ARD Sounds, and podcast files in the
  **Podcasts** folder of your phone.
- **Audiobooks:** Audiobookshelf (API key or OpenID), ARD Sounds, and audiobooks in the **Audiobooks** folder of your
  phone.

You can use any combination; none of them is required. Details: [Sources and servers](../sources/).

### The app is empty after the first start. What now?

EarLoft has no content of its own and does not read your phone's files until you allow it. Open the setup again under
**Settings → About → Show setup again**, or add a source directly:

- Music server: **Settings → Music → Sources → Add server**
- Music on the phone: **Settings → Music → Sources → Use music on this device**
- Podcast: **Add podcast** on the Podcasts page of Home or Library
- Audiobookshelf: **Settings → Audiobooks → Sources → Add Audiobookshelf server**

### I don't need podcasts (or music, or audiobooks). Can I hide them?

Yes: **Settings → Appearance and sections → Sections**. A switched-off section disappears from Home, Library and Android Auto.

Single shelves and tabs can be hidden or moved as well: **Customize Home and Library**, in the settings of each area under
**Appearance** or by a long press on a shelf title or a tab.

## Servers

### My server is at home (`http://192.168.…`). Does that work?

Yes. The app warns you once that the connection is not encrypted. On Android 17 and newer, allow **Devices on your
local network** when the app asks; otherwise connections to your home network time out.

### How do I add a Plex server?

In **Settings → Music → Sources → Add server** choose **Plex** and tap **Sign in with Plex**. EarLoft shows a short code: confirm
it on the Plex page that opens, or enter it at plex.tv/link on another device. Then choose one of your servers; EarLoft
picks an address that answers. EarLoft never sees your Plex password. If you prefer, tap **Enter address and token
instead**. Favorites in EarLoft are 5-star ratings in Plex.

### With Plex, the same album shows up twice.

EarLoft merges the same music on different servers by album artist, album title and year. Unless told otherwise, Plex
replaces titles and years with its online data. In Plex, turn on *Prefer local metadata* for the music library
(*Edit library → Advanced*), then refresh the library's metadata (*Refresh All Metadata*); EarLoft merges the albums at the
next sync.

### The Audiobookshelf sign-in with OpenID does not come back to the app.

If your browser cannot hand the sign-in back, EarLoft shows the address to add in Audiobookshelf under
*Settings → Authentication → Allowed Mobile Redirect URIs*. Add it there and sign in again.

## Using the app

### Where do I find a setting?

Tap the magnifier in the **Settings** and type what you are looking for, for example "dark" or "backup". A result takes
you straight to the setting.

### "Play" doesn't open the big player anymore.

Since version 1.3.0 playback starts in the small player at the bottom, so you stay on the page. Tap it to open the big
player.

### Where are the menus?

Press and hold an album, song, artist, podcast, episode or audiobook: this opens its menu everywhere. Rows also have a
⋮ button. In episode lists you can swipe an episode to queue it or mark it as played, and **Select** in the menu starts
selecting several episodes at once.

### How do I listen offline?

Tap the download arrow on an album, playlist, episode or audiobook. All downloads are listed under
**Settings → Storage and downloads**. Automatic downloads (favorites, newest albums, new episodes, the next audiobook in a
series) are set up in the settings of each area.

### Are there widgets for the home screen?

Yes. Press and hold an empty spot on the home screen, tap **Widgets** and look for EarLoft. There are widgets for playback
and for the queue, and one each for a podcast, an artist and an author.

### Where is the equalizer?

Play something, open the player and tap **⋮ → Equalizer**. EarLoft opens the equalizer of your phone. If your phone has
none, the entry is missing; an equalizer app helps then.

### The sleep timer ends too early.

For podcasts and audiobooks, shake the phone while the timer is running to extend it.

## Watch, car and Chromecast

### How do I get music, podcasts or audiobooks onto my watch?

Install EarLoft on the watch (from the Play Store on the watch), then tap the **watch icon** on an album, a playlist, the favorites, an episode or an
audiobook. The watch downloads it by itself over Wi-Fi, or receives it from the phone. Listening needs Bluetooth
headphones; the watch speaker is not used.

### An entry on the watch is gray.

It isn't loaded yet. Tap it and the watch says why, for example because it waits for Wi-Fi or for the charger. **Load
now** downloads once without the charger, **Try again** helps after an error. Whether the watch only downloads while
charging is set on the phone under **Settings → Watch → Download only while charging**.

### Does EarLoft work with Android Auto?

Yes. Music, podcasts and audiobooks each get their own tab next to **Recent**. You can also say
"Play … on EarLoft".

### Chromecast does not play.

- The Cast device fetches songs, episodes and audiobooks directly from your server, so it must be able to reach the
  server's address (not `127.0.0.1`, no self-signed HTTPS certificate).
- Files that exist only on your phone are sent by the phone itself: phone and Cast device must be in the same Wi-Fi.
- If you use a VPN, the Cast device may not reach the phone. Exclude EarLoft or local networks in your VPN app.

More about casting and other limits: [Known limitations](../limitations/).

## Backup and new phone

### How do I move to a new phone?

Create a backup file under **Settings → Sync and backup → Create backup** and restore it on the new phone (also offered on the
first page of the setup). Passwords, API keys and sign-ins are never part of the backup; the app asks for them after
restoring.

### Can I use EarLoft on several devices?

Yes. Switch on **Settings → Sync and backup → Sync between devices** on each of them, with the same Google account (Google
Drive) or the same gpodder account. Subscriptions, progress, starred episodes and bookmarks stay in step. The
listening statistics and the music you played add up across devices through Google Drive. Music favorites and playlists
need no sync: they already live on your music server.

## Feedback

### I found a bug or have an idea.

Please report it in the [issue tracker on GitHub](https://github.com/TinyScripter/EarLoft/issues). Mention your app
version (**Settings → About**), your Android version and, if it is about a server, which server and version you use.

### Does EarLoft collect data about me?

No. There are no ads, no analytics and no server of the developer. Details are in the [privacy policy](../privacy/).
