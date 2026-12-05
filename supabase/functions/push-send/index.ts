// push-send: sends the queued wake-ups (public.push_queue, migration 0026) as data-only FCM pushes.
// Called by the database (pg_net) right after a message or an account change is queued. Deployed
// with verify_jwt off, so it answers only a request carrying the database's own secret header
// (x-sabbaq-push, generated inside the database by migration 0035 and never typed by anyone).
// Secret FCM_SERVICE_ACCOUNT: the Firebase service account JSON (project kassab-387401).
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

function base64url(data: ArrayBuffer | string): string {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : new Uint8Array(data);
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

// One token per isolate while it is valid (a new RSA signature and OAuth call on every wake-up was waste).
let cachedToken: { value: string; until: number } | null = null;

// One token fetch at a time (audit 13 EF-21): parallel pushes that met a 401 together each signed and fetched their own.
let fetching: Promise<string> | null = null;

function accessToken(sa: { client_email: string; private_key: string; token_uri?: string }): Promise<string> {
  if (cachedToken && cachedToken.until > Date.now()) return Promise.resolve(cachedToken.value);
  if (!fetching) fetching = fetchToken(sa).finally(() => { fetching = null; });
  return fetching;
}

async function fetchToken(sa: { client_email: string; private_key: string; token_uri?: string }): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const header = base64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = base64url(JSON.stringify({
    iss: sa.client_email, scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: sa.token_uri ?? "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600,
  }));
  const pem = sa.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(`${header}.${claim}`));
  const res = await fetch(sa.token_uri ?? "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${header}.${claim}.${base64url(sig)}`,
    signal: AbortSignal.timeout(8_000),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || typeof json.access_token !== "string") {
    logFailure("push-send", "oauth", res.status);
    throw new Error("token_failed");
  }
  // Kept until a little before Google's own expiry, never past it (audit 13 EF-21: a short expires_in was kept 300 s
  // after it ended): five minutes early for an hour's token, a tenth early for a short one.
  const life = Number(json.expires_in) > 0 ? Number(json.expires_in) : 3600;
  const keep = life > 600 ? life - 300 : life * 0.9;
  cachedToken = { value: json.access_token, until: Date.now() + keep * 1000 };
  return json.access_token;
}

type Outcome = "ok" | "gone" | "retry" | "failed";

// One push. Only a token FCM names as unknown is forgotten: a 400 for the message itself (an over-long reason, a
// reserved key) erased valid tokens of the whole fleet (audit A8-04). Busy, unavailable or unreachable is retried.
async function sendOne(projectId: string, bearer: string, token: string, reason: string): Promise<Outcome> {
  try {
    const res = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
      method: "POST",
      headers: { Authorization: `Bearer ${bearer}`, "Content-Type": "application/json" },
      body: JSON.stringify({ message: { token, data: { type: "sync", reason }, android: { priority: "high" } } }),
      signal: AbortSignal.timeout(8_000),
    });
    const body = await res.text();
    if (res.ok) return "ok";
    // Only FCM's own word for a dead token forgets it (audit 13 EF-01): a 404 also answers a wrong project id or a
    // disabled FCM API, and that wiped every token of the fleet on the first broadcast.
    const code = fcmErrorCode(body);
    if (code === "UNREGISTERED") return "gone";
    if (res.status === 400 && (code === "INVALID_ARGUMENT" && /registration token/i.test(body))) return "gone";
    if (res.status === 404) return "failed";
    // Only the token this push used is dropped (Gemini 279 #5): another row may already have fetched a fresh one.
    if (res.status === 401 && cachedToken?.value === bearer) cachedToken = null;
    if (res.status === 401 || res.status === 429 || res.status >= 500) return "retry";
    return "failed";
  } catch {
    return "retry";
  }
}

// FCM v1's error code (error.details[].errorCode), or null when the body says none.
function fcmErrorCode(body: string): string | null {
  try {
    const parsed = JSON.parse(body) as { error?: { details?: Array<{ errorCode?: unknown }> } };
    const code = parsed?.error?.details?.find((d) => typeof d?.errorCode === "string")?.errorCode;
    return typeof code === "string" ? code : null;
  } catch {
    return null;
  }
}

// At most [limit] pushes in flight: a broadcast sent one after another outlived its two-minute claim and was sent twice.
async function pool<T, R>(items: T[], limit: number, work: (item: T) => Promise<R>): Promise<R[]> {
  const out: R[] = new Array(items.length);
  let next = 0;
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (next < items.length) { const i = next++; out[i] = await work(items[i]); }
  }));
  return out;
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return jsonResp({ error: "method" }, 405);
  const given = req.headers.get("x-sabbaq-push") ?? "";
  // The database's secret is 64 hex characters: anything else is refused before any call to the database (audit 13 EF-11).
  if (!/^[0-9a-f]{64}$/.test(given)) return jsonResp({ error: "unauthorized" }, 401);
  const { data: authorized, error: authError } = given
    ? await supabase.rpc("push_send_authorized", { p_secret: given })
    : { data: false, error: null };
  if (authError) return jsonResp({ error: "server" }, 503);
  if (authorized !== true) return jsonResp({ error: "unauthorized" }, 401);
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
  if (!raw) return jsonResp({ sent: 0, reason: "no_service_account" }, 200);
  let sa!: { project_id: string; client_email: string; private_key: string; token_uri?: string };
  try { sa = JSON.parse(raw); } catch { return jsonResp({ sent: 0, reason: "bad_service_account" }, 500); }
  // A service account without its three fields is no account: nothing is sent and no token is judged by it.
  if (!sa || typeof sa.project_id !== "string" || !/^[a-z][a-z0-9-]{4,62}$/.test(sa.project_id)
      || typeof sa.client_email !== "string" || typeof sa.private_key !== "string") {
    return jsonResp({ sent: 0, reason: "bad_service_account" }, 500);
  }
  // The database's call gives up after 5 s (pg_net): the sends run after the answer, as long as they need inside the
  // function's budget (audit 13 EF-04: a cut call could stop the batch midway). Where the runtime has no waitUntil (tests,
  // a local serve) they run before the answer as before.
  const work = async (): Promise<Response> => {
    const started = Date.now();
    let sent = 0;
    // A message to a group of drivers (0030) queues one row per driver and wakes this function once:
    // it keeps taking batches until the queue is empty, inside a time budget; the minute job sends the rest.
    // A new batch starts only while a whole one still fits the rows' two-minute claim and the function's 150 s (audit 13
    // EF-13: one started at 99 s ran on past both).
    while (Date.now() - started < 60_000) {
      // Claimed rows (0114, FOR UPDATE SKIP LOCKED): the database's wake-up and the minute job never send one row twice.
      const { data: queue, error: claimError } = await supabase.rpc("push_claim", { p_limit: 50 });
      if (claimError) return jsonResp({ sent, error: "claim_failed" }, 500);
      if (!queue || queue.length === 0) break;
      let bearer: string;
      try { bearer = await accessToken(sa); } catch {
        // The claimed rows stay unsent and are taken again when their claim ends.
        return jsonResp({ sent, error: "token_failed" }, 503);
      }
      // Four rows at a time, 16 pushes each: at most 64 connections in flight (audit 06 H-06: 50 × 16 = 800).
      // One row's failure never loses the others' results (they were settled one by one before).
      const results = await pool(queue as { id: number; driver_id: string | null; reason: string }[], 4, (item) => (async () => {
        // A broadcast reaches every token, a page at a time by key (a single select stops at the API's row limit, and an
        // offset skipped tokens when another row deleted dead ones meanwhile).
        // Read through the server (0138, audit 15 §8.7): never a refused or blocked account's token, never one the phone
        // stopped renewing 90 days ago. A database before 0138 has no such function: the table as before.
        const tokens: { token: string }[] = [];
        for (let last = ""; ;) {
          let { data: page, error } = await supabase.rpc("push_tokens_page",
            { p_secret: given, p_driver: item.driver_id, p_after: last === "" ? null : last, p_limit: 1000 });
          if (error && (error.code === "PGRST202" || error.code === "42883")) {
            let q = supabase.from("push_tokens").select("token").order("token").gt("token", last).limit(1000);
            if (item.driver_id) q = q.eq("driver_id", item.driver_id);
            ({ data: page, error } = await q);
          }
          // Tokens not read are no push sent: the row stays unsent and is taken again (it was marked sent with 0/0).
          if (error) return 0;
          const rows = (page ?? []) as { token: string }[];
          tokens.push(...rows);
          if (rows.length < 1000) break;
          last = rows[rows.length - 1].token;
        }
        const outcomes = await pool(tokens, 16, (t) => sendOne(sa.project_id, bearer, t.token, item.reason));
        // A 401 dropped the cached token: the pushes it refused are sent once more with a fresh one (a broadcast was
        // marked sent with them lost).
        const again = outcomes.map((o, n) => o === "retry" ? n : -1).filter((n) => n >= 0);
        // Whichever row fetched the fresh token, these pushes go again with it (Gemini 279 #5: a row that saw another
        // row's fresh token already cached skipped its own retry, and those phones were marked sent without the push).
        if (again.length > 0) {
          try {
            const fresh = await accessToken(sa);
            if (fresh === bearer) throw new Error("same_token");
            const second = await pool(again, 16, (n) => sendOne(sa.project_id, fresh, tokens[n].token, item.reason));
            again.forEach((n, i) => { outcomes[n] = second[i]; });
          } catch { /* the row's own rule below decides */ }
        }
        // Dead tokens forgotten 25 at a time: the filter travels in the address, and a few hundred tokens of 160
        // characters passed the URL limit, so none was ever deleted (audit 06 H-06).
        const gone = tokens.filter((_, n) => outcomes[n] === "gone").map((t) => t.token);
        // Batches by the address's length, not a count (Gemini 279 #142: a token may be 4096 characters, and 25 of them
        // passed the URL limit), and a batch refused is logged and the others still go.
        for (const batch of byLength(gone, 6_000)) {
          const { error } = await supabase.from("push_tokens").delete().in("token", batch);
          if (error) logFailure("push-send", "token_delete", error.code ?? null);
        }
        const ok = outcomes.filter((o) => o === "ok").length;
        const retry = outcomes.filter((o) => o === "retry").length;
        // A row that reached no phone and only met a busy or unreachable FCM is tried again, a broadcast too (audit 13
        // EF-02: a broadcast lost to a short outage was marked sent): nobody got it, so nobody gets it twice. A broadcast that
        // reached some phones is marked sent: the others are not worth a second push to those.
        if (ok === 0 && retry > 0) {
        // Why, on the row (audit 13 §8.2): its next attempt waits longer each time (push_claim).
        await supabase.from("push_queue").update({ last_error: "fcm_unavailable" }).eq("id", item.id);
        return 0;
      }
        const { error: markError } = await supabase.from("push_queue").update({ sent_at: new Date().toISOString(), result: `ok=${ok}/${tokens.length}` }).eq("id", item.id);
        // Not marked: its claim ends and it is sent again; said in the function's log (audit 13 EF-13).
        if (markError) logFailure("push-send", "mark", markError.code ?? null);
        return ok;
      })().catch(() => 0));
      sent += results.reduce((a, r) => a + r, 0);
    }
    return jsonResp({ sent }, 200);
  };
  // deno-lint-ignore no-explicit-any
  const runtime = (globalThis as any).EdgeRuntime;
  if (runtime?.waitUntil) {
    runtime.waitUntil(work().catch(() => undefined));
    return jsonResp({ accepted: true }, 202);
  }
  return await work();
});

/** [items] in batches whose joined length stays under [limit] characters (one item longer than it goes alone). */
export function byLength(items: string[], limit: number): string[][] {
  const out: string[][] = [];
  let batch: string[] = [];
  let size = 0;
  for (const item of items) {
    if (batch.length > 0 && size + item.length + 1 > limit) { out.push(batch); batch = []; size = 0; }
    batch.push(item);
    size += item.length + 1;
  }
  if (batch.length > 0) out.push(batch);
  return out;
}
