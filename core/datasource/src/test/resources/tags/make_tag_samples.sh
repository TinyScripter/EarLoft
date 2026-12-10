#!/bin/sh
# Generates the tag samples next to this script (synthetic 2 s sine tones, no real music). Run again after changing a sample.
set -e
cd "$(dirname "$0")"
ff() { ffmpeg -hide_banner -loglevel error -y "$@"; }
tone() { echo "-f lavfi -i sine=frequency=$1:duration=2"; }
ff -f lavfi -i color=c=steelblue:s=64x64 -frames:v 1 cover.tmp.jpg

MBID_TRACK=11111111-2222-3333-4444-555555555555
MBID_ALBUM=aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee

# MP3, ID3v2.3, with a picture and ReplayGain in TXXX.
ff $(tone 440) -i cover.tmp.jpg -map 0:a -map 1:v -c:a libmp3lame -b:a 32k -c:v mjpeg -disposition:v attached_pic \
  -id3v2_version 3 -metadata title="Mondlicht" -metadata artist="Testband" -metadata album="Nachtstücke" \
  -metadata album_artist="Testband" -metadata track="3/12" -metadata disc="2/2" -metadata date="2016" -metadata genre="Rock" \
  -metadata REPLAYGAIN_TRACK_GAIN="-6.50 dB" -metadata MusicBrainz\ Track\ Id=$MBID_TRACK id3v23.mp3

# MP3, ID3v2.4, compilation, no album artist.
ff $(tone 466) -c:a libmp3lame -b:a 32k -id3v2_version 4 -metadata title="Lied 1" -metadata artist="Testband Alpha" \
  -metadata album="Testsampler" -metadata track="1" -metadata date="2025-05-20" -metadata compilation="1" -metadata genre="Pop" id3v24.mp3

# FLAC, Vorbis comments with a picture, an album MBID and ReplayGain. ffmpeg writes one value per key; several values of a key
# are covered by FileTagsTest.
ff $(tone 494) -i cover.tmp.jpg -map 0:a -map 1:v -c:a flac -c:v mjpeg -disposition:v attached_pic \
  -metadata title="Duett" -metadata ARTIST="Anna" -metadata album="Zweistimmig" -metadata ALBUMARTIST="Anna & Bernd" \
  -metadata TRACKNUMBER="7" -metadata DISCNUMBER="1" -metadata DATE="2001-01-01" -metadata GENRE="Jazz" \
  -metadata MUSICBRAINZ_ALBUMID=$MBID_ALBUM -metadata REPLAYGAIN_ALBUM_GAIN="+1.5 dB" -metadata COMPILATION="0" vorbis.flac

# Ogg Opus.
ff $(tone 523) -c:a libopus -b:a 16k -metadata title="Opus Eins" -metadata artist="Testband Opus" -metadata album="Ogg" \
  -metadata track="1/3" -metadata date="1999" opus.opus

# M4A with the moov atom at the end (ffmpeg's default) and the iTunes atoms.
ff $(tone 587) -c:a aac -b:a 32k -metadata title="Moov hinten" -metadata artist="Testband M4A" -metadata album="M4A Test" \
  -metadata album_artist="Testband M4A" -metadata track="2/9" -metadata disc="1/1" -metadata date="2020" -metadata genre="Electronic" \
  -metadata compilation="1" moov_at_end.m4a

rm cover.tmp.jpg
ls -l
