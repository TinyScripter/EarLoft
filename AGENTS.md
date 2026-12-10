# The App
This is an Android app for self-hosted music (Navidrome, Jellyfin, Emby), podcasts (RSS feeds), audiobooks (Audiobookshelf), and local storage on the device.

# Context and Progress
Anything beyond minor bug fixes and general questions must be checked against `ideas/konzept_und_architektur.md`.
Changes and status updates are maintained in `ideas/stand.md`; completed stage reports are moved to `ideas/stand_erledigt.md`.
Only read `ideas/stand_erledigt.md` and `ideas/konzept_und_architektur_archiv.md` if `stand.md` or `konzept_und_architektur.md` do not provide enough context for the requirement or topic.

# Rules of Conduct
Always perform everything on the Pixel 10 Pro in the emulator. If an emulator is not sufficient, provide feedback.
If a Chromecast device is required, ask which one may be used.
If you have not solved a problem after 3 iterations, stop and ask how to proceed.

# Code Language
Everything in the code must strictly be in English: comments, KDoc, identifiers, log messages, test names, build scripts, and configuration files.
The only exceptions are the contents of localization files (e.g., `values-de/strings.xml`, `PRIVACY.de.md`).

# Commits
All commit messages must strictly be written in English.

# Branches and Releases
`main` is the only long-lived branch and holds the current development state; all regular work is committed there.
Every release is marked by its tag (`v1.0.0`, `v1.1.0-beta.1`, …); publishing a GitHub release for the tag starts the signed build (`.github/workflows/release.yml`).
A fix for an already released version while `main` holds unreleased work goes on a release branch:
1. Create `release/<major>.<minor>` (e.g. `release/1.0`) from the release tag, or reuse it if it already exists.
2. Commit only the fix there and raise `VERSION_PATCH` in `gradle.properties` (e.g. 1.0.1), with release notes for the new version codes of phone and watch.
3. Tag and publish the release from that branch (e.g. `v1.0.1`).
4. Cherry-pick the fix (not the version change) to `main`.
Keep the release branch for further fixes of that version; never merge it back into `main`.
