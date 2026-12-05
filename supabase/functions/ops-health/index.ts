// ops-health (audit 13 §8.8): the server's health checked from outside it, so a stopped database, a failing cron or a
// push-send that does not answer is told even when the administration's inbox cannot be reached. Called by an outside
// scheduler whose token the server knows by its digest (0164; an OPS_HEALTH_TOKEN secret also works); when
// OPS_ALERT_WEBHOOK is set, an unhealthy answer is posted there too (one short JSON message, no personal data). Deployed
// with verify_jwt off: the token is its only key.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

async function sameSecret(a: string, b: string): Promise<boolean> {
  const digest = async (s: string) => new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
  const [x, y] = await Promise.all([digest(a), digest(b)]);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

type Health = { db_bytes?: number; db_limit_bytes?: number; cron_failed_1h?: number; push_stuck?: number; functions_errors_1h?: number };

// What is wrong, in a few words each; empty when all is well. The bounds are the server card's own (ServerHealth).
export function problems(h: Health): string[] {
  const out: string[] = [];
  if ((h.db_bytes ?? 0) > 0.9 * (h.db_limit_bytes ?? Infinity)) out.push("database over 90% of its space");
  if ((h.cron_failed_1h ?? 0) > 0) out.push(`${h.cron_failed_1h} scheduled job runs failed in the last hour`);
  if ((h.push_stuck ?? 0) > 10) out.push(`${h.push_stuck} pushes stuck`);
  if ((h.functions_errors_1h ?? 0) >= 3) out.push(`${h.functions_errors_1h} failed calls to the server functions in the last hour`);
  return out;
}

Deno.serve(async (req: Request) => {
  const token = Deno.env.get("OPS_HEALTH_TOKEN") ?? "";
  const given = req.headers.get("x-ops-token") ?? "";
  if (given.length < 32) return jsonResp({ error: "unauthorized" }, 401);
  // The token's digest kept by the server (0164); a secret set in the function's settings still works.
  let allowed = token.length >= 32 && await sameSecret(given, token);
  if (!allowed) {
    const hex = Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(given))))
      .map((b) => b.toString(16).padStart(2, "0")).join("");
    const { data, error } = await supabase.rpc("ops_health_authorized", { p_digest: hex });
    // A database that does not answer cannot vouch for the caller: unavailable, with nothing said to an unknown caller;
    // the checker counts any answer but 200 as a problem.
    if (error) return jsonResp({ error: "unavailable" }, 503);
    allowed = data === true;
  }
  if (!allowed) return jsonResp({ error: "unauthorized" }, 401);
  const { data, error } = await supabase.rpc("ops_health_probe");
  const found = error ? ["the database did not answer"] : problems((data ?? {}) as Health);
  const hook = Deno.env.get("OPS_ALERT_WEBHOOK");
  if (found.length > 0 && hook && /^https:\/\//.test(hook)) {
    try {
      await fetch(hook, { method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ text: "Sabbaq server: " + found.join("; ") }), signal: AbortSignal.timeout(8_000) });
    } catch { logFailure("ops-health", "webhook"); }
  }
  if (error) logFailure("ops-health", "probe", error.code ?? null);
  return jsonResp({ healthy: found.length === 0, problems: found }, found.length === 0 ? 200 : 503);
});
