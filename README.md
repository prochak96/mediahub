# MediaHub

A media app for Google TV.

## What it does

- Search films and shows, with suggestions and your last five searches
- Seasons and episodes
- Torrentio and AIOStreams links, highest resolution first
- A search box pinned to the top of the home screen
- Links from Torrentio, AIOStreams and your TorBox library
- No search links before a digital release, going by the AIOStreams filter
- When TMDB can't be reached (some ISPs block it), home, search and details
  come from Cinemeta instead
- Home with artwork, Continue watching and My list; details pages with episodes
- Player with its own controls: seek bar, audio and subtitle tracks, speed,
  picture fit, resume, and an Info button for the formats in use
- Subtitles: English by default, your choice remembered per film or episode,
  and a download from OpenSubtitles when a file has none
- Next episode shows a card first, so nothing changes until you choose
- X-Ray in the player, beside the video while it keeps playing: cast with character names, actor pages, trivia from
  Wikipedia and details. It lists everyone credited; there is no face scanning
- IMDb and Rotten Tomatoes ratings (TMDB's when there is no IMDb rating), and
  IMDb episode ratings
- Skip intro, recap and credits buttons; optional auto-skip
- "Up next" countdown and autoplay of the next episode
- More Like This, with See by language, from a details page or the player

Add your keys under **Settings** in the app, one by one or by pasting
`mediahub.conf`. Optional AI-powered natural-language search can be enabled by deploying
the Cloudflare Worker in `worker/` and setting its URL under **Settings → AI search**.
The Worker supports OpenRouter free models and Groq, with provider keys kept server-side.
MediaHub can also be chosen as the external player in other apps.

## Install

Every push builds an APK and attaches it to a pre-release under **Releases**.
Download `mediahub.apk` and sideload it. `signing/debug.keystore` is a test
signing key that lets updates install over the old app: replace it before making
this repository public.

Do not commit API keys or `mediahub.conf`.
