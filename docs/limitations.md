---
layout: default
title: "Known limitations"
permalink: /limitations/
---

[Back to the start page](../)

# Known limitations

- Chromecast plays from your servers and podcast feeds. Files stored only on the phone are sent by the phone itself, so
  the phone has to stay in the same Wi-Fi as the Cast device. For everything else, the Cast device must reach the
  server address itself. If a song is on several servers and the Cast device cannot reach the first one, the app
  switches to the next one after about 20 seconds. Long queues are sent in parts. Casting audiobooks depends on the server
  accepting a token in the address and has not been tested widely (with an OpenID sign-in not at all).
- The music queue holds up to 500 songs. Playing a longer list starts with the song you tapped and the ones after it
  (with shuffle, random ones from the whole list). Songs you add push out the oldest played ones; more than 500 from
  the current song on are left out. Audiobooks and episodes are not limited.
- Local podcast files have no description unless their tags contain one.
- Plex: through Plex's relay (away from home without remote access) songs only play converted, downloads wait, and a
  song that was playing from home when you left starts over. Plex's own mixes and loudness analysis need a Plex Pass;
  EarLoft mixes by itself and reads the ReplayGain tags of your files instead.
- ARD Sounds is used through an unofficial interface that may change or stop working. Uploading an audiobook from ARD Sounds
  to Audiobookshelf runs while the app is open and stops when you close it.
- Lyrics from `.lrc` files next to your music and a folder view are not supported, because Android does not let apps
  read arbitrary folders without a folder permission. Embedded lyrics and server lyrics work.
- The sync via Google Drive needs Google Play services, and it runs from time to time (when the app opens, shortly
  after you pause or change something, and every few hours), not live. A gpodder server only takes subscriptions and
  episode progress; stars, bookmarks, the queue and the settings of a podcast go through Google Drive only. The app's
  statistics of Audiobookshelf books stay on each device (Audiobookshelf counts the listening time itself). For Nextcloud, sign in with an app password (Nextcloud **Settings → Security**).

