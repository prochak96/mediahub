# MediaHub

A media app for Google TV.

## What it does

- Search films and shows, with suggestions and your last five searches
- Seasons and episodes
- Torrentio and AIOStreams links, highest resolution first
- Playback with ExoPlayer; Up (or Menu) shows the video and audio formats in use
- IMDb and Rotten Tomatoes ratings (TMDB's when there is no IMDb rating), and
  IMDb episode ratings
- Skip intro, recap and credits buttons; optional auto-skip
- "Up next" countdown and autoplay of the next episode
- More Like This, with See by language; in the player press Down while the
  controls are hidden, or tap the button shown with them

Add your keys under **Settings** in the app, one by one or by pasting
`mediahub.conf`. MediaHub can also be chosen as the external player in other apps.

## Install

Every push builds an APK and attaches it to a pre-release under **Releases**.
Download `mediahub.apk` and sideload it. `signing/debug.keystore` is a test
signing key that lets updates install over the old app: replace it before making
this repository public.

Do not commit API keys or `mediahub.conf`.
