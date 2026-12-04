# Load library

A large made-up music library for load tests (Spike S3): a Navidrome-like server with tens of thousands of songs and a folder
of ten thousand tagged MP3s for the local scan. Every name is invented (`catalog.py`), the same for the same seed and size;
the audio is silence.

| | What | Size (defaults) |
|---|---|---|
| `subsonic_server.py` | OpenSubsonic JSON API (ping, album lists, `search3`, albums, favorites, playlists, covers, stream) | 60 014 songs, 5 436 albums, 2 143 artists, 30 playlists (one with 5 000 entries) |
| `local_files.py` | MP3s with ID3v2.4 tags (several artists, genres, discs, MusicBrainz IDs, ReplayGain, embedded covers on half of the albums) | 12 010 files, 1 079 albums, 94 MB |

Shapes of a real large library: a box set with 320 tracks, three artists with 120 albums each, a long tail of artists with
one album, compilations, songs with "feat." artists, 180 genres, names in several scripts.

## Server

```sh
python3 tools/load-library/subsonic_server.py --songs 60000 --port 8790   # --delay-ms 100 for a slower server
adb -s <serial> reverse tcp:8790 tcp:8790
```

In the app: Settings → Music → Add server → Navidrome, `http://127.0.0.1:8790`, any user name and password, "Connect
unencrypted anyway"; leave "Download everything automatically" off. The app logs each full sync (`LibrarySyncer`, tag
`Full sync of …`) with its durations. Every request is logged with milliseconds (`LOAD_SERVER_QUIET=1` turns that off).

## Local files

```sh
python3 tools/load-library/local_files.py                          # into build/load-library/Music/LoadTest (a few seconds)
adb -s <serial> push build/load-library/Music/LoadTest /sdcard/Music/   # about 10 minutes for 12 000 files
adb -s <serial> shell content call --uri content://media/ --method scan_volume --arg external_primary
```

Remove with `adb -s <serial> shell rm -r /sdcard/Music/LoadTest` and the same `scan_volume`. The app removes the songs only
with a scan at least 30 minutes later (`SweepGuard`: a sudden drop looks like an ejected SD card).

## Caution

Playing from the full song list puts every song into the queue. With 60 000+ songs that overloads the system UI (see
`ideas/stand.md`, Spike S3): clear the queue before removing the server, or don't tap a song in "Songs" while the load library
is in place.
