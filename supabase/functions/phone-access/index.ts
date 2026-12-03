// phone-access: sign in with a phone number and a password, no SMS code (migration 0060, owner 2026-11-09).
// The password's bcrypt hash lives in private.phone_accounts, never in Supabase Auth; a forgotten one is reset with the
// administration's six-digit code. public.phone_access_decide answers with one word; this function only
// creates the account (a synthetic e-mail, no password) and opens the session with a one-time magic-link hash the app
// exchanges at /auth/v1/verify. Deployed with verify_jwt off: the app calls it before it has a session.
// Body: {"action":"check"|"login"|"register","phone":"05…","password":"…","reset":"<6 digits>?","full_name":"…",
//        "device_id":"<Android id>?","fingerprint":"<64 hex>?"}
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

// A one-time sign-in hash is in some answers: never kept by a cache on the way (audit A8-01).
const json = jsonResp;

const ACTIONS = new Set(["check", "login", "register"]);

// One sender a day: Cloudflare's own header, else the last X-Forwarded-For hop (the first one is the caller's word).
async function sender(req: Request): Promise<string> {
  // Then the proxy's own x-real-ip (Gemini 279 #145), before the last X-Forwarded-For hop.
  const ip = req.headers.get("cf-connecting-ip") ?? req.headers.get("x-real-ip") ??
    (req.headers.get("x-forwarded-for") ?? "").split(",").map((s) => s.trim()).filter(Boolean).pop() ?? "";
  // No address: the database counts the phone instead (audit A8-01), never one shared «unknown».
  if (!ip) return "";
  // No day in the key (audit 13 EF-15: a new key at 00:00 UTC opened a second hour of tries); the database keys it again
  // with its own salt, so no stored value names the address.
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(`sender:${ip}`));
  return [...new Uint8Array(digest)].slice(0, 16).map((b) => b.toString(16).padStart(2, "0")).join("");
}

// The body read up to [limit] bytes (audit 13 EF-11): the bytes actually read, a chunked body or a false
// Content-Length included; null past the limit.
async function cappedText(req: Request, limit: number): Promise<string | null> {
  if (Number(req.headers.get("content-length") ?? "0") > limit) return null;
  const reader = req.body?.getReader();
  if (!reader) return "";
  const parts: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.byteLength;
    if (size > limit) { await reader.cancel().catch(() => undefined); return null; }
    parts.push(value);
  }
  const all = new Uint8Array(size);
  let at = 0;
  for (const p of parts) { all.set(p, at); at += p.byteLength; }
  return new TextDecoder().decode(all);
}

async function session(email: string) {
  const { data, error } = await supabase.auth.admin.generateLink({ type: "magiclink", email });
  // Said in the function's log (Gemini 279 #149): a driver who cannot sign in is the case to find.
  if (error || !data?.properties?.hashed_token) { logFailure("phone-access", "session", error?.code ?? error?.status ?? null); return json({ error: "session_failed" }, 500); }
  return json({ ok: true, token_hash: data.properties.hashed_token });
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return json({ error: "method" }, 405);
  // A sign-in body is a few hundred bytes (audit 13 EF-11).
  const text = await cappedText(req, 8_192);
  if (text === null) return json({ error: "too_large" }, 413);
  const body = (() => { try { return JSON.parse(text); } catch { return null; } })();
  const action = typeof body?.action === "string" ? body.action : "";
  const phone = typeof body?.phone === "string" ? body.phone.slice(0, 32) : "";
  const device = typeof body?.device_id === "string" ? body.device_id.slice(0, 64) : "";
  const fingerprint = typeof body?.fingerprint === "string" ? body.fingerprint.slice(0, 64) : null;
  // Not cut: a cut password would be checked as another one. The decision refuses one past the server's 72 bytes.
  const password = typeof body?.password === "string" && body.password.length <= 200 ? body.password : null;
  // Gemini 279 #144: what is no request of the app never reaches the database with the service key (an unknown action, a
  // number too short to be one). #147: a control character in a password (a NUL made Postgres fail with 22P05, a 500)
  // is refused with the app's own words for a password it cannot take.
  if (!ACTIONS.has(action) || phone.replace(/\D/g, "").length < 8) return json({ error: "bad_request" }, 400);
  // deno-lint-ignore no-control-regex -- control characters are what this pattern refuses
  if (password !== null && /[\u0000-\u001F\u007F]/.test(password)) return json({ error: "weak_password" }, 400);
  // A code in Arabic-Indic or Persian digits is the same code; a malformed one is a wrong code, never «no code» (audit 13
  // EF-06: it became a password sign-in that compared the new password with the forgotten one).
  const rawReset = typeof body?.reset === "string" ? body.reset.trim() : "";
  const reset = rawReset === "" ? null : rawReset.replace(/[٠-٩]/g, (c: string) => String(c.charCodeAt(0) - 0x0660))
    .replace(/[۰-۹]/g, (c: string) => String(c.charCodeAt(0) - 0x06F0)).replace(/\s+/g, "");
  if (reset !== null && !/^[0-9]{6}$/.test(reset)) return json({ error: "wrong_reset" }, 401);
  // Gemini 279 #91: bcrypt reads 72 bytes, and 40 Arabic letters are 80: refused by bytes, with the app's own words for it.
  // Only a password being set (a sign-up, a reset), as the database's own rule (phone_password_ok): an account that set a
  // longer one before signs in with it, as bcrypt hashed it then.
  if (password !== null && (action === "register" || reset !== null) && new TextEncoder().encode(password).length > 72) {
    return json({ error: "weak_password" }, 400);
  }
  // No control or invisible characters in a name the administration reads (audit 13 EF-17).
  // deno-lint-ignore no-control-regex -- control characters are what this pattern removes
  const fullName = typeof body?.full_name === "string"
    ? body.full_name.replace(/[\u0000-\u001F\u007F-\u009F\u200B-\u200F\u202A-\u202E\u2060-\u2069\uFEFF]/g, "").replace(/\s+/g, " ").trim().slice(0, 80) : "";
  // Before the decision: a nameless sign-up spent one of the number's hourly tries (audit A8-05).
  if (action === "register" && fullName.length < 2) return json({ error: "name_required" }, 400);

  const { data: decided, error } = await supabase.rpc("phone_access_decide", {
    p_phone: phone, p_device: device, p_fingerprint: fingerprint, p_password: password, p_reset: reset, p_action: action,
    p_sender: await sender(req),
  });
  if (error || !decided) { logFailure("phone-access", "decide", error?.code ?? null); return json({ error: "server" }, 500); }
  const decision = decided.decision as string;

  if (decision === "check") return json({ ok: true, registered: decided.registered === true });
  if (decision === "login") return await session(decided.email);
  if (decision === "register") {
    const digits = String(decided.phone).replace(/[^0-9]/g, "");
    const email = `phone-${digits}@users.sabbaq.invalid`;
    const create = () => supabase.auth.admin.createUser({
      email, email_confirm: true, user_metadata: { full_name: fullName, sign_in: "phone_password" },
    });
    let { data: created, error: createError } = await create();
    // The address exists but no number is behind it (the decision said «register»): a public sign-up took it first.
    // It never signed in (unconfirmed, no password): remove it and create the real account (0063).
    if ((createError as { code?: string } | null)?.code === "email_exists") {
      const { data: squatter } = await supabase.rpc("phone_access_squatter", { p_email: email });
      if (squatter) {
        const { error: squatError } = await supabase.auth.admin.deleteUser(squatter as string);
        if (squatError) { logFailure("phone-access", "squatter_delete"); return json({ error: "server" }, 500); }
        ({ data: created, error: createError } = await create());
      }
    }
    if (createError || !created?.user) {
      // Supabase Auth's own code goes to the function's log, not to the caller (audit 13 EF-24).
      const code = (createError as { code?: string } | null)?.code ?? "unknown";
      if (code !== "email_exists") logFailure("phone-access", "create_user", code);
      return code === "email_exists" ? json({ error: "taken" }, 409) : json({ error: "server" }, 500);
    }
    const { data: bound, error: bindError } = await supabase.rpc("phone_access_bind", {
      p_phone: decided.phone, p_user: created.user.id, p_device: device, p_fingerprint: fingerprint, p_password: password, p_full_name: fullName,
    });
    if (bindError || bound?.ok !== true) {
      // The new user is removed (once more if the first try failed) so the number is free to register again at once.
      const { error: undoError } = await supabase.auth.admin.deleteUser(created.user.id);
      if (undoError) await supabase.auth.admin.deleteUser(created.user.id);
      // A failed call is the server's fault, never «this number is registered» (audit A8-05).
      // A block found at the binding is answered as a taken number, as at the decision (no word that a number is blocked).
      return bindError ? json({ error: "server" }, 500) : json({ error: "taken" }, 409);
    }
    return await session(email);
  }
  const status = decision === "limited" ? 429 : decision === "taken" ? 409
    : decision === "wrong_password" || decision === "wrong_reset" ? 401 : decision === "not_registered" ? 404
    : decision === "blocked" ? 403 : 400;
  return json({ error: decision }, status);
});
