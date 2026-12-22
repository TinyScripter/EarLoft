# Datenschutzerklärung für EarLoft

**Stand:** 22. Dezember 2026  
**App-ID:** de.kleinabersmart.earloft (Handy und Wear-OS-Uhr)  
**Entwickler:** kleinabersmart (Sebastian Walczyk)

Maßgeblich ist die englische Fassung (PRIVACY.md); dies ist eine Übersetzung.

## Überblick

EarLoft ist ein quelloffener Player für deine eigene Sammlung: Musik von deinem Navidrome-, Subsonic-, Jellyfin-, Emby-
oder Plex-Server oder einer WebDAV-Freigabe, Podcasts aus RSS- und Atom-Feeds, Hörbücher von deinem
Audiobookshelf-Server, einer WebDAV-Freigabe oder aus ARD Sounds und Audiodateien auf deinem Gerät.
Datenschutz ist ein Grundprinzip der App. Der Entwickler verfolgt dich nicht, sammelt keine personenbezogenen Daten
und betreibt keinen eigenen Server. Es gibt kein Konto, das du anlegen musst.

---

## 1. Datenerhebung und Tracking

* **Keine personenbezogenen Daten beim Entwickler:** EarLoft sendet weder deinen Namen noch deinen Standort, deine
  Kontakte, Gerätekennungen, deine Bibliothek oder deinen Hörverlauf an den Entwickler oder an sonst jemanden, außer an die
  Dienste, die du selbst einschaltest (Abschnitt 2).
* **Keine Analyse, Werbung oder Tracker:** Die App enthält keine Analyse-Bibliotheken, keine Absturzberichts-Dienste,
  keine Tracking-SDKs und keine Werbenetzwerke.
* **Google Play-Dienste:** Für Chromecast, die Uhr und (wenn du ihn einschaltest) den Abgleich über Google Drive nutzt
  EarLoft Bibliotheken von Google (das Cast SDK, die Wear-OS-Datenschicht und die Anmeldung der Google Play-Dienste). Was diese verarbeiten, regelt Googles Datenschutzerklärung
  (https://policies.google.com/privacy). Nach Googles Angaben erhebt das Cast SDK anonyme Daten über seine Nutzung,
  etwa das Finden von Cast-Geräten, Cast-Sitzungen sowie Angaben zum Handy und zur App, um das Casten zu überwachen und
  zu verbessern; Google bewahrt sie nur kurz auf, gibt sie nicht an Dritte weiter und erstellt daraus kein Profil von
  dir. Der Entwickler erhält keine dieser Daten.
* **Code-Scanner von Google:** Um einen Kopplungscode zu lesen, den EarLoft in einem Auto anzeigt, nutzt EarLoft den
  Code-Scanner von Google (ML Kit, Teil der Google Play-Dienste). Der Scanner öffnet die Kamera selbst, erkennt den Code
  auf dem Gerät und gibt EarLoft nur den Text des Codes; EarLoft erhält keinen Kamerazugriff und keine Bilder. Nach
  Googles Angaben sendet ML Kit Angaben zum Gerät und zur App sowie Fehlercodes und Nutzungsmesswerte zur Diagnose und
  Auswertung an Google; Google gibt diese Daten nicht an Dritte weiter. Der Entwickler erhält keine dieser Daten.

---

## 2. Netzwerkzugriffe

EarLoft verbindet sich nur für die Funktionen mit dem Internet, die du nutzt. Jede Verbindung geht direkt von deinem
Gerät (bzw. deiner Uhr) zum jeweiligen Dienst:

* **Deine eigenen Server:** die Navidrome-/Subsonic-, Jellyfin-, Emby-, Plex- und Audiobookshelf-Server und
  WebDAV-Freigaben, die du hinzufügst.
  Die App gleicht deine Bibliothek ab, streamt und lädt Dateien und meldet zurück, was du in der App tust: Favoriten,
  Playlists, Wiedergabezähler und Hörfortschritt. Eine WebDAV-Freigabe wird nur gelesen: EarLoft listet ihre Ordner
  und liest Tags, Cover und Kapitel neuer oder geänderter Dateien (Teile jeder Datei); Benutzername und Passwort gehen
  mit jeder Anfrage an die Freigabe (nur an genau ihre Adresse, ihr Schema und ihren Port). Favoriten,
  Wiedergabezähler und Fortschritt einer Freigabe bleiben in der App. Wenn **Einstellungen → Musik → Wiedergaben an den Server melden**
  eingeschaltet bleibt, werden gespielte Titel an deinen Musikserver gemeldet; der kann sie an Dienste weitergeben,
  die du dort eingerichtet hast (zum Beispiel Last.fm oder ListenBrainz).
* **Podcast-Feeds:** die Feeds, die du abonnierst, und die Seiten, auf denen deren Folgen und Bilder liegen; betrieben
  von den jeweiligen Anbietern.
* **Empfohlene Podcasts:** Öffnest du die Info-Seite eines Podcasts, dessen Feed andere Podcasts empfiehlt
  (`podcast:podroll`), schlägt EarLoft die Empfehlungen nach: Ist Podcast Index eingeschaltet, wird ihre `podcast:guid`
  an Podcast Index gesendet; sonst, oder wenn Podcast Index eine nicht kennt, wird der empfohlene Feed von seiner
  Adresse geladen, also vom Server seines Anbieters. Ihre Bilder werden ebenfalls geladen. Was gefunden wurde, bleibt auf deinem Gerät, spätere Besuche laden
  nichts erneut; eine Empfehlung, die nicht gefunden wurde, wird nach einer Woche noch einmal versucht. Beim
  Aktualisieren der Abos wird nichts nachgeschlagen.
* **Podcast-Verzeichnisse (optional, standardmäßig aus):** Schaltest du ein Verzeichnis ein (in **Einstellungen →
  Podcasts** oder mit dem Zahnrad auf **Podcast hinzufügen**), wird es nach beliebten Podcasts gefragt, sobald du
  **Podcast hinzufügen** öffnest (dabei werden dein Land und deine Sprache gesendet), und bei einer Suche nach deinen Suchbegriffen: Apple Podcasts (Apples Such-API),
  Podcast Index (die API von podcastindex.org), fyyd (die API von fyyd.de; nur deine Suchbegriffe, es fragt nicht nach
  beliebten Podcasts) und ARD Sounds (öffentliche Schnittstelle der ARD). Sendungen aus ARD Sounds ohne eigenen Feed
  werden ebenfalls über diese Schnittstelle aktualisiert.
* **Hörbücher aus ARD Sounds (optional, standardmäßig aus):** Schaltest du sie in **Einstellungen → Bücher** ein,
  kommen die Bücher und Hörspiele, die du durchstöberst, suchst, abspielst oder herunterlädst, über die öffentliche
  Schnittstelle der ARD. Die Bücher in deiner Bibliothek und die Sendungen, denen du folgst, werden dort regelmäßig,
  auch im Hintergrund (etwa alle 12 Stunden, im WLAN), auf neue Teile, neue Bücher und ihr Ablaufdatum geprüft. Deine
  Suchbegriffe und diese Bücher werden an die ARD gesendet.
* **Bilder aus dem Internet (optional, standardmäßig aus):** Künstlerfotos von Deezer (Künstlernamen werden gesendet),
  fehlende Album-Cover von MusicBrainz und dem Cover Art Archive (Albumtitel und Künstler werden gesendet), fehlende
  Autorenbilder von Audnexus (Autorennamen werden gesendet).
* **Songtexte von LRCLIB (optional, standardmäßig aus):** Schaltest du **Einstellungen → Musik → Songtexte im Internet
  suchen** ein, werden Titel, Künstler und Länge des angezeigten Songs an LRCLIB (lrclib.net) gesendet, um fehlende
  oder synchronisierte Songtexte zu finden.
* **OpenID-Anmeldung bei Audiobookshelf (optional):** Die Anmeldeseite des Identitätsanbieters deines Servers öffnet
  sich in deinem Browser. EarLoft erhält nur die Tokens von deinem Audiobookshelf-Server.
* **Plex-Anmeldung und -Adressen (nur mit einem Plex-Server):** Während du dich anmeldest und einen deiner Server
  wählst, spricht EarLoft mit plex.tv (`plex.tv/api/v2/pins`, `plex.tv/api/v2/user` und
  `clients.plex.tv/api/v2/resources`). plex.tv erhält dabei den Namen der App „EarLoft“, ihre Version, die Plattform
  „Android“, dein Gerätemodell als Gerätenamen und eine zufällige Client-ID je Server (`earloft-` und eine zufällige
  UUID), dazu wie bei jeder Anfrage deine IP-Adresse. Den Code bestätigst du auf der Plex-Seite in deinem Browser;
  dein Plex-Passwort sieht EarLoft nie. Nach der Anmeldung kontaktiert EarLoft plex.tv nur, wenn dein Plex-Server
  unter seiner gespeicherten Adresse nicht antwortet (etwa unterwegs, nach einem Netzwechsel oder einer neuen
  öffentlichen IP-Adresse): Dann holt die App die aktuellen Adressen des Servers (`clients.plex.tv/api/v2/resources`)
  mit denselben Angaben und deinem Plex-Token und nimmt die erste, die antwortet. Dieselben Angaben
  (Name, Version, Plattform, Gerätemodell und Client-ID) gehen mit jeder Anfrage an deinen eigenen Plex-Server.
  Erreicht EarLoft deinen Plex-Server nur über das Relay von Plex, laufen Musik und Cover über Server von Plex;
  Adressen auf `plex.direct` löst der DNS von Plex auf. plex.tv ist ein Dienst von Plex; dort gilt dessen eigene
  Datenschutzerklärung.
* **Synchronisierung zwischen Geräten (optional, standardmäßig aus):** Unter **Einstellungen → Allgemein →
  Synchronisierung** kannst du mehrere Geräte auf demselben Stand halten. Gesendet wird erst, wenn du dort einen Weg
  einschaltest:
  * **Google Drive:** Nachdem du ein Google-Konto gewählt und den Zugriff erlaubt hast, schreibt jedes deiner Geräte
    eine Datei in einen versteckten Ordner *deines* Google Drive, den nur EarLoft lesen kann (Berechtigung
    `drive.appdata`; deine übrigen Dateien sieht EarLoft nicht). Die Datei enthält deine Podcast-Abos (Feed-Adressen)
    mit ihren Einstellungen, den Hörfortschritt von Folgen und Büchern mit ihren Kennungen (Feed-Adresse und
    Folgen-ID, Adresse deines Audiobookshelf-Servers und Buch-ID), markierte Folgen, Lesezeichen mit Titel und Notiz,
    die Reihenfolge von „Weiterhören“, die Bücher aus ARD Sounds in deiner Bibliothek, die Podcast-Hörstatistik
    (Hördauer je Podcast, Folge und Tag, von diesem Gerät und von den anderen Geräten, die es kennt, mit den Titeln), dieselbe
    Hörstatistik für Hörbücher auf dem Gerät, aus ARD Sounds und von WebDAV-Freigaben (Hördauer je Buch und Tag, mit den
    Titeln und der Adresse der Freigabe), die Musik, die du gehört hast (je Wiedergabe Album-Künstler, Album, Jahr, CD- und
    Titelnummer und Titel des Songs, Beginn und gehörte Dauer, von diesem Gerät und von den anderen Geräten, die es kennt),
    eine zufällige Geräte-ID und den Gerätenamen. Außerdem fragt EarLoft bei Google Drive die E-Mail-Adresse des Kontos ab und
    behält sie auf deinem Gerät, nur um dir das verbundene Konto anzuzeigen. Die Datei enthält nie Passwörter, API-Schlüssel oder Anmelde-Tokens. Google speichert die Datei in
    deinem Konto; sie ist nicht Ende-zu-Ende-verschlüsselt. **Daten in Google Drive löschen** entfernt die Dateien
    aller Geräte; ein Gerät, auf dem der Abgleich noch an ist, schreibt seine Datei beim nächsten Lauf neu – schalte ihn
    dort vorher aus. Dateien eines Geräts, das ein halbes Jahr nicht abgeglichen hat, werden automatisch entfernt. Du
    kannst den Zugriff auch in deinem Google-Konto widerrufen.
  * **gpodder-Server:** Verbindest du gpodder.net, einen eigenen gpodder-Server oder Nextcloud (GPodder Sync), sendet
    EarLoft deine Podcast-Abos (Feed-Adressen) und zu jeder gespielten Folge die Adressen von Feed und Audiodatei, die
    Folgen-ID, die Position, die Länge und die Zeit, dazu den Gerätenamen „EarLoft (…)“ und eine Geräte-ID (`earloft-`
    und eine Zufallszahl). Benutzername und Passwort
    gehen mit jeder Anfrage an diesen Server; andere Apps, die mit demselben Konto angemeldet sind, sehen diese Daten.
    gpodder.net ist ein kostenloser Dienst Dritter; dort gilt dessen eigene Datenschutzerklärung.
* **Chromecast (optional):** Wenn du castest, bekommt das Cast-Gerät in deinem Netzwerk die Adresse des Titels und
  spielt ihn direkt von deinem Server ab. Titel, die nur auf deinem Handy liegen (oder deren Server das Cast-Gerät nicht
  erreicht, oder aus einer WebDAV-Freigabe, die dein Passwort braucht), lädt es stattdessen vom Handy – bei einer
  Freigabe holt das Handy die Datei mit deinem Passwort und reicht sie weiter, das Cast-Gerät bekommt das Passwort nie: Während du castest, betreibt EarLoft in deinem WLAN einen kleinen Webserver,
  der nur die Titel und Cover dieser Cast-Sitzung ausliefert, über einfaches HTTP, unter Adressen mit einem Geheimnis,
  das mit jeder Sitzung wechselt. Andere Cast-Apps in deinem Netzwerk können diese Adressen sehen. Solange das Cast-Gerät
  vom Handy lädt, hält die App das Handy und sein WLAN wach.

EarLoft kontaktiert keine anderen Dienste (abgesehen von den Google Play-Diensten, siehe Abschnitt 1). Links, die du teilst, zeigen auf offene Quellen (MusicBrainz, die Website
und den Feed des Podcasts, Open Library), nie auf deine eigenen Server; die App selbst ruft diese Seiten beim Teilen
nicht auf.

---

## 3. Speicherung und Sicherheit

* **Lokale Speicherung:** Deine Bibliothek, Abos, Downloads, dein Hörfortschritt, Statistiken und Einstellungen werden
  auf deinem Gerät gespeichert (und auf deiner Uhr, soweit du etwas darauf lädst).
* **Zugangsdaten:** Server-Passwörter (auch das eines gpodder- oder Nextcloud-Kontos für die Synchronisierung),
  API-Schlüssel und Anmelde-Tokens werden mit dem Android Keystore verschlüsselt gespeichert. Bei Jellyfin und Emby wird
  nur das Anmelde-Token behalten, nicht das Passwort. Bei Plex behält EarLoft das Token und die Kennung des Servers,
  nie dein Plex-Passwort. Eine WebDAV-Freigabe braucht ihr Passwort bei jeder Anfrage; es wird deshalb wie ein
  Server-Passwort (verschlüsselt) gespeichert. Für Google Drive behält EarLoft weder Passwort noch Token; die
  Google Play-Dienste stellen für jeden Abgleich ein kurzlebiges Zugriffs-Token bereit.
* **Unverschlüsselte Verbindungen:** Server und Feeds sind auch über einfaches HTTP erreichbar (zum Beispiel zu Hause).
  Die App warnt dich, bevor sie eine unverschlüsselte Verbindung zu einem Server nutzt.

---

## 4. Sicherungen

* **Android-Sicherung:** Nutzt du die Android-Sicherung in dein Google-Konto, enthält sie deine Einstellungen und das,
  was kein Server kennt: deine Server *ohne* Passwörter, Abos, Hörfortschritt, lokale Playlists, Hörstatistiken und
  welche Folgen heruntergeladen waren. Sie enthält nie die Bibliotheksdatenbank, heruntergeladene Dateien, Passwörter,
  API-Schlüssel oder Anmelde-Tokens, auch nicht die Einstellungen der Synchronisierung: Ein wiederhergestelltes Gerät
  verbindet sich wie ein neues. Feed-Adressen bleiben, wie sie sind: Steckt ein Anbieter einen persönlichen
  Schlüssel in die Adresse eines bezahlten Feeds, ist diese Adresse Teil der Sicherung.
* **Sicherungsdatei:** **Einstellungen → Allgemein → Sicherung** erstellt eine Datei mit demselben Inhalt, die du
  selbst aufbewahrst, ebenfalls ohne Passwörter, API-Schlüssel und Anmeldungen, aber mit den Feed-Adressen (siehe
  oben). Wo du diese Datei speicherst oder mit wem du sie teilst, entscheidest du.

---

## 5. Wear OS, Android Auto und andere Apps

* **Uhr:** Handy und Uhr tauschen Daten über die Wear-OS-Datenschicht (Google Play-Dienste) aus: deine
  Server-Einstellungen samt den Zugangsdaten, die die Uhr braucht, was du auf die Uhr laden willst,
  Wiedergabebefehle und den Hörfortschritt. Die Uhr verbindet sich dann selbst mit deinen Servern und Podcast-Feeds und lädt Bücher aus
  ARD Sounds direkt von der ARD. Sind Handy und Uhr nicht per Bluetooth verbunden, können die Google Play-Dienste diese
  Daten über Googles Cloud leiten; nach Googles Angaben sind sie dabei Ende-zu-Ende-verschlüsselt.
* **Android Auto:** Deine Bibliothek wird im Auto über Android Auto auf deinem Handy angezeigt.
* **Mediensteuerung:** Wie jede Medien-App teilt EarLoft dem System mit, was gerade läuft (Titel, Künstler, Cover), für
  die Benachrichtigung, den Sperrbildschirm, das Widget und verbundene Geräte. Andere Apps können nur die Wiedergabe
  steuern; sie können deine Bibliothek nicht durchsuchen und deine Warteschlange nicht ändern.

---

## 6. Berechtigungen

Alle Berechtigungen werden erst abgefragt, wenn sie gebraucht werden, und die App funktioniert mit dem, was du
erlaubst:

* **Musik und Audio** (`READ_MEDIA_AUDIO`, auf älteren Android-Versionen Speicherzugriff): nur wenn du Musik, Podcasts
  oder Bücher auf diesem Gerät einschaltest, um deine Audiodateien zu lesen.
* **Benachrichtigungen** (`POST_NOTIFICATIONS`): für neue Inhalte und den Download-Fortschritt.
* **Geräte im lokalen Netzwerk** (`ACCESS_LOCAL_NETWORK`, ab Android 17): um Server in deinem Heimnetz zu erreichen.
* **Internet, Netzwerkstatus, Vordergrunddienste** für Wiedergabe, Downloads und Übertragungen auf die Uhr.
* **Gerät wach halten** (`WAKE_LOCK`): damit Wiedergabe, Downloads und Casten bei ausgeschaltetem Bildschirm weiterlaufen.
* **Vibration** (`VIBRATE`): kurze Rückmeldung, z. B. wenn der Sleep-Timer durch Schütteln verlängert wird.
* Auf der Uhr zusätzlich **Netzwerkstatus ändern** (`CHANGE_NETWORK_STATE`): um für Downloads WLAN anzufordern.
* **Start nach einem Neustart** (`RECEIVE_BOOT_COMPLETED`): damit geplante Abgleiche und Downloads nach einem Neustart
  des Geräts weiterlaufen.

Der Sleep-Timer von Büchern und Folgen lässt sich durch Schütteln des Handys verlängern; dafür wird der Bewegungssensor
(Beschleunigungssensor) nur in der letzten Minute des Timers und bis zu zwei Minuten nach seinem Ablauf gelesen. Seine
Werte verlassen das Gerät nie. Du kannst das in den Einstellungen ausschalten.

EarLoft fragt nicht nach Zugriff auf Standort, Mikrofon, Kamera, Kontakte, Telefon oder Bluetooth. Der Code-Scanner (Abschnitt 1) nutzt die
Kamera innerhalb der Google Play-Dienste, nicht über EarLoft.

---

## 7. Open Source

EarLoft ist quelloffene Software. Den vollständigen Quellcode kannst du im öffentlichen Repository einsehen:
https://github.com/TinyScripter/EarLoft

---

## 8. Kontakt und Anfragen

EarLoft wird von Sebastian Walczyk entwickelt und bei Google Play unter dem Entwicklernamen kleinabersmart veröffentlicht.
Verantwortlich für diese Datenschutzerklärung: Sebastian Walczyk (kleinabersmart).

Für Fragen oder Anliegen zu deinen Daten und zu dieser Datenschutzerklärung schreib bitte eine E-Mail. Fehlerberichte und
allgemeine Fragen kannst du auch als Issue im öffentlichen Repository eröffnen (dafür brauchst du ein GitHub-Konto, und
Issues sind öffentlich):

* **E-Mail:** info@kleinabersmart.de
* **GitHub Issues:** https://github.com/TinyScripter/EarLoft/issues
