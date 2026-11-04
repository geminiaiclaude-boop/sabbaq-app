// push-send: sends the queued wake-ups (public.push_queue, migration 0026) as data-only FCM pushes.
// Called by the database (pg_net) right after a message or an account change is queued. Deployed
// with verify_jwt off, so it answers only a request carrying the database's own secret header
// (x-sabbaq-push, generated inside the database by migration 0035 and never typed by anyone).
// Secret FCM_SERVICE_ACCOUNT: the Firebase service account JSON (project kassab-387401).
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

function base64url(data: ArrayBuffer | string): string {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : new Uint8Array(data);
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function accessToken(sa: { client_email: string; private_key: string; token_uri?: string }): Promise<string> {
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
  });
  const json = await res.json();
  if (!json.access_token) throw new Error("token_failed");
  return json.access_token;
}

Deno.serve(async (req: Request) => {
  const given = req.headers.get("x-sabbaq-push") ?? "";
  const { data: authorized } = given ? await supabase.rpc("push_send_authorized", { p_secret: given }) : { data: false };
  if (authorized !== true) return new Response(JSON.stringify({ error: "unauthorized" }), { status: 401 });
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
  if (!raw) return new Response(JSON.stringify({ sent: 0, reason: "no_service_account" }), { status: 200 });
  const sa = JSON.parse(raw);
  const started = Date.now();
  let token: string | null = null;
  let sent = 0;
  // A message to a group of drivers (0030) queues one row per driver and wakes this function once:
  // it keeps taking batches until the queue is empty, inside a time budget; the minute job sends the rest.
  while (Date.now() - started < 100_000) {
    const { data: queue } = await supabase.from("push_queue").select("id, driver_id, reason")
      .is("sent_at", null).gte("created_at", new Date(Date.now() - 3600_000).toISOString()).order("id").limit(50);
    if (!queue || queue.length === 0) break;
    token ??= await accessToken(sa);
    const results = await Promise.all(queue.map(async (item) => {
      let q = supabase.from("push_tokens").select("token").limit(2000);
      if (item.driver_id) q = q.eq("driver_id", item.driver_id);
      const { data: tokens } = await q;
      let ok = 0;
      for (const t of tokens ?? []) {
        const res = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
          method: "POST",
          headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
          body: JSON.stringify({ message: { token: t.token, data: { type: "sync", reason: item.reason }, android: { priority: "high" } } }),
        });
        if (res.ok) ok++;
        else if (res.status === 404 || res.status === 400) {
          // An uninstalled app or a stale token: forget it.
          await supabase.from("push_tokens").delete().eq("token", t.token);
        }
      }
      await supabase.from("push_queue").update({ sent_at: new Date().toISOString(), result: `ok=${ok}/${(tokens ?? []).length}` }).eq("id", item.id);
      return ok;
    }));
    sent += results.reduce((a, b) => a + b, 0);
  }
  return new Response(JSON.stringify({ sent }), { status: 200 });
});
