# MediaHub AI search Worker

This optional Cloudflare Worker adds natural-language interpretation and semantic ranking to MediaHub search. TMDB remains the catalogue source: the model only interprets the query and ranks real TMDB candidates supplied by the Android app.

## Deploy

1. Install Wrangler and authenticate with Cloudflare:
   `npm install -g wrangler`
   `wrangler login`
2. From this directory, configure at least one provider:
   - OpenRouter (recommended default; free model router):
     `wrangler secret put OPENROUTER_API_KEY`
   - Or Groq:
     `wrangler secret put GROQ_API_KEY`
     `wrangler secret put GROQ_MODEL` (use a model currently available to your Groq account)
3. Protect your endpoint with a shared app token (required):
   `wrangler secret put APP_TOKEN`
   Enter the same value under **Settings → Accounts and keys → AI search Worker access token** in MediaHub.
4. Deploy:
   `wrangler deploy`

The deployed URL is shown by Wrangler (normally `https://mediahub-ai-search.<your-subdomain>.workers.dev`). Enter it under **Settings → AI search** in MediaHub. AI discovery also needs a working TMDB API key configured in the app; without TMDB, the existing Cinemeta search remains available as a fallback.

## Provider selection and fallback

- By default, OpenRouter is tried first, using `openrouter/free`, then Groq if both credentials are configured.
- Open `wrangler.toml` and change `LLM_PROVIDER` from `openrouter` to `groq` to try Groq first.
- Set `OPENROUTER_MODEL` to a specific free model ID (including its `:free` suffix) if you don't want the free-model router.
- Groq is enabled only when both `GROQ_API_KEY` and `GROQ_MODEL` are configured.
- Provider credentials stay in Cloudflare Worker secrets; they are never packaged in the APK.

OpenRouter's free-model allowance is currently 50 requests/day and 20/minute for accounts that have purchased less than $10 in credits. Each uncached AI search normally makes two model requests (interpretation and ranking); repeated requests are cached for an hour where Cloudflare's edge cache is available. With the default 50-request daily cap, plan for roughly 25 uncached full searches/day if OpenRouter is the only provider. Limits and available free models can change. See https://openrouter.ai/docs/api_reference/limits.

## Behaviour and privacy

The Worker receives search text and, for ranking, a short list of candidate titles, years and plot summaries. It does not receive TMDB credentials, playback URLs, watch history or account credentials. The Worker refuses requests until `APP_TOKEN` is configured and the matching token is entered in the app.

If the Worker is not configured or an AI request fails, MediaHub silently falls back to its existing TMDB/Cinemeta search.
