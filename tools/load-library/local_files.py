#!/usr/bin/env python3
"""Writes a large made-up local music library: tiny MP3s with full ID3v2.4 tags, for load tests of the local scan (Spike S3).

Usage: local_files.py [--songs 12000] [--seed 7] [--out build/load-library/Music/LoadTest]

Every file is one second of silence (about 4 KB) behind its tags: title, artists (several as separate values), album
artist, album, track and disc with totals, year, genres, the compilation flag, MusicBrainz IDs and ReplayGain on most
files. Half of the albums carry their cover in every file (APIC), a third of the rest a `cover.jpg` in the folder.

Push and index on the emulator:
    adb -s <serial> push build/load-library/Music/LoadTest /sdcard/Music/
    adb -s <serial> shell content call --uri content://media/ --method scan_volume --arg external_primary
Remove again:
    adb -s <serial> shell rm -r /sdcard/Music/LoadTest
    adb -s <serial> shell content call --uri content://media/ --method scan_volume --arg external_primary
"""
import argparse
import io
import os
import re
import shutil
import struct
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import catalog  # noqa: E402

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))


def syncsafe(n: int) -> bytes:
    return bytes([(n >> 21) & 0x7F, (n >> 14) & 0x7F, (n >> 7) & 0x7F, n & 0x7F])


def frame(frame_id: str, data: bytes) -> bytes:
    return frame_id.encode() + syncsafe(len(data)) + b"\x00\x00" + data


def text(frame_id: str, *values: str) -> bytes:
    return frame(frame_id, b"\x03" + "\x00".join(values).encode())


def user_text(description: str, value: str) -> bytes:
    return frame("TXXX", b"\x03" + description.encode() + b"\x00" + value.encode())


def picture(jpeg: bytes) -> bytes:
    return frame("APIC", b"\x00image/jpeg\x00\x03\x00" + jpeg)


def tag(frames: list[bytes]) -> bytes:
    body = b"".join(frames)
    return b"ID3\x04\x00\x00" + syncsafe(len(body)) + body


def cover_jpeg(key: str, size: int = 500) -> bytes:
    from PIL import Image, ImageDraw
    r, g, b = catalog.color_for(key)
    image = Image.new("RGB", (size, size), (r, g, b))
    ImageDraw.Draw(image).rectangle((size * 0.25, size * 0.25, size * 0.75, size * 0.75), fill=(255 - r, 255 - g, 255 - b))
    out = io.BytesIO()
    image.save(out, "JPEG", quality=75)
    return out.getvalue()


def safe(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|]', "_", name).strip(" .") or "_"


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--songs", type=int, default=12000)
    parser.add_argument("--seed", type=int, default=7)
    parser.add_argument("--out", default=os.path.join(REPO, "build", "load-library", "Music", "LoadTest"))
    args = parser.parse_args()

    os.makedirs(os.path.join(REPO, "build", "load-library"), exist_ok=True)
    silence = os.path.join(REPO, "build", "load-library", "silence-1s.mp3")
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono", "-t", "1",
                    "-b:a", "32k", "-map_metadata", "-1", "-write_xing", "0", "-id3v2_version", "0", silence], check=True)
    with open(silence, "rb") as f:
        audio = f.read()

    shutil.rmtree(args.out, ignore_errors=True)
    _, albums, songs = catalog.build(args.songs, args.seed)
    embedded = covers = total_bytes = 0
    for index, album in enumerate(albums):
        folder = os.path.join(args.out, safe(album.artist.name)[:60], f"{safe(album.name)[:60]} [{album.id}]")
        os.makedirs(folder, exist_ok=True)
        jpeg = cover_jpeg(album.id) if index % 2 == 0 else None
        if jpeg is None and index % 3 == 0:
            with open(os.path.join(folder, "cover.jpg"), "wb") as f:
                f.write(cover_jpeg(album.id))
            covers += 1
        discs = max(s.disc for s in album.songs)
        for song in album.songs:
            frames = [
                text("TIT2", song.title),
                text("TPE1", *[a.name for a in song.artists]),
                text("TPE2", album.artist.name),
                text("TALB", album.name),
                text("TRCK", f"{song.track}/{sum(1 for s in album.songs if s.disc == song.disc)}"),
                text("TPOS", f"{song.disc}/{discs}"),
                text("TDRC", str(song.year)),
                text("TCON", *song.genres),
            ]
            if album.compilation:
                frames.append(text("TCMP", "1"))
            if song.mbid:
                frames.append(user_text("MusicBrainz Release Track Id", song.mbid))
            if album.mbid:
                frames.append(user_text("MusicBrainz Album Id", album.mbid))
            if song.replay_gain:
                frames.append(user_text("REPLAYGAIN_TRACK_GAIN", f"{song.replay_gain['trackGain']:.2f} dB"))
                frames.append(user_text("REPLAYGAIN_ALBUM_GAIN", f"{song.replay_gain['albumGain']:.2f} dB"))
            if jpeg:
                frames.append(picture(jpeg))
                embedded += 1
            data = tag(frames) + audio
            name = f"{song.disc}-{song.track:02d} - {safe(song.title)[:80]}.mp3"
            with open(os.path.join(folder, name), "wb") as f:
                f.write(data)
            total_bytes += len(data)
    print(f"{len(songs)} files in {len(albums)} albums, {embedded} with embedded cover, {covers} cover.jpg, "
          f"{total_bytes / 1e6:.0f} MB in {args.out}")


if __name__ == "__main__":
    main()
