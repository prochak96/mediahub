const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization",
  "Content-Type": "application/json; charset=utf-8",
};

function reply(data, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: cors });
}

function parseJson(text) {
  const clean = String(text || "").trim().replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/, "");
  const start = clean.indexOf("{");
  const end = clean.lastIndexOf("}");
  if (start < 0 || end <= start) throw new Error("Model did not return JSON");
  return JSON.parse(clean.slice(start, end + 1));
}

function providers(env) {
  const groq = env.GROQ_API_KEY && env.GROQ_MODEL
    ? { name: "groq", url: "https://api.groq.com/openai/v1/chat/completions", key: env.GROQ_API_KEY, model: env.GROQ_MODEL }
    : null;
  const openrouter = env.OPENROUTER_API_KEY
    ? { name: "openrouter", url: "https://openrouter.ai/api/v1/chat/completions", key: env.OPENROUTER_API_KEY, model: env.OPENROUTER_MODEL || "openrouter/free" }
    : null;
  const ordered = env.LLM_PROVIDER === "groq" ? [groq, openrouter] : [openrouter, groq];
  return ordered.filter(Boolean);
}

// A second Groq model, if named, is tried before leaving Groq.
async function complete(env, system, user, maxTokens, backupModel) {
  const configured = providers(env).flatMap(provider =>
    provider.name === "groq" && backupModel && backupModel !== provider.model
      ? [provider, { ...provider, model: backupModel }]
      : [provider]);
  if (!configured.length) throw new Error("Configure an OpenRouter key or a Groq key and model");
  const failures = [];
  for (const provider of configured) {
    const gptOss = provider.name === "groq" && provider.model.includes("gpt-oss");
    // gpt-oss can spend the whole token allowance thinking and answer nothing.
    // Then ask it once more, telling it to think less.
    for (const effort of gptOss ? [null, "low"] : [null]) {
      try {
        const response = await fetch(provider.url, {
          method: "POST",
          headers: {
            "Authorization": `Bearer ${provider.key}`,
            "Content-Type": "application/json",
            ...(provider.name === "openrouter" ? { "HTTP-Referer": "https://mediahub.local", "X-Title": "MediaHub" } : {}),
          },
          body: JSON.stringify({
            model: provider.model,
            temperature: 0.1,
            max_tokens: maxTokens,
            ...(effort ? { reasoning_effort: effort } : {}),
            messages: [{ role: "system", content: system }, { role: "user", content: user }],
          }),
        });
        if (!response.ok) {
          failures.push(`${provider.name} ${provider.model}: HTTP ${response.status}`);
          break;
        }
        const choice = (await response.json()).choices?.[0];
        const content = choice?.message?.content;
        const empty = typeof content !== "string" || !content.trim();
        // cut off part way counts the same: the JSON is unusable
        if (empty || choice.finish_reason === "length") {
          failures.push(`${provider.name} ${provider.model}: ${empty ? "Empty" : "Cut-off"} model response (${choice?.finish_reason || "no reason"})`);
          continue;
        }
        return parseJson(content);
      } catch (error) {
        failures.push(`${provider.name} ${provider.model}: ${error.message}`);
        break;
      }
    }
  }
  // every attempt is named, so the logs show which model failed and how
  throw new Error(failures.join("; ") || "No configured model provider succeeded");
}

async function cachedModel(action, query, candidates, ttlSeconds, work, shouldCache = () => true) {
  const cache = globalThis.caches?.default;
  let keyRequest;
  if (cache) {
    try {
      const raw = JSON.stringify({ action, query, candidates: candidates || [] });
      const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(raw));
      const hash = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, "0")).join("");
      keyRequest = new Request(`https://mediahub-ai-cache.invalid/${hash}`);
      const hit = await cache.match(keyRequest);
      if (hit) return await hit.json();
    } catch { keyRequest = null; }
  }
  const result = await work();
  if (cache && keyRequest && shouldCache(result)) {
    try {
      await cache.put(keyRequest, new Response(JSON.stringify(result), {
        headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${ttlSeconds}` },
      }));
    } catch { /* Cache is an optimization; never fail a search because of it. */ }
  }
  return result;
}


// Wikipedia's full-text search covers whole articles, so it finds plot and character
// clues that TMDB's short overviews and keywords leave out.
async function wikipediaTitles(query) {
  const terms = query.replace(/\bbollywood\b/gi, "Hindi").replace(/\bmovies?\b/gi, "film");
  const url = "https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2"
    + "&generator=search&gsrlimit=20&prop=description&gsrsearch=" + encodeURIComponent(terms);
  try {
    const response = await fetch(url, {
      headers: { "User-Agent": "MediaHub/1.0 (https://github.com/prochak96/mediahub)" },
      signal: AbortSignal.timeout(4000),
    });
    if (!response.ok) {
      console.log("wikipedia lookup failed: HTTP " + response.status);
      return [];
    }
    const pages = (await response.json()).query?.pages || [];
    return pages.sort((a, b) => a.index - b.index).flatMap(page => {
      // e.g. "2007 film by Aamir Khan" or "2019 Indian television series"
      const found = /^((?:19|20)\d\d)\b.*\b(film|series)\b/i.exec(page.description || "");
      if (!found) return [];
      return [{
        title: page.title.replace(/\s*\([^)]*\b(?:film|series)\)$/i, ""),
        year: found[1],
        type: found[2].toLowerCase() === "series" ? "tv" : "movie",
      }];
    });
  } catch (error) {
    console.log("wikipedia lookup failed: " + error.message);
    return []; // an extra source; search carries on without it
  }
}

// Take turns between the two sources so neither crowds the other out.
function mergeTitles(first, second, limit) {
  const merged = new Map();
  for (let i = 0; i < Math.max(first.length, second.length); i++) {
    for (const item of [first[i], second[i]]) {
      if (!item) continue;
      const key = item.type + ":" + item.title.toLowerCase();
      if (!merged.has(key)) merged.set(key, item);
    }
  }
  return [...merged.values()].slice(0, limit);
}

const EMBEDDING_MODEL = "@cf/baai/bge-base-en-v1.5";
const MULTILINGUAL_EMBEDDING_MODEL = "@cf/baai/bge-m3";

async function embedTexts(env, texts, model = EMBEDDING_MODEL) {
  if (!env.AI) throw new Error("Workers AI binding is not configured");
  const response = await env.AI.run(model, { text: texts });
  if (!Array.isArray(response?.data)) throw new Error("Embedding model returned no vectors");
  return response.data;
}

async function indexCatalogPage(env, type, page, forceRefresh = false, multilingual = false) {
  if (!env.TMDB_API_KEY) throw new Error("Configure TMDB_API_KEY as a Worker secret");
  const vectorize = multilingual ? env.VECTORIZE_MULTI : env.VECTORIZE;
  const model = multilingual ? MULTILINGUAL_EMBEDDING_MODEL : EMBEDDING_MODEL;
  const dimensions = multilingual ? 1024 : 768;
  if (!env.AI || !vectorize) throw new Error(multilingual
    ? "Configure Workers AI and VECTORIZE_MULTI bindings"
    : "Configure Workers AI and VECTORIZE bindings");
  const isV3Key = /^[a-f0-9]{32}$/i.test(env.TMDB_API_KEY);
  const url = "https://api.tmdb.org/3/discover/" + type
    + "?include_adult=false&include_video=false&sort_by=popularity.desc&page=" + page
    + (isV3Key ? "&api_key=" + encodeURIComponent(env.TMDB_API_KEY) : "");
  const response = await fetch(url, isV3Key ? {} : { headers: { Authorization: "Bearer " + env.TMDB_API_KEY } });
  if (!response.ok) throw new Error("TMDB catalogue request failed: HTTP " + response.status);
  const payload = await response.json();
  const rows = (payload.results || []).filter(item => item && item.id && item.overview
    && (item.title || item.name));
  if (!rows.length) return { indexed: 0, page, totalPages: payload.total_pages || 0 };
  const ids = rows.map(item => type + "-" + item.id);
  // Re-running an indexing range should not spend Workers AI neurons embedding
  // vectors that are already present. Use forceRefresh=true only for a deliberate rebuild.
  const existing = forceRefresh ? [] : await vectorize.getByIds(ids);
  const existingIds = new Set((existing || []).map(item => item.id));
  const missingRows = rows.filter(item => !existingIds.has(type + "-" + item.id));
  if (!missingRows.length) {
    return { indexed: 0, skipped: rows.length, page, totalPages: payload.total_pages || 0, type };
  }
  const texts = missingRows.map(item => {
    const title = item.title || item.name || "";
    const year = (item.release_date || item.first_air_date || "").slice(0, 4);
    return title + ". " + year + ". " + (item.overview || "");
  });
  const vectors = await embedTexts(env, texts, model);
  if (vectors.length !== missingRows.length) {
    throw new Error(`Embedding count mismatch: expected ${missingRows.length}, received ${vectors.length}`);
  }
  const invalidVector = vectors.findIndex(vector => !Array.isArray(vector) || vector.length !== dimensions
    || vector.some(value => !Number.isFinite(value)));
  if (invalidVector !== -1) {
    throw new Error(`Embedding dimension/value mismatch for ${model}: expected ${dimensions} finite values; vector ${invalidVector} is invalid`);
  }
  const records = missingRows.map((item, i) => ({
    id: type + "-" + item.id,
    values: vectors[i],
    metadata: {
      type,
      tmdbId: item.id,
      title: String(item.title || item.name || "").slice(0, 180),
      year: (item.release_date || item.first_air_date || "").slice(0, 4),
      language: String(item.original_language || "en").slice(0, 8),
      overview: String(item.overview || "").slice(0, 900),
      posterPath: String(item.poster_path || ""),
      backdropPath: String(item.backdrop_path || ""),
      rating: Number(item.vote_average || 0),
    },
  }));
  // Always write to the same index selected for this model. A dimension or
  // model mismatch now fails loudly instead of silently reporting zero indexed.
  await vectorize.upsert(records);
  return {
    indexed: records.length,
    skipped: rows.length - records.length,
    page,
    totalPages: payload.total_pages || 0,
    type,
    index: multilingual ? "mediahub-plots-multilingual" : "mediahub-plots",
    dimensions,
  };
}

async function semanticSearch(env, query, language, limit) {
  if (!env.AI || (!env.VECTORIZE && !env.VECTORIZE_MULTI)) return { results: [], indexReady: false };
  const filter = language ? { language: { $eq: language } } : undefined;
  const topK = Math.max(1, Math.min(50, Number(limit) || 40));
  async function queryIndex(index, model) {
    const vectors = await embedTexts(env, [query], model);
    if (!vectors[0]) throw new Error("Could not embed search query");
    return index.query(vectors[0], {
      topK,
      returnMetadata: "all",
      ...(filter ? { filter } : {}),
    });
  }
  // Both indexes are independent. Query them concurrently, preserving the
  // multilingual-first merge order and allowing either index to fail gracefully.
  const [multiResult, englishResult] = await Promise.all([
    env.VECTORIZE_MULTI
      ? queryIndex(env.VECTORIZE_MULTI, MULTILINGUAL_EMBEDDING_MODEL).catch(error => {
          console.log("multilingual semantic lookup failed: " + error.message);
          return null;
        })
      : Promise.resolve(null),
    env.VECTORIZE
      ? queryIndex(env.VECTORIZE, EMBEDDING_MODEL).catch(error => {
          console.log("English semantic lookup failed: " + error.message);
          return null;
        })
      : Promise.resolve(null),
  ]);
  if (multiResult === null && englishResult === null) {
    throw new Error("Both semantic indexes failed; no search results are available");
  }
  const multilingualMatches = multiResult?.matches || [];
  const englishMatches = englishResult?.matches || [];
  const usedMultilingual = multilingualMatches.length > 0;
  const matches = [
    ...multilingualMatches,
    ...(multilingualMatches.length < topK ? englishMatches : []),
  ];
  const seen = new Set();
  const results = matches.map(match => {
    const m = match.metadata || {};
    return {
      id: Number(m.tmdbId),
      type: m.type === "tv" ? "tv" : "movie",
      title: String(m.title || ""),
      year: String(m.year || ""),
      language: String(m.language || "en"),
      overview: String(m.overview || ""),
      posterPath: String(m.posterPath || ""),
      backdropPath: String(m.backdropPath || ""),
      rating: Number(m.rating || 0),
      score: Number(match.score || 0),
    };
  }).filter(item => {
    if (!Number.isInteger(item.id) || item.id <= 0 || !item.title) return false;
    const key = item.type + ":" + item.id;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  }).slice(0, topK);
  return {
    results,
    indexReady: true,
    multilingual: usedMultilingual,
    // A one-index fallback is useful to the current request, but must not be
    // cached as though it were a complete result from both configured indexes.
    cacheable: (!env.VECTORIZE_MULTI || multiResult !== null) &&
      (!env.VECTORIZE || englishResult !== null),
  };
}

async function handle(request, env) {
  if (request.method === "OPTIONS") return new Response(null, { headers: cors });
  if (request.method !== "POST") return reply({ error: "POST required" }, 405);
  // Content-Length is optional and may be inaccurate. Enforce the limit on
  // the actual bytes received, including chunked requests.
  const body = await request.arrayBuffer();
  if (body.byteLength > 48_000) return reply({ error: "Request too large" }, 413);
  let input;
  try { input = JSON.parse(new TextDecoder().decode(body)); } catch { return reply({ error: "Invalid JSON" }, 400); }
  const action = input.action;
  const adminAction = action === "index" || action === "index-multilingual" || action === "stats";
  const requiredToken = adminAction ? env.INDEX_TOKEN : env.APP_TOKEN;
  if (!requiredToken) return reply({ error: adminAction ? "Worker INDEX_TOKEN is not configured" : "Worker APP_TOKEN is not configured" }, 503);
  if (request.headers.get("Authorization") !== "Bearer " + requiredToken) return reply({ error: "Unauthorized" }, 401);
  const query = typeof input.query === "string" ? input.query.trim().slice(0, 300) : "";
  if (!adminAction && !query) return reply({ error: "A search query is required" }, 400);

  try {
    if (action === "stats") {
      if (!env.VECTORIZE) return reply({ error: "Vectorize binding is not configured" }, 503);
      const stats = await env.VECTORIZE.describe();
      return reply({
        index: "mediahub-plots",
        dimensions: Number(stats.dimensions || 0),
        metric: stats.metric || null,
      });
    }
    if (action === "index" || action === "index-multilingual") {
      const type = input.type === "tv" ? "tv" : input.type === "movie" ? "movie" : "";
      const page = Math.max(1, Math.min(500, Math.floor(Number(input.page) || 1)));
      if (!type) return reply({ error: "type must be movie or tv" }, 400);
      return reply(await indexCatalogPage(env, type, page, input.forceRefresh === true,
        action === "index-multilingual"));
    }
    if (action === "semantic") {
      const language = /^[a-z]{2}$/i.test(String(input.originalLanguage || ""))
        ? String(input.originalLanguage).toLowerCase() : "";
      // Embeddings and vector queries are deterministic for a given query and
      // language. Cache the merged result to avoid paying for repeat searches.
      const limit = Math.max(1, Math.min(50, Number(input.limit) || 40));
      const result = await cachedModel("semantic-v3-" + language + "-limit-" + limit, query, null, 3600,
        () => semanticSearch(env, query, language, limit), value => value.cacheable !== false);
      delete result.cacheable;
      return reply(result);
    }
    if (action === "interpret") {
      let result, modelError;
      // Start Wikipedia alongside interpretation so the two upstream calls overlap.
      const wikipediaPromise = query.trim().length >= 3
        ? wikipediaTitles(query) : Promise.resolve([]);
      try {
      result = await cachedModel("interpret-v7", query, null, 3600, () => complete(env,
        "You convert natural-language movie and TV discovery requests into structured discovery plans. Return JSON only with keys titleQuery, personQuery, keywordQueries, year, mediaType, originalLanguage, suggestedTitles, searchMode. Interpret short, fragmentary searches as natural-language descriptions, not literal title searches. Resolve distinctive character, appearance, costume, disguise, impersonation, heist, relationship, event, or plot clues to the exact released work when confident, even if the clue is not a TMDB keyword. Treat named actors and creators plus distinctive actions, roles, scenes, or plot events as strong identifying evidence. Prefer the actual work containing the described event over works that merely share a broad theme. Extract every important part of the query and use it to identify likely real, released titles; do not overfit to one keyword or return generic thematic lookalikes. searchMode should be specific for a narrow identifying description, a distinctive plot/character/appearance clue, or a highly constrained request; use broad for general recommendations, genres, moods, eras, or open-ended discovery. suggestedTitles is a list of up to 8 objects with title (string), year (string), and type (movie or tv): real, released works you are confident match the whole request, best first, using their English release title. Use an empty list when unsure. keywordQueries must contain 3 to 6 short, distinct, independently searchable plot/setting/theme concepts, not merely TMDB genre tags. For plot descriptions, extract the relationship and event in several forms. Example: \"movies where a wife is accused of murdering her husband\" should yield concepts such as \"wife accused of murder\", \"husband murder\", \"wrongful murder accusation\", and \"marital murder mystery\". For \"psychological thriller set on an island\", use concepts such as \"island setting\", \"psychological thriller\", and \"isolation\". Use an empty array only when no useful concept exists. Also return keywordQuery as the single best concept for backward compatibility. originalLanguage must be a two-letter ISO 639-1 code only when the user explicitly requires a language or an unambiguous film industry (Bollywood means Hindi, hi); otherwise empty. Use empty strings for unknown values. titleQuery should be a useful literal title search or empty if this is not a title lookup. personQuery should contain a named actor/director only when clearly stated. year must be a four-digit year only when explicitly requested. mediaType is movie, tv, or both. Never invent a title or person; leave out any suggestion you are not sure exists. Treat language and industry requests as hard constraints, not preferences.",
        query, 1500, env.GROQ_BACKUP_MODEL));
      } catch (error) {
        modelError = error; // Wikipedia may still name the title
        result = { searchMode: "specific" };
      }
      const fromModel = (Array.isArray(result.suggestedTitles) ? result.suggestedTitles : [])
        .filter(item => typeof item?.title === "string" && item.title.trim()).slice(0, 8)
        .map(item => ({
          title: item.title.trim().slice(0, 120),
          year: /^\d{4}$/.test(String(item.year || "")) ? String(item.year) : "",
          type: item.type === "tv" ? "tv" : "movie",
        }));
      // Asked on every descriptive search: the model can't be trusted to say which ones need it.
      const fromWikipedia = (query.trim().split(/\s+/).length >= 3 || !fromModel.length)
        ? await wikipediaPromise : [];
      // Shows in the Worker logs why a search came back with nothing.
      console.log(JSON.stringify({
        event: "interpret", query, searchMode: result.searchMode || "",
        originalLanguage: result.originalLanguage || "", modelError: modelError?.message || "",
        fromModel: fromModel.map(item => item.title), fromWikipedia: fromWikipedia.map(item => item.title),
      }));
      if (modelError && !fromWikipedia.length) throw modelError;
      return reply({
        titleQuery: typeof result.titleQuery === "string" ? result.titleQuery.slice(0, 120) : "",
        personQuery: typeof result.personQuery === "string" ? result.personQuery.slice(0, 100) : "",
        keywordQuery: typeof result.keywordQuery === "string" ? result.keywordQuery.slice(0, 120) : "",
        keywordQueries: Array.isArray(result.keywordQueries)
          ? [...new Set(result.keywordQueries.filter(item => typeof item === "string").map(item => item.trim()).filter(Boolean).map(item => item.slice(0, 80)))].slice(0, 6)
          : (typeof result.keywordQuery === "string" && result.keywordQuery.trim() ? [result.keywordQuery.trim().slice(0, 80)] : []),
        year: /^\d{4}$/.test(String(result.year || "")) ? String(result.year) : "",
        originalLanguage: /^[a-z]{2}$/i.test(String(result.originalLanguage || "")) ? String(result.originalLanguage).toLowerCase() : "",
        mediaType: ["movie", "tv"].includes(result.mediaType) ? result.mediaType : "both",
        searchMode: result.searchMode === "specific" ? "specific" : "broad",
      suggestedTitles: mergeTitles(fromWikipedia, fromModel, 8),
      });
    }

    if (action === "rank") {
      if (!Array.isArray(input.candidates) || input.candidates.length === 0 || input.candidates.length > 60) {
        return reply({ error: "Provide 1–60 candidates" }, 400);
      }
      const candidates = input.candidates.map(item => ({
        id: Number(item.id),
        type: item.type === "tv" ? "tv" : "movie",
        title: String(item.title || "").slice(0, 120),
        year: String(item.year || "").slice(0, 4),
        overview: String(item.overview || "").slice(0, 320),
      })).filter(item => Number.isInteger(item.id) && item.id > 0);
      const allowed = new Set(candidates.map(item => `${item.type}:${item.id}`));
      const result = await cachedModel("rank-v4", query, candidates, 3600, () => complete(env,
        "Rank the supplied real TMDB candidates by how specifically they satisfy the user's entire discovery request. Identify all key evidence and constraints: named actors or creators, character identity, actions, disguises or appearances, relationships, setting, distinctive plot events, language, era, and requested format. A candidate matching several specific clues must outrank candidates sharing only one broad theme or keyword. When a named performer is supplied, strongly prefer works featuring that performer; when the clue describes a specific scene, role, or plot event, prefer the work that actually contains it over generic thematic lookalikes. Do not let popularity, rating, or shared genre outweigh direct evidence. Use candidate titles, years, and overviews, plus reliable knowledge of the works; short overviews may omit decisive details. If no candidate clearly matches every clue, rank the closest evidence-based matches first without pretending certainty. Return JSON only: {\"ranked\":[{\"id\":number,\"type\":\"movie\"|\"tv\"}]}. Only use IDs and types present in the candidate list. Do not invent titles, IDs, facts, or candidates. Include all plausible candidates, ordered from strongest to weakest match.",
        JSON.stringify({ query, candidates }), 2200, env.GROQ_BACKUP_MODEL));
      const ranked = Array.isArray(result.ranked) ? result.ranked : [];
      const seen = new Set();
      const safe = ranked.map(item => ({
        id: Number(item.id),
        type: item.type === "tv" ? "tv" : "movie",
      })).filter(item => {
        const key = `${item.type}:${item.id}`;
        if (!allowed.has(key) || seen.has(key)) return false;
        seen.add(key);
        return true;
      });
      return reply({ ranked: safe });
    }
    return reply({ error: "Unknown action" }, 400);
  } catch (error) {
    const message = String(error?.message || "AI provider unavailable");
    const neuronLimit = /3036|daily free allocation|10,000 neurons|neuron limit/i.test(message);
    return reply({
      error: message,
      code: neuronLimit ? "AI_NEURON_LIMIT" : "UPSTREAM_ERROR",
      ...(neuronLimit ? { retryAfter: "00:00 UTC (daily Workers AI reset)" } : {}),
    }, neuronLimit ? 429 : 502);
  }
}

export default {
  fetch(request, env) {
    return handle(request, env);
  },
};
