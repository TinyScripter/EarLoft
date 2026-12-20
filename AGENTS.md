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
2. Commit only the fix there and raise `VERSION_PATCH` in `gradle.properties` (e.g. 1.0.1), with release notes for the new version code of the phone and, if the watch app is part of the release (see below), of the watch.
3. Tag and publish the release from that branch (e.g. `v1.0.1`).
4. Cherry-pick the fix (not the version change) to `main`.
Keep the release branch for further fixes of that version; never merge it back into `main`.

## Wear OS app in the Play Store
Every watch release goes through a stricter and longer Play review, so the watch app is only uploaded to the Play Store (`wear:*` tracks) if the update brings watch users something; a new version number or a rebuild alone is not a reason.
Before every Play release, check `git diff <tag of the last Play release>..HEAD` and `bundle exec fastlane tracks` (shows the version codes live per track):
- Reason for a watch release: a new feature or a noticeable change on the watch; a bug fix that affects the watch (also in shared modules `:core:*`); a change to the phone–watch sync (`:core:wearsync`) that a watch with the old version cannot handle; a Play requirement for the watch (e.g. the yearly `targetSdk` deadline) or a security fix in a dependency the watch uses.
- No reason: the version number; phone-only code in shared modules (e.g. the Android Auto browse tree in `:core:playback`, which the watch never browses); refactorings, dependency updates or translations without a noticeable effect on the watch; comments, docs.
- In doubt, ask before the release.
The phone must keep working with the watch version that is live in Play; sync changes stay backward compatible or are a reason for a watch release (see above).
Without watch changes, upload only the phone bundle (`fastlane internal phone:<aab>` without `wear:`) and write no watch release notes. The GitHub release still contains the watch APK/AAB as built by `release.yml`.

## Store listing uploads
Upload only what changed: pick the part (`fastlane texts`, `graphics`, `screenshots`; `listing` only if all of them changed) and the languages (`languages:fr,es` or `except:de,en`; folder name like `pt-BR`, or its first part like `de` if unique).
Languages that are not selected are not uploaded again and stay in Play as they are. "All languages except German and English" means `except:de,en`, not a full upload.
Before `publish:true`, run the same command without it (validation only) and name the selected languages and parts.
Release notes are not affected: a release always carries the notes of every language.
