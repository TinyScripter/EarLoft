---
layout: default
title: Hilfe und häufige Fragen
permalink: /help-de/
---

[English version](../help/) · [Zur Startseite](../)

# Hilfe und häufige Fragen

## Erste Schritte

### Welche Server und Quellen unterstützt EarLoft?

- **Musik:** Navidrome und andere Subsonic-Server, Jellyfin, Emby und Plex sowie die Musik auf deinem Telefon.
- **Podcasts:** jeder RSS- oder Atom-Feed (auch mit Benutzername und Passwort geschützt), ARD Sounds und
  Podcast-Dateien im Ordner **Podcasts** deines Telefons.
- **Hörbücher:** Audiobookshelf (API-Schlüssel oder OpenID), ARD Sounds und Hörbücher im Ordner **Audiobooks** deines
  Telefons.

Du kannst alles beliebig kombinieren; nichts davon ist Pflicht.

### Nach dem ersten Start ist die App leer. Was nun?

EarLoft bringt keine eigenen Inhalte mit und liest die Dateien deines Telefons erst, wenn du es erlaubst. Öffne die
Einrichtung erneut unter **Einstellungen → Über → Einrichtung erneut zeigen** oder füge direkt eine Quelle hinzu:

- Musikserver: **Einstellungen → Musik → Quellen → Server hinzufügen**
- Musik auf dem Telefon: **Einstellungen → Musik → Quellen → Musik auf diesem Gerät nutzen**
- Podcast: **Podcast hinzufügen** auf der Podcast-Seite von Start oder Bibliothek
- Audiobookshelf: **Einstellungen → Hörbücher → Quellen → Audiobookshelf-Server hinzufügen**

### Ich brauche keine Podcasts (oder Musik, oder Hörbücher). Kann ich sie ausblenden?

Ja: **Einstellungen → Darstellung und Bereiche → Bereiche**. Ein ausgeschalteter Bereich verschwindet aus Start, Bibliothek und
Android Auto.

Auch einzelne Regale und Reiter kannst du ausblenden oder verschieben: **Start und Bibliothek anpassen**, in den
Einstellungen jedes Bereichs unter **Darstellung** oder mit einem langen Druck auf den Titel eines Regals oder Reiters.

## Server

### Mein Server steht zu Hause (`http://192.168.…`). Geht das?

Ja. Die App weist dich einmal darauf hin, dass die Verbindung nicht verschlüsselt ist. Ab Android 17 erlaube
**Geräte im lokalen Netzwerk**, wenn die App fragt; sonst laufen Verbindungen ins Heimnetz ins Leere.

### Wie füge ich einen Plex-Server hinzu?

Wähle unter **Einstellungen → Musik → Quellen → Server hinzufügen** die Art **Plex** und tippe auf **Mit Plex anmelden**. EarLoft
zeigt einen kurzen Code: Bestätige ihn auf der Plex-Seite, die sich öffnet, oder gib ihn auf einem anderen Gerät unter
plex.tv/link ein. Dann wählst du einen deiner Server; EarLoft sucht sich eine Adresse, die antwortet. Dein
Plex-Passwort sieht EarLoft nie. Alternativ tippst du auf **Stattdessen Adresse und Token eingeben**.
Favoriten in EarLoft sind in Plex Bewertungen mit 5 Sternen.

### Mit Plex erscheint dasselbe Album doppelt.

EarLoft führt dieselbe Musik auf verschiedenen Servern über Album-Künstler, Albumtitel und Jahr zusammen. Plex ersetzt
Titel und Jahre sonst durch seine Online-Daten. Schalte in Plex für die Musikbibliothek *Lokale Metadaten bevorzugen*
(*Prefer local metadata*, unter *Bibliothek bearbeiten → Erweitert*) ein und aktualisiere danach die Metadaten der
Bibliothek (*Alle Metadaten aktualisieren*); beim nächsten Abgleich führt EarLoft die Alben zusammen.

### Die Anmeldung bei Audiobookshelf mit OpenID kommt nicht zur App zurück.

Kann dein Browser die Anmeldung nicht an die App zurückgeben, zeigt EarLoft die Adresse, die du in Audiobookshelf unter
*Einstellungen → Authentifizierung → Allowed Mobile Redirect URIs* eintragen musst. Trag sie dort ein und melde dich
erneut an.

## Bedienung

### Wo finde ich eine Einstellung?

Tippe in den **Einstellungen** auf die Lupe und gib ein, was du suchst, zum Beispiel „dunkel“ oder „Backup“. Ein Treffer
führt direkt zur Einstellung.

### „Abspielen“ öffnet den großen Player nicht mehr.

Seit Version 1.3.0 startet die Wiedergabe im kleinen Player am unteren Rand, und du bleibst auf der Seite. Tippe ihn an,
um den großen Player zu öffnen.

### Wo sind die Menüs?

Halte ein Album, einen Song, einen Interpreten, einen Podcast, eine Folge oder ein Hörbuch gedrückt: Das öffnet überall
das Menü des Eintrags. Zeilen haben zusätzlich einen ⋮-Knopf. In Folgenlisten kannst du eine Folge wischen, um sie
einzureihen oder als gehört zu markieren, und **Auswählen** im Menü startet die Auswahl mehrerer Folgen.

### Wie höre ich offline?

Tippe auf den Download-Pfeil bei einem Album, einer Playlist, einer Folge oder einem Hörbuch. Alle Downloads stehen
unter **Einstellungen → Speicher und Downloads**. Automatische Downloads (Favoriten, neueste Alben, neue Folgen, das
nächste Hörbuch einer Reihe) stellst du in den Einstellungen des jeweiligen Bereichs ein.

### Gibt es Widgets für den Startbildschirm?

Ja. Halte eine freie Stelle auf dem Startbildschirm gedrückt, tippe auf **Widgets** und suche nach EarLoft. Es gibt
Widgets für die Wiedergabe und die Warteschlange und je eines für einen Podcast, einen Künstler und einen Autor.

### Wo ist der Equalizer?

Spiele etwas ab, öffne den Player und tippe auf **⋮ → Equalizer**. EarLoft öffnet den Equalizer deines Telefons. Hat dein
Telefon keinen, fehlt der Eintrag; dann hilft eine Equalizer-App.

### Der Einschlaf-Timer endet zu früh.

Bei Podcasts und Hörbüchern verlängerst du ihn, indem du das Telefon schüttelst, während er läuft.

## Uhr, Auto und Chromecast

### Wie kommen Musik, Podcasts oder Hörbücher auf meine Uhr?

Installiere EarLoft auf der Uhr (über den Play Store auf der Uhr) und tippe dann auf das **Uhr-Symbol** bei einem Album, einer Playlist, den Favoriten,
einer Folge oder einem Hörbuch. Die Uhr lädt es selbst über WLAN oder bekommt es vom Telefon. Zum Hören brauchst du
Bluetooth-Kopfhörer; der Lautsprecher der Uhr wird nicht benutzt.

### Ein Eintrag auf der Uhr ist grau.

Er ist noch nicht geladen. Tippe ihn an, dann nennt die Uhr den Grund, zum Beispiel, dass sie auf WLAN oder das Ladegerät
wartet. **Jetzt laden** lädt einmalig auch ohne Ladegerät, **Erneut versuchen** hilft nach einem Fehler. Ob die Uhr nur
am Ladegerät lädt, stellst du am Telefon ein: **Einstellungen → Uhr → Nur am Ladegerät herunterladen**.

### Funktioniert EarLoft mit Android Auto?

Ja. Musik, Podcasts und Hörbücher haben je einen eigenen Reiter neben **Zuletzt**. Du kannst auch „Spiele … auf
EarLoft“ sagen.

### Chromecast spielt nichts ab.

- Das Cast-Gerät holt Songs, Folgen und Hörbücher direkt von deinem Server; es muss dessen Adresse also selbst
  erreichen (nicht `127.0.0.1`, kein selbst signiertes HTTPS-Zertifikat).
- Dateien, die nur auf deinem Telefon liegen, schickt das Telefon selbst: Telefon und Cast-Gerät müssen im selben WLAN sein.
- Mit einem VPN erreicht das Cast-Gerät das Telefon unter Umständen nicht. Nimm EarLoft oder lokale Netze in deiner
  VPN-App aus.

## Sicherung und neues Telefon

### Wie ziehe ich auf ein neues Telefon um?

Erstelle unter **Einstellungen → Synchronisierung und Sicherung → Sicherung erstellen** eine Sicherungsdatei und spiele sie auf dem neuen Telefon ein
(das bietet auch die erste Seite der Einrichtung an). Passwörter, API-Schlüssel und Anmeldungen sind nie in der
Sicherung; die App fragt nach dem Einspielen danach.

### Kann ich EarLoft auf mehreren Geräten nutzen?

Ja. Schalte auf jedem Gerät **Einstellungen → Synchronisierung und Sicherung → Synchronisierung** ein, mit demselben Google-Konto (Google
Drive) oder demselben gpodder-Konto. Abos, Hörstand, Sterne und Lesezeichen bleiben dann gleich. Über
Google Drive kommen auch die Hörstatistik und die gehörte Musik aller Geräte zusammen. Favoriten und Playlists der Musik
brauchen keinen Abgleich: Sie liegen ohnehin auf deinem Musikserver.

## Rückmeldung

### Ich habe einen Fehler gefunden oder eine Idee.

Bitte melde ihn im [Issue-Tracker auf GitHub](https://github.com/TinyScripter/EarLoft/issues). Nenne dabei deine
App-Version (**Einstellungen → Über**), deine Android-Version und, wenn es um einen Server geht, welchen Server in
welcher Version du nutzt.

### Sammelt EarLoft Daten über mich?

Nein. Es gibt keine Werbung, keine Analyse und keinen Server des Entwicklers. Details stehen in der
[Datenschutzerklärung](../privacy-de/).
