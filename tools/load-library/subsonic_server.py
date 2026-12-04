#!/usr/bin/env python3
"""A made-up Navidrome (OpenSubsonic, JSON only) with a large library, for load tests of the full sync (Spike S3).

Usage: subsonic_server.py [--songs 60000] [--port 8790] [--delay-ms 0] [--seed 3]

Answers the calls the app makes: ping, getOpenSubsonicExtensions, getAlbumList2, getAlbum, search3, getStarred2,
getPlaylists/getPlaylist (and create/update/delete in memory), star/unstar/scrobble, getCoverArt (drawn), stream (one
silent file for every song), getLyricsBySongId, getSimilarSongs. Any user name and password are accepted; the playlists
belong to whoever asks. `--delay-ms` adds a pause to every call, like a slower server or network.

On the emulator: `adb -s <serial> reverse tcp:8790 tcp:8790`, then add the server as `http://127.0.0.1:8790` (127.0.0.1
needs no local-network permission in the app).
"""
import argparse
import io
import json
import os
import random
import re
import subprocess
import sys
import time
from functools import lru_cache
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import catalog  # noqa: E402

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
OUT = os.path.join(REPO, "build", "load-library")
RANGE = re.compile(r"bytes=(\d*)-(\d*)$")


class Library:
    def __init__(self, song_target: int, seed: int):
        started = time.time()
        self.artists, self.albums, self.songs = catalog.build(song_target, seed)
        rng = random.Random(seed + 1)
        now = 1_796_000_000
        self.starred_songs = {s.id: catalog.iso(now - rng.randint(0, 3 * 365 * 86400))
                              for s in rng.sample(self.songs, min(1500, len(self.songs)))}
        self.starred_albums = {a.id: catalog.iso(now - rng.randint(0, 3 * 365 * 86400))
                               for a in rng.sample(self.albums, min(200, len(self.albums)))}
        self.starred_artists = {a.id: catalog.iso(now - rng.randint(0, 3 * 365 * 86400))
                                for a in rng.sample(self.artists, min(100, len(self.artists)))}
        self.song_json = {s.id: self._song(s) for s in self.songs}
        self.album_by_id = {a.id: a for a in self.albums}
        self.alphabetical = sorted(self.albums, key=lambda a: (a.name.casefold(), a.id))
        self.newest = sorted(self.albums, key=lambda a: a.created, reverse=True)
        self.playlists = {}
        for i, size in enumerate([5000, 1000, 500, 250] + [rng.randint(5, 120) for _ in range(26)]):
            entries = [s.id for s in rng.sample(self.songs, min(size, len(self.songs)))]
            self.playlists[f"pl{i}"] = {"name": f"Load test {i + 1:02d} ({size})", "entries": entries,
                                        "changed": catalog.iso(now - i * 86400)}
        print(f"{len(self.songs)} songs, {len(self.albums)} albums, {len(self.artists)} artists, "
              f"{len(self.playlists)} playlists in {time.time() - started:.1f} s", flush=True)

    @staticmethod
    def _ref(artist: catalog.Artist) -> dict:
        ref = {"id": artist.id, "name": artist.name}
        if artist.mbid:
            ref["musicBrainzId"] = artist.mbid
        return ref

    def _song(self, s: catalog.Song) -> dict:
        album = s.album
        display_artist = " feat. ".join([s.artists[0].name, ", ".join(a.name for a in s.artists[1:])]) \
            if len(s.artists) > 1 else s.artists[0].name
        song = {
            "id": s.id, "parent": album.id, "isDir": False, "title": s.title, "album": album.name,
            "artist": display_artist, "track": s.track, "year": s.year, "genre": s.genres[0],
            "coverArt": f"al-{album.id}", "size": s.size,
            "contentType": {"mp3": "audio/mpeg", "flac": "audio/flac", "m4a": "audio/mp4", "opus": "audio/ogg"}[s.suffix],
            "suffix": s.suffix, "duration": s.duration, "bitRate": s.bitrate,
            "path": f"{album.artist.name}/{album.name}/{s.disc}-{s.track:02d} - {s.title}.{s.suffix}",
            "discNumber": s.disc, "created": s.created, "albumId": album.id, "artistId": s.artists[0].id,
            "type": "music", "isVideo": False, "bpm": 0, "comment": "", "sortName": s.title.lower(),
            "mediaType": "song", "genres": [{"name": g} for g in s.genres],
            "artists": [self._ref(a) for a in s.artists], "displayArtist": display_artist,
            "albumArtists": [self._ref(album.artist)], "displayAlbumArtist": album.artist.name,
            "channelCount": 2, "samplingRate": 44100,
        }
        if s.mbid:
            song["musicBrainzId"] = s.mbid
        if s.replay_gain:
            song["replayGain"] = s.replay_gain
        return song

    def song(self, song_id: str) -> dict:
        song = self.song_json[song_id]
        starred = self.starred_songs.get(song_id)
        return {**song, "starred": starred} if starred else song

    def album(self, a: catalog.Album, with_songs: bool = False) -> dict:
        album = {
            "id": a.id, "name": a.name, "artist": a.artist.name, "artistId": a.artist.id, "coverArt": f"al-{a.id}",
            "songCount": len(a.songs), "duration": sum(s.duration for s in a.songs), "created": a.created,
            "year": a.year, "genre": a.genres[0], "genres": [{"name": g} for g in a.genres],
            "isCompilation": a.compilation, "displayArtist": a.artist.name, "artists": [self._ref(a.artist)],
            "sortName": a.name.lower(), "isDir": True, "mediaType": "album",
        }
        if a.mbid:
            album["musicBrainzId"] = a.mbid
        if a.id in self.starred_albums:
            album["starred"] = self.starred_albums[a.id]
        if with_songs:
            album["song"] = [self.song(s.id) for s in a.songs]
        return album


def ok(payload: dict | None = None) -> dict:
    body = {"status": "ok", "version": "1.16.1", "type": "navidrome", "serverVersion": "0.58.0 (load test)",
            "openSubsonic": True}
    body.update(payload or {})
    return {"subsonic-response": body}


def error(code: int, message: str) -> dict:
    return {"subsonic-response": {"status": "failed", "version": "1.16.1", "type": "navidrome",
                                  "openSubsonic": True, "error": {"code": code, "message": message}}}


@lru_cache(maxsize=4096)
def cover(cover_id: str, size: int) -> bytes:
    from PIL import Image, ImageDraw
    size = max(32, min(size or 600, 1200))
    r, g, b = catalog.color_for(cover_id)
    image = Image.new("RGB", (size, size), (r, g, b))
    draw = ImageDraw.Draw(image)
    draw.ellipse((size * 0.2, size * 0.2, size * 0.8, size * 0.8), fill=(255 - r, 255 - g, 255 - b))
    out = io.BytesIO()
    image.save(out, "JPEG", quality=80)
    return out.getvalue()


def silence_file() -> str:
    path = os.path.join(OUT, "silence-30s.mp3")
    if not os.path.exists(path):
        os.makedirs(OUT, exist_ok=True)
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo",
                        "-t", "30", "-b:a", "128k", path], check=True)
    return path


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    library: Library
    delay = 0.0
    silence = ""

    def log_message(self, fmt, *args):
        if os.environ.get("LOAD_SERVER_QUIET") != "1":
            now = time.time()
            sys.stderr.write("%s.%03d %s\n" % (time.strftime("%H:%M:%S", time.localtime(now)), now % 1 * 1000, fmt % args))

    def do_GET(self):
        self.handle_call(parse_qs(urlparse(self.path).query))

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        params = parse_qs(urlparse(self.path).query)
        for key, values in parse_qs(self.rfile.read(length).decode()).items():
            params.setdefault(key, []).extend(values)
        self.handle_call(params)

    def handle_call(self, params: dict):
        if self.delay:
            time.sleep(self.delay)
        endpoint = urlparse(self.path).path.rstrip("/").split("/")[-1].removesuffix(".view")
        one = lambda name, default=None: (params.get(name) or [default])[0]  # noqa: E731
        lib = self.library
        try:
            if endpoint == "getCoverArt":
                return self.send_bytes(cover(one("id", ""), int(one("size", "600"))), "image/jpeg")
            if endpoint in ("stream", "download"):
                return self.send_file(self.silence, "audio/mpeg")
            body = self.call(endpoint, one, params, lib)
        except KeyError as e:
            body = error(70, f"Not found: {e}")
        self.send_bytes(json.dumps(body, ensure_ascii=False).encode(), "application/json")

    def call(self, endpoint, one, params, lib: Library) -> dict:
        if endpoint == "ping":
            return ok()
        if endpoint == "getOpenSubsonicExtensions":
            return ok({"openSubsonicExtensions": [{"name": "formPost", "versions": [1]},
                                                  {"name": "songLyrics", "versions": [1]},
                                                  {"name": "transcodeOffset", "versions": [1]}]})
        if endpoint == "getAlbumList2":
            kind, offset, size = one("type", "alphabeticalByName"), int(one("offset", "0")), int(one("size", "10"))
            order = {"newest": lib.newest, "recent": lib.newest, "frequent": lib.alphabetical}.get(kind, lib.alphabetical)
            if kind == "random":
                order = random.sample(lib.albums, min(size, len(lib.albums)))
                offset = 0
            return ok({"albumList2": {"album": [lib.album(a) for a in order[offset:offset + min(size, 500)]]}})
        if endpoint == "getAlbum":
            return ok({"album": lib.album(lib.album_by_id[one("id")], with_songs=True)})
        if endpoint == "search3":
            query = (one("query", "") or "").strip('"').casefold()
            count, offset = min(int(one("songCount", "20")), 500), int(one("songOffset", "0"))
            songs = lib.songs if not query else [s for s in lib.songs if query in s.title.casefold()]
            return ok({"searchResult3": {"song": [lib.song(s.id) for s in songs[offset:offset + count]]}})
        if endpoint == "getStarred2":
            return ok({"starred2": {
                "song": [lib.song(i) for i in lib.starred_songs],
                "album": [lib.album(lib.album_by_id[i]) for i in lib.starred_albums],
                "artist": [{"id": a.id, "name": a.name, "starred": lib.starred_artists[a.id]}
                           for a in lib.artists if a.id in lib.starred_artists],
            }})
        if endpoint == "getPlaylists":
            return ok({"playlists": {"playlist": [self.playlist(i, p, one("u", "load")) for i, p in lib.playlists.items()]}})
        if endpoint == "getPlaylist":
            pid = one("id")
            return ok({"playlist": self.playlist(pid, lib.playlists[pid], one("u", "load"), entries=True)})
        if endpoint == "createPlaylist":
            pid = f"pl{len(lib.playlists)}"
            lib.playlists[pid] = {"name": one("name", "New"), "entries": params.get("songId", []),
                                  "changed": catalog.iso(int(time.time()))}
            return ok({"playlist": self.playlist(pid, lib.playlists[pid], one("u", "load"), entries=True)})
        if endpoint == "updatePlaylist":
            p = lib.playlists[one("playlistId")]
            if one("name"):
                p["name"] = one("name")
            for index in sorted((int(i) for i in params.get("songIndexToRemove", [])), reverse=True):
                del p["entries"][index]
            p["entries"].extend(params.get("songIdToAdd", []))
            p["changed"] = catalog.iso(int(time.time()))
            return ok()
        if endpoint == "deletePlaylist":
            del lib.playlists[one("id")]
            return ok()
        if endpoint == "star":
            for i in params.get("id", []):
                lib.starred_songs[i] = catalog.iso(int(time.time()))
            for i in params.get("albumId", []):
                lib.starred_albums[i] = catalog.iso(int(time.time()))
            for i in params.get("artistId", []):
                lib.starred_artists[i] = catalog.iso(int(time.time()))
            return ok()
        if endpoint == "unstar":
            for key, starred in (("id", lib.starred_songs), ("albumId", lib.starred_albums),
                                 ("artistId", lib.starred_artists)):
                for i in params.get(key, []):
                    starred.pop(i, None)
            return ok()
        if endpoint == "getLyricsBySongId":
            return ok({"lyricsList": {"structuredLyrics": []}})
        if endpoint == "getSimilarSongs":
            count = int(one("count", "50"))
            return ok({"similarSongs": {"song": [lib.song(s.id) for s in random.sample(lib.songs, min(count, 50))]}})
        if endpoint in ("scrobble", "getLyrics", "getUser", "getLicense", "getMusicFolders"):
            return ok({"lyrics": {}} if endpoint == "getLyrics" else
                      {"license": {"valid": True}} if endpoint == "getLicense" else None)
        return error(0, f"Unknown call {endpoint}")

    def playlist(self, pid: str, p: dict, owner: str, entries: bool = False) -> dict:
        songs = [self.library.song_json[i] for i in p["entries"]]
        body = {"id": pid, "name": p["name"], "songCount": len(songs), "duration": sum(s["duration"] for s in songs),
                "owner": owner, "public": False, "changed": p["changed"], "created": p["changed"],
                "coverArt": f"pl-{pid}", "readonly": False}
        if entries:
            body["entry"] = [self.library.song(i) for i in p["entries"]]
        return body

    def send_bytes(self, data: bytes, content_type: str):
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def send_file(self, path: str, content_type: str):
        size = os.path.getsize(path)
        match = RANGE.match(self.headers.get("Range", ""))
        start, end = 0, size - 1
        if match and match.group(1):
            start = int(match.group(1))
            end = min(int(match.group(2)), size - 1) if match.group(2) else size - 1
        self.send_response(206 if match else 200)
        self.send_header("Content-Type", content_type)
        self.send_header("Accept-Ranges", "bytes")
        if match:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start)
            self.wfile.write(f.read(end - start + 1))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--songs", type=int, default=60000)
    parser.add_argument("--port", type=int, default=8790)
    parser.add_argument("--delay-ms", type=int, default=0)
    parser.add_argument("--seed", type=int, default=3)
    args = parser.parse_args()
    Handler.library = Library(args.songs, args.seed)
    Handler.delay = args.delay_ms / 1000
    Handler.silence = silence_file()
    server = ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    print(f"Listening on :{args.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
