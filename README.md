# MediaHub

A media app for Google TV.

## Stage 1: playback test

Plays a stream link with ExoPlayer and shows which video and audio formats and
decoders are in use. Up (or Menu) shows and hides that panel.

Ways to open a link:
- paste it into the app
- choose MediaHub as the external player in another app

## Install

Every push builds an APK and attaches it to a pre-release under **Releases**.
Download `mediahub.apk` and sideload it. These are debug builds signed with a
new key each time, so uninstall the old one before installing a newer one.

Do not commit API keys or `mediahub.conf`.
