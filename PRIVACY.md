# Privacy Policy for EarLoft

**Last updated:** December 22, 2026  
**Application ID:** de.kleinabersmart.earloft (phone and Wear OS watch)  
**Developer:** kleinabersmart (Sebastian Walczyk)

## Overview

EarLoft is an open-source player for your own collection: music from your Navidrome, Subsonic, Jellyfin, Emby or
Plex server or a WebDAV share, podcasts from RSS and Atom feeds, audiobooks from your Audiobookshelf server, a WebDAV
share or ARD Sounds, and audio files on your device.
It is built with privacy as a foundational principle. The developer does not track you, does not collect personal
data and does not operate any server of their own. There is no account to create.

---

## 1. Data Collection and Tracking

* **No personal data collected by the developer:** EarLoft does not send your name, location, contacts, device
  identifiers, library or listening history to the developer or to anyone else, except to the services you switch on
  yourself (section 2).
* **No analytics, ads or trackers:** The app contains no analytics libraries, crash reporting services, tracking SDKs
  or advertising networks.
* **Google Play services:** for Chromecast, the watch and (if you switch it on) the sync via Google Drive, EarLoft uses
  Google's libraries (the Cast SDK, the Wear OS data layer and the sign-in of Google Play services). What they process is governed by Google's privacy policy
  (https://policies.google.com/privacy). According to Google, the Cast SDK collects anonymous data about its use, for
  example finding Cast devices, cast sessions and information about the phone and the app, to monitor and improve
  casting; Google keeps it only briefly, does not share it with third parties and does not use it to build a profile
  of you. The developer receives none of this data.
* **Google code scanner:** to read a pairing code shown by EarLoft in a car, EarLoft uses Google's code scanner (ML Kit,
  part of Google Play services). The scanner opens the camera itself, recognizes the code on the device and hands EarLoft
  only the text of the code; EarLoft gets no camera access and no images. According to Google, ML Kit sends information
  about the device and the app as well as error codes and usage metrics to Google for diagnostics and analytics; Google
  does not share this data with third parties. The developer receives none of this data.

---

## 2. Network Activity

EarLoft connects to the internet only for the features you use. Each connection goes directly from your device (or
watch) to the respective service:

* **Your own servers:** Navidrome / Subsonic, Jellyfin, Emby, Plex and Audiobookshelf servers and WebDAV shares you
  add. The app syncs your library, streams and downloads files, and sends back what you do in the app: favorites,
  playlists, play counts and listening progress. A WebDAV share only gets read: EarLoft lists its folders and reads the
  tags, covers and chapters of new or changed files (parts of each file); your user name and password go to the share
  (only to exactly its address, scheme and port) with every request. Favorites, play counts and progress of a share
  stay in the app. If you leave scrobbling on (**Settings → Music**), played songs are reported to your music
  server, which may forward them to services you configured there (for example Last.fm or ListenBrainz).
* **Podcast feeds:** the feeds you subscribe to and the sites that host their episodes and images, operated by the
  respective publishers.
* **Recommended podcasts:** when you open the info page of a podcast whose feed recommends other podcasts
  (`podcast:podroll`), EarLoft looks the recommendations up: if Podcast Index is switched on, their `podcast:guid` is
  sent to Podcast Index; otherwise, or if Podcast Index doesn't know one, the recommended feed is loaded from its
  address, that is from its publisher's server. Their pictures are loaded as well. What was found is kept on your device, so later visits load nothing again;
  a recommendation that wasn't found is tried again after a week. Nothing is looked up while subscriptions refresh.
* **Podcast directories (optional, off by default):** when you switch on a directory (in **Settings → Podcasts** or
  with the gear on **Add podcast**), it is asked for popular podcasts as soon as you open **Add podcast** (your country
  and language are sent), and for your search terms when you search: Apple Podcasts (Apple's search API), Podcast Index (the API of podcastindex.org),
  fyyd (the API of fyyd.de; only your search terms, it is not asked for popular podcasts) and ARD Sounds (ARD's public
  interface). Shows from ARD Sounds without their own feed are also refreshed through that
  interface.
* **Audiobooks from ARD Sounds (optional, off by default):** when you switch them on in **Settings → Books**, the
  books and radio plays you browse, search for, play or download come from ARD's public interface. The books in your
  library and the shows you follow are checked there regularly, also in the background (about every 12 hours, on
  Wi-Fi), for new parts, new books and their expiry date. Your search terms and these books are sent to the ARD.
* **Pictures from the internet (optional, off by default):** artist photos from Deezer (artist names are sent),
  missing album covers from MusicBrainz and the Cover Art Archive (album title and artist are sent), missing author
  pictures from Audnexus (author names are sent).
* **Lyrics from LRCLIB (optional, off by default):** when you switch on **Settings → Music → Look up lyrics online**,
  the title, artist and length of the song that is shown are sent to LRCLIB (lrclib.net) to find missing or synced
  lyrics.
* **OpenID sign-in for Audiobookshelf (optional):** the sign-in page of your server's identity provider opens in your
  browser. EarLoft only receives the tokens from your Audiobookshelf server.
* **Plex sign-in and addresses (only with a Plex server):** while you sign in and choose one of your servers,
  EarLoft talks to plex.tv (`plex.tv/api/v2/pins`, `plex.tv/api/v2/user` and `clients.plex.tv/api/v2/resources`).
  plex.tv receives the app's name "EarLoft", its version, the platform "Android", your device model as the device name
  and a random client ID per server (`earloft-` and a random UUID), and, as with any request, your IP address. You
  confirm the code on the Plex page in your browser; EarLoft never sees your Plex password. After the sign-in EarLoft
  contacts plex.tv only when your Plex server doesn't answer at its stored address (for example away from home, after a
  change of network or a new public IP address): it then fetches the server's current addresses
  (`clients.plex.tv/api/v2/resources`) with the same details and your Plex token and uses the first one that answers.
  The same details (name, version, platform, device model and client ID) go to your own Plex server with every
  request. If EarLoft can reach your Plex server only through Plex's relay, music and covers pass through Plex's
  servers; addresses ending in `plex.direct` are resolved by Plex's DNS. plex.tv is a service of Plex; its own privacy
  policy applies.
* **Sync between devices (optional, off by default):** in **Settings → General → Sync between devices** you can
  keep several devices in step. Nothing is sent until you switch a way on there:
  * **Google Drive:** after you choose a Google account and allow access, each of your devices writes one file into a
    hidden folder of *your* Google Drive that only EarLoft can read (the `drive.appdata` permission; EarLoft cannot see
    your other files). The file contains your podcast subscriptions (feed addresses) with their settings, the
    listening progress of episodes and books with their identifiers (feed address and episode ID, address of your
    Audiobookshelf server and book ID), starred episodes, bookmarks with their titles and notes, the order of
    "Continue listening", the books from ARD Sounds in your library, the podcast listening statistics (listening time per
    podcast, episode and day, of this device and of the other devices it knows, with the titles), the same listening
    statistics for audiobooks on the device, from ARD Sounds and from WebDAV shares (listening time per book and day,
    with the titles and the address of the share), the music you played (for each play the album artist, album, year,
    disc and track number and title of the song, when it started and how long you listened, of this device and of the
    other devices it knows), a random device ID and the device name. EarLoft also asks Google Drive for the email address of the account and keeps it on your device,
    only to show you which account is connected. The file never
    contains passwords, API keys or sign-in tokens. The file is stored by Google under your account and is not
    end-to-end encrypted. **Delete data in Google Drive** removes the files of all devices; a device on which the sync
    is still on writes its file again at its next run, so turn it off there first. Files of a device that
    hasn't synced for half a year are removed automatically. You can also withdraw the access in your Google account.
  * **gpodder server:** if you connect gpodder.net, your own gpodder server or Nextcloud (GPodder Sync), EarLoft sends
    your podcast subscriptions (feed addresses) and, for each episode you played, the addresses of the feed and the
    audio file, the episode ID, the position, the length and the time, together with the device name "EarLoft
    (…)" and a device ID (`earloft-` and a random number). Your user name and password go to that server with every request; other apps signed in to the same account
    see this data. gpodder.net is a free service run by third parties; its own privacy policy applies.
* **Chromecast (optional):** when you cast, the Cast device on your network receives the address of the song and
  plays it directly from your server. Titles that are only on your phone (or whose server the Cast device can't reach,
  or from a WebDAV share, which needs your password) it loads from the phone instead – for a share, the phone fetches
  the file with your password and passes it on, the Cast device never gets the password: while you cast, EarLoft runs a small web server on your Wi-Fi that serves only the
  titles and covers of this cast session, over plain HTTP, at addresses with a secret that changes with every session.
  Other cast apps on your network can see these addresses. While the Cast device loads from the phone, the app keeps
  the phone and its Wi-Fi awake.

EarLoft does not contact any other service (apart from Google Play services, see section 1). Links you share point to open sources (MusicBrainz, the podcast's website
and feed, Open Library), never to your own servers; the app itself does not contact these sites when you share.

---

## 3. Storage and Security

* **Local storage:** your library, subscriptions, downloads, listening progress, statistics and settings are stored
  on your device (and on your watch, for what you load onto it).
* **Credentials:** server passwords (including the one of a gpodder or Nextcloud account for the sync), API keys and
  sign-in tokens are stored encrypted with the Android Keystore. For Jellyfin and Emby only the sign-in token is kept,
  not the password. For Plex EarLoft keeps the token and the server's ID, never your Plex password. A WebDAV share
  needs its password with every request, so it is kept (encrypted) like a server password. For Google Drive
  EarLoft keeps no password or token; Google Play services provide a short-lived access token for each sync.
* **Unencrypted connections:** servers and feeds can be reached over plain HTTP (for example at home). The app warns
  you before using an unencrypted connection to a server.

---

## 4. Backups

* **Android backup:** if you use Android's backup to your Google account, it contains your settings and what no
  server knows: your servers *without* their passwords, subscriptions, listening progress, local playlists, listening
  statistics and which episodes were downloaded. It never contains the library database, downloaded files, passwords,
  API keys or sign-in tokens, nor the settings of the sync between devices: a restored device connects like a new one. Feed addresses are kept as they are: if a publisher puts a personal key into the address
  of a paid feed, that address is part of the backup.
* **Backup file:** **Settings → General → Backup** creates a file with the same content that you keep yourself, again
  without passwords, API keys or sign-ins, but with the feed addresses (see above). Where you store or share this file
  is up to you.

---

## 5. Wear OS, Android Auto and Other Apps

* **Watch:** the phone and the watch exchange data through the Wear OS data layer (Google Play services): your server
  settings including the credentials the watch needs, what you choose to load onto the watch, playback commands and
  listening progress. The watch then connects to your servers and podcast feeds itself, and loads books from ARD Sounds
  directly from the ARD. When the phone and the watch aren't connected over Bluetooth, Google Play services may pass
  this data through Google's cloud; according to Google, it is end-to-end encrypted on the way.
* **Android Auto:** your library is shown in the car through Android Auto on your phone.
* **Media controls:** like every media app, EarLoft shares what is playing (title, artist, cover) with the system for
  the notification, the lock screen, the widget and connected devices. Other apps may only control playback; they
  cannot browse your library or change your queue.

---

## 6. Permissions

All permissions are asked for only when needed, and the app works with whatever you allow:

* **Music and audio** (`READ_MEDIA_AUDIO`, on older Android versions storage access): only when you switch on music,
  podcasts or books on this device, to read your audio files.
* **Notifications** (`POST_NOTIFICATIONS`): for new content and download progress.
* **Devices on your local network** (`ACCESS_LOCAL_NETWORK`, Android 17 and newer): to reach servers in your home
  network.
* **Internet, network state, foreground services** for playback, downloads and transfers to the watch.
* **Keeping the device awake** (`WAKE_LOCK`): so that playback, downloads and casting continue with the screen off.
* **Vibration** (`VIBRATE`): short feedback, e.g. when the sleep timer is extended by shaking.
* On the watch additionally **changing the network state** (`CHANGE_NETWORK_STATE`): to request Wi-Fi for downloads.
* **Starting after a restart** (`RECEIVE_BOOT_COMPLETED`): so that scheduled syncs and downloads continue after the device
  restarts.

The sleep timer of books and episodes can be extended by shaking the phone; for this, the motion sensor (accelerometer) is
read only during the timer's last minute and up to two minutes after it ran out. Its values never leave the device. You can
switch this off in the settings.

EarLoft does not ask for location, microphone, camera, contacts, phone or Bluetooth access. The code scanner (section 1) uses the
camera within Google Play services, not through EarLoft.

---

## 7. Open Source

EarLoft is open-source software. You can review the complete source code in the public repository:
https://github.com/TinyScripter/EarLoft

---

## 8. Contact and Inquiries

EarLoft is developed by Sebastian Walczyk and published on Google Play under the developer name kleinabersmart.
Responsible for this privacy policy: Sebastian Walczyk (kleinabersmart).

For questions or requests about your data and this privacy policy, write an email. For bug reports and general
questions you can also open an issue in the public repository (this needs a GitHub account, and issues are public):

* **Email:** info@kleinabersmart.de
* **GitHub Issues:** https://github.com/TinyScripter/EarLoft/issues
