---
layout: default
title: "Permissions"
permalink: /permissions/
---

[Back to the start page](../)

# Permissions

EarLoft asks for three permissions, each only when it is needed, and works with whatever you allow. You can refuse each of them and change your
mind later under **System settings → Apps → EarLoft → Permissions** (or **→ Notifications**). The app does not ask for
location, microphone, camera, contacts, phone or Bluetooth access. The sync via Google Drive needs no Android
permission either: Google itself asks for your consent to EarLoft's hidden folder in your Drive, and you can withdraw
it in your Google account at any time.

## On the phone

**Music and audio** (`READ_MEDIA_AUDIO`; on Android 8–12 *Files and media*, `READ_EXTERNAL_STORAGE`)

- *Asked:* when you switch on **Use music on this device** (**Settings → Music → Sources**), **Use podcasts on this device**
  (**Settings → Podcasts → Sources**) or **Use audiobooks on this device** (**Settings → Audiobooks → Sources**). All three are off by default.
- *Used for:* reading the music on your phone and the **Audiobooks** and **Podcasts** folders.
- *If you don't allow it:* the switch stays off and EarLoft works with your servers and podcast feeds only. Music,
  audiobooks and podcasts stored on the phone don't show up and can't be played or loaded onto the watch from the phone.
  Once Android stops showing the dialog after a refusal, the app opens its system settings page instead. If you take
  the permission away later while a switch is on, the app shows a page to allow it again or to continue without music
  on this device.

**Notifications** (`POST_NOTIFICATIONS`, Android 13 and newer)

- *Asked:* in the setup at the first start, when you tap **Allow notifications**, and in **Settings →
  Notifications** while they are off.
- *If you don't allow it:* no notifications about new music, episodes and audiobooks, no notice when the sync between
  devices needs you to sign in again, and no progress notifications for downloads, music scans and transfers to the
  watch (all of these still run). The playback controls in the notification shade and on the lock screen keep
  working, because Android exempts media playback from this permission. If only some notifications bother you, set
  single ones in **Settings → Notifications** instead: it lists *New music*, *New episodes*, *New
  audiobooks*, *Sync between devices*, *Downloads*, *Music scan* and (below Android 12) *Transfers to the watch* with
  their current setting, and a tap opens each in the Android settings, where you turn it off or choose silent, with
  sound or as a pop-up. The notices about new content start out silent.

**Devices on your local network** (`ACCESS_LOCAL_NETWORK`, Android 17 and newer)

- *Asked:* when you save a server, and by itself as soon as a server or podcast feed in your home network is set up
  without it (for example after restoring a backup or on a new phone). A server on the phone itself needs no
  permission.
- *Used for:* reaching servers and podcast feeds in your home network, for example `http://192.168.x.x`.
- *If you don't allow it:* connections to addresses in your home network time out, so syncing, streaming and
  downloading from them fail and adding a server ends with a connection error. Such a server or feed says *access to
  the home network not allowed* and offers the app settings; once you allow it there, it is synced again right away.
  Servers and feeds you reach over the internet (public address) are not affected.

## On the watch

**Devices on your local network** (`ACCESS_LOCAL_NETWORK`, watches with Android 17 / API 37 and newer)

- *Asked:* when the watch app starts.
- *If you don't allow it:* the watch can't download directly from servers in your home network. After a few failed
  attempts it asks the phone instead, which can only send what it stores itself (files on the phone and downloads);
  everything else stays "failed". Podcasts and servers reached over the internet still load directly.

**Notifications** (`POST_NOTIFICATIONS`, watches with Android 13 / API 33 and newer)

- *Asked:* when the watch app starts, after the local network permission.
- *If you don't allow it:* running downloads show no notification and no icon on the watch face, so tapping it can't
  open *Storage & downloads*; the downloads themselves still run. The watch does not ask for any other permission.

## Granted without asking

Android grants these at installation; they can't be refused and are listed for completeness: internet and network
state (servers, feeds, "Wi-Fi only" downloads; the watch also requests Wi-Fi for downloads), foreground services for
playback and downloads, keeping the device awake during playback and downloads, and restarting scheduled background
work (feed refresh, sync, downloads) after a reboot.

