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

async function complete(env, system, user, maxTokens) {
  const configured = providers(env);
  if (!configured.length) throw new Error("Configure an OpenRouter key or a Groq key and model");
  let lastError;
  for (const provider of configured) {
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
          messages: [{ role: "system", content: system }, { role: "user", content: user }],
        }),
      });
      if (!response.ok) {
        lastError = new Error(`${provider.name} returned HTTP ${response.status}`);
        continue;
      }
      const payload = await response.json();
      const content = payload.choices?.[0]?.message?.content;
      if (typeof content !== "string" || !content.trim()) throw new Error("Empty model response");
      return parseJson(content);
    } catch (error) {
      lastError = error;
    }
  }
  throw lastError || new Error("No configured model provider succeeded");
}

async function cachedModel(action, query, candidates, ttlSeconds, work) {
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
  if (cache && keyRequest) {
    try {
      await cache.put(keyRequest, new Response(JSON.stringify(result), {
        headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${ttlSeconds}` },
      }));
    } catch { /* Cache is an optimization; never fail a search because of it. */ }
  }
  return result;
}

async function handle(request, env) {
  if (request.method === "OPTIONS") return new Response(null, { headers: cors });
  if (request.method !== "POST") return reply({ error: "POST required" }, 405);
  if (!env.APP_TOKEN) return reply({ error: "Worker APP_TOKEN is not configured" }, 503);
  if (request.headers.get("Authorization") !== `Bearer ${env.APP_TOKEN}`) {
    return reply({ error: "Unauthorized" }, 401);
  }
  const length = Number(request.headers.get("Content-Length") || 0);
  if (length > 48_000) return reply({ error: "Request too large" }, 413);

  let input;
  try { input = await request.json(); } catch { return reply({ error: "Invalid JSON" }, 400); }
  const action = input.action;
  const query = typeof input.query === "string" ? input.query.trim().slice(0, 300) : "";
  if (!query) return reply({ error: "A search query is required" }, 400);

  try {
    if (action === "interpret") {
      const result = await cachedModel("interpret", query, null, 3600, () => complete(env,
        "You convert natural-language movie and TV discovery requests into structured discovery plans. Return JSON only with keys titleQuery, personQuery, keywordQueries, year, mediaType, originalLanguage. keywordQueries must contain 3 to 6 short, distinct, independently searchable plot/setting/theme concepts, not merely TMDB genre tags. For plot descriptions, extract the relationship and event in several forms. Example: \"movies where a wife is accused of murdering her husband\" should yield concepts such as \"wife accused of murder\", \"husband murder\", \"wrongful murder accusation\", and \"marital murder mystery\". For \"psychological thriller set on an island\", use concepts such as \"island setting\", \"psychological thriller\", and \"isolation\". Use an empty array only when no useful concept exists. Also return keywordQuery as the single best concept for backward compatibility. originalLanguage must be a two-letter ISO 639-1 code only when the user explicitly requires a language or an unambiguous film industry (Bollywood means Hindi, hi); otherwise empty. Use empty strings for unknown values. titleQuery should be a useful literal title search or empty if this is not a title lookup. personQuery should contain a named actor/director only when clearly stated. year must be a four-digit year only when explicitly requested. mediaType is movie, tv, or both. Never invent a title or person. Treat language and industry requests as hard constraints, not preferences."",
        query, 500));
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
      const result = await cachedModel("rank", query, candidates, 3600, () => complete(env,
        "Rank the supplied real TMDB candidates for relevance to the user's discovery request. Return JSON only: {\"ranked\":[{\"id\":number,\"type\":\"movie\"|\"tv\"}]}. Only use IDs and types present in the candidate list. Do not invent titles, IDs, facts, or candidates. Put the strongest semantic matches first. Prefer relevance to plot, mood, themes, and stated constraints over popularity.",
        JSON.stringify({ query, candidates }), 2200));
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
    return reply({ error: error?.message || "AI provider unavailable" }, 502);
  }
}

export default {
  fetch(request, env) {
    return handle(request, env);
  },
};
