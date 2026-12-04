"""A large made-up music catalog for load tests (Spike S3), the same for the same seed and size.

Shapes a real large library has: a few artists with very many albums and a long tail with one, compilations whose tracks
each have their own artist, songs with several artists ("feat."), several genres per song, multi-disc albums and a box
set with hundreds of tracks, names in several scripts (sorting and the A–Z index), MusicBrainz IDs and ReplayGain on
most but not all songs, and creation dates spread over years ("newest", "Recently added").
"""
import hashlib
import random
from dataclasses import dataclass, field

SYLLABLES = ["ka", "lo", "mi", "ren", "sa", "tor", "vel", "an", "is", "or", "ul", "dra", "fen", "gil", "hal", "jor",
             "kel", "lun", "mar", "nor", "pel", "quin", "ros", "sil", "tam", "ur", "vin", "wen", "yor", "zel"]
WORDS = ["Night", "River", "Glass", "Echo", "Summer", "Silver", "Paper", "Static", "Golden", "Hollow", "Neon", "Quiet",
         "Velvet", "Electric", "Distant", "Northern", "Broken", "Midnight", "Ocean", "Signal", "Fire", "Stone", "Winter",
         "Dream", "Shadow", "Light", "Heart", "City", "Road", "Machine", "Garden", "Tide", "Mirror", "Engine", "Cloud",
         "Lantern", "Harbor", "Orbit", "Satellite", "Thunder", "Wild", "Slow", "Bright", "Lost", "Second", "Last", "First"]
FOREIGN = ["Über den Wolken", "Ça ira", "Ñandú", "Ølstue", "Ångström", "Žalm", "Łąka", "Песня", "Звезда", "Ночь",
           "夜の街", "東京", "春の雨", "서울", "바다", "Ελπίδα", "Θάλασσα", "صحراء", "שמש", "Çay", "İstanbul", "Δέλτα"]
GENRE_ROOTS = ["Rock", "Pop", "Jazz", "Electronic", "Hip-Hop", "Classical", "Folk", "Metal", "Soul", "Blues", "Reggae",
               "Country", "Ambient", "Punk", "Funk", "Latin", "World", "Soundtrack", "House", "Techno", "Indie", "R&B"]
GENRE_PREFIXES = ["", "Alternative ", "Progressive ", "Experimental ", "Post-", "Nu ", "Dark ", "Acid ", "Deep ",
                  "Psychedelic ", "Neo-"]


@dataclass
class Artist:
    id: str
    name: str
    mbid: str | None


@dataclass
class Album:
    id: str
    name: str
    artist: Artist
    year: int
    created: str
    compilation: bool
    mbid: str | None
    genres: list[str]
    songs: list["Song"] = field(default_factory=list)


@dataclass
class Song:
    id: str
    title: str
    album: Album
    artists: list[Artist]
    track: int
    disc: int
    year: int
    genres: list[str]
    duration: int
    bitrate: int
    suffix: str
    size: int
    created: str
    mbid: str | None
    replay_gain: dict | None


def uuid_like(rng: random.Random) -> str:
    h = "%032x" % rng.getrandbits(128)
    return f"{h[:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:]}"


def made_up_name(rng: random.Random, words: int) -> str:
    roll = rng.random()
    if roll < 0.08:
        return rng.choice(FOREIGN) + ("" if rng.random() < 0.5 else " " + rng.choice(WORDS))
    if roll < 0.35:
        return " ".join("".join(rng.choice(SYLLABLES) for _ in range(rng.randint(2, 3))).capitalize()
                        for _ in range(rng.randint(1, 2)))
    name = " ".join(rng.choice(WORDS) for _ in range(words))
    if rng.random() < 0.15:
        name = "The " + name
    if rng.random() < 0.04:
        name = str(rng.randint(1, 99)) + " " + name
    return name


def iso(epoch: int) -> str:
    import datetime
    return datetime.datetime.fromtimestamp(epoch, datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000Z")


def build(song_target: int, seed: int = 3) -> tuple[list[Artist], list[Album], list[Song]]:
    """About [song_target] songs; albums average 11 tracks, artists follow a long tail."""
    rng = random.Random(seed)
    genres = sorted({p + r for p in GENRE_PREFIXES for r in GENRE_ROOTS})
    genres = rng.sample(genres, min(len(genres), 180))

    artist_count = max(10, song_target // 28)
    artists, seen = [], set()
    for i in range(artist_count):
        name = made_up_name(rng, rng.randint(1, 3))
        while name in seen:
            name = made_up_name(rng, rng.randint(1, 3))
        seen.add(name)
        artists.append(Artist(f"ar{i}", name, uuid_like(rng) if rng.random() < 0.75 else None))
    various = Artist("ar-various", "Various Artists", "89ad4ac3-39f7-470e-963a-56509c546377")

    now = 1_796_000_000  # early December 2026
    albums: list[Album] = []
    songs: list[Song] = []

    def add_album(artist: Artist, track_count: int, compilation: bool = False, discs: int = 1) -> None:
        index = len(albums)
        year = rng.randint(1955, 2026)
        album_genres = rng.sample(genres, rng.choice([1, 1, 1, 2, 3]))
        created = now - int(rng.random() ** 2 * 6 * 365 * 86400)
        album = Album(f"al{index}", made_up_name(rng, rng.randint(1, 4)), artist, year, iso(created), compilation,
                      uuid_like(rng) if rng.random() < 0.7 else None, album_genres)
        per_disc = max(1, track_count // discs)
        for n in range(track_count):
            disc, track = n // per_disc + 1, n % per_disc + 1
            if compilation:
                song_artists = [rng.choice(artists)]
            else:
                song_artists = [artist]
            if rng.random() < 0.1:
                song_artists = song_artists + rng.sample(artists, rng.randint(1, 2))
            song_genres = album_genres if rng.random() < 0.85 else rng.sample(genres, rng.randint(1, 3))
            suffix, bitrate = rng.choice([("mp3", 320), ("mp3", 256), ("flac", 980), ("m4a", 256), ("opus", 160)])
            duration = int(rng.triangular(70, 720, 220))
            gain = None
            if rng.random() < 0.6:
                gain = {"trackGain": round(rng.uniform(-12, 2), 2), "albumGain": round(rng.uniform(-10, 0), 2),
                        "trackPeak": round(rng.uniform(0.7, 1.0), 4), "albumPeak": round(rng.uniform(0.8, 1.0), 4)}
            title = made_up_name(rng, rng.randint(1, 5))
            if rng.random() < 0.05:
                title += rng.choice([" (Live)", " (Remastered 2011)", " - Radio Edit", " (Demo)", " [Instrumental]"])
            song = Song(f"s{len(songs)}", title, album, song_artists, track, disc, year, song_genres, duration, bitrate,
                        suffix, duration * bitrate * 125, iso(created + n), uuid_like(rng) if rng.random() < 0.7 else None,
                        gain)
            album.songs.append(song)
            songs.append(song)
        albums.append(album)

    # A box set and a few very prolific artists, then the long tail.
    add_album(artists[0], 320, discs=16)
    for artist in artists[1:4]:
        for _ in range(120):
            add_album(artist, rng.randint(8, 14))
    while len(songs) < song_target:
        roll = rng.random()
        if roll < 0.07:
            add_album(various, rng.randint(14, 40), compilation=True, discs=rng.choice([1, 1, 2]))
        else:
            artist = artists[min(int(rng.paretovariate(1.1)) - 1, len(artists) - 1) if rng.random() < 0.3
                             else rng.randrange(len(artists))]
            add_album(artist, rng.choice([1, 1, 2, 4, 6, 8, 9, 10, 11, 12, 12, 13, 14, 16, 18, 22]),
                      discs=2 if rng.random() < 0.06 else 1)
    return artists + [various], albums, songs


def color_for(key: str) -> tuple[int, int, int]:
    digest = hashlib.md5(key.encode()).digest()
    return digest[0], digest[1], digest[2]
