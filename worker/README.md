# MediaHub AI search Worker

This optional Cloudflare Worker adds natural-language interpretation and semantic ranking to MediaHub search. TMDB remains the catalogue source: the model only interprets the query and ranks real TMDB candidates supplied by the Android app.

## Deploy

1. Install Wrangler and authenticate with Cloudflare:
   `npm install -g wrangler`
   `wrangler login`
2. From this directory, configure at least one provider:
   - Groq (default):
     `wrangler secret put GROQ_API_KEY`
   - Optional OpenRouter fallback:
     `wrangler secret put OPENROUTER_API_KEY`
3. Protect your endpoint with a shared app token (required):
   `wrangler secret put APP_TOKEN`
   Enter the same value under **Settings → Accounts and keys → AI search Worker access token** in MediaHub.
4. Deploy:
   `wrangler deploy`

The deployed URL is shown by Wrangler (normally `https://mediahub-ai-search.<your-subdomain>.workers.dev`). Enter it under **Settings → AI search** in MediaHub. AI discovery also needs a working TMDB API key configured in the app; without TMDB, the existing Cinemeta search remains available as a fallback.

## Provider selection and fallback

- Groq is tried first by default, using `openai/gpt-oss-120b` (configured as `GROQ_MODEL` in `wrangler.toml`).
- If Groq fails and an OpenRouter key is configured, the Worker falls back to OpenRouter using `openrouter/free`.
- Change `LLM_PROVIDER` to `openrouter` in `wrangler.toml` to try OpenRouter first.
- Set `OPENROUTER_MODEL` to a specific free model ID (including its `:free` suffix) if you don't want the free-model router.
- Groq is enabled when `GROQ_API_KEY` and `GROQ_MODEL` are configured; the default model is already in `wrangler.toml`.
- Provider credentials stay in Cloudflare Worker secrets; they are never packaged in the APK.

Groq's free developer tier has model-specific rate and token limits; check the current limits for your account and selected model. OpenRouter's free-model allowance can serve as a backup, but has its own changing daily and per-minute limits. Each uncached AI search normally makes two model requests (interpretation and ranking); repeated requests are cached for an hour where Cloudflare's edge cache is available. See https://console.groq.com/docs/rate-limits and https://openrouter.ai/docs/api_reference/limits.

## Behaviour and privacy

The Worker receives search text and, for ranking, a short list of candidate titles, years and plot summaries. It does not receive TMDB credentials, playback URLs, watch history or account credentials. The Worker refuses requests until `APP_TOKEN` is configured and the matching token is entered in the app.

If the Worker is not configured or an AI request fails, MediaHub silently falls back to its existing TMDB/Cinemeta search.

## Plot-based semantic search (second-stage setup)

The Worker can now retrieve films and series by the meaning of their plot summaries, independently of TMDB keyword tags. It uses Cloudflare Workers AI embeddings (`@cf/baai/bge-base-en-v1.5`, 768 dimensions) and a Cloudflare Vectorize index. TMDB remains the source of catalogue metadata; the embedding model does not invent titles.

### One-time Cloudflare setup

1. In GitHub repository **Settings → Secrets and variables → Actions**, add `CLOUDFLARE_API_TOKEN` (with Vectorize edit permissions) and `CLOUDFLARE_ACCOUNT_ID`.
2. Run **Actions → Set up MediaHub semantic index → Run workflow**. This creates `mediahub-plots` with **768 dimensions** and **Cosine** distance, then creates the `language` metadata filter. The dimension is fixed and must match the embedding model.
3. Ensure the Worker deployment uses the bindings in `wrangler.toml`: Workers AI binding `AI`, and Vectorize binding `VECTORIZE` pointing to `mediahub-plots`.
4. Add these Worker secrets (Settings → Variables and Secrets):
   - `TMDB_API_KEY`: a TMDB API key used only by the private catalogue indexer (v3 key or v4 bearer token).
   - `INDEX_TOKEN`: a long random token used only by the protected index endpoint.
   - Keep the existing `APP_TOKEN`, `GROQ_API_KEY`, and optional `OPENROUTER_API_KEY`.
5. In GitHub repository **Settings → Secrets and variables → Actions**, add:
   - `MEDIAHUB_WORKER_URL`: the Worker base URL, with no `/search` suffix.
   - `MEDIAHUB_INDEX_TOKEN`: the same value as the Worker `INDEX_TOKEN`.

The metadata filter must be created before the first catalogue indexing run. Cloudflare's metadata-index creation is asynchronous; if the first workflow fails on a filter, wait briefly and rerun it.

### Populate or refresh the catalogue

Run **Actions → Index MediaHub plot catalogue → Run workflow**. The default is 100 popular pages for movies and 100 for TV (up to 2,000 entries of each type). You can select 1–500 pages per type. Each page is embedded and upserted; rerunning safely updates existing IDs and adds new titles. Start with the default to validate the setup before asking it to index more pages.

This is a popularity-ordered starter catalogue, not every title ever listed by TMDB. Search still combines semantic results with direct title, people and keyword discovery. Re-run the workflow periodically to refresh popular titles. If the index is empty, semantic retrieval returns no matches and normal TMDB search continues to work.

The indexer is protected by `INDEX_TOKEN`, separate from the app's `APP_TOKEN`. Never put either token or the TMDB key in the app, Lua file, or a public repository.

The updated MPV Lua script uses the same semantic search endpoint as Android. Set `llm_endpoint` (Worker base URL, without `/search`) and `llm_access_token` (the existing `APP_TOKEN`) in `script-opts/mediahub.conf`; do not put `INDEX_TOKEN` or `TMDB_API_KEY` there.
