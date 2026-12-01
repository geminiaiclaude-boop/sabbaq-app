// verify-integrity: records Google Play Integrity's verdict on a driver's phone (migration 0179; Gemini 279 #38).
// The phone asks public.integrity_nonce() for a one-time nonce, gets Google's token for it (classic request with the
// Cloud project number: Sabbaq is an APK outside Google Play) and posts it here with its own session. This function
// decodes the token with Google (playintegrity.googleapis.com, the Firebase service account of the same project,
// secret FCM_SERVICE_ACCOUNT) and hands the verdict to public.integrity_record, which checks the nonce is this
// driver's, unused and fresh. A signal for the administration only: nothing here refuses a driver.
// Deployed with verify_jwt on: the gateway checks the session; the account is read from it here.
// Body: {"token":"<Google's integrity token>"}. Answers {"result":"ok"|"<problem>"} or {"error":"<code>"}.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const PACKAGE = "app.sabbaq.driver";
const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

function base64url(input: string | Uint8Array): string {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

type ServiceAccount = { client_email: string; private_key: string; token_uri?: string };
let cachedToken: { value: string; until: number } | null = null;

async function accessToken(sa: ServiceAccount): Promise<string> {
  if (cachedToken && cachedToken.until > Date.now()) return cachedToken.value;
  const now = Math.floor(Date.now() / 1000);
  const header = base64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = base64url(JSON.stringify({
    iss: sa.client_email, scope: "https://www.googleapis.com/auth/playintegrity",
    aud: sa.token_uri ?? "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600,
  }));
  const pem = sa.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(`${header}.${claim}`)));
  const res = await fetch(sa.token_uri ?? "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${header}.${claim}.${base64url(sig)}`,
    signal: AbortSignal.timeout(8_000),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || typeof json.access_token !== "string") {
    logFailure("verify-integrity", "oauth", res.status);
    throw new Error("token_failed");
  }
  const life = Number(json.expires_in) > 0 ? Number(json.expires_in) : 3600;
  cachedToken = { value: json.access_token, until: Date.now() + (life > 600 ? life - 300 : life * 0.9) * 1000 };
  return json.access_token;
}

// The fields this function reads from Google's answer; anything else is left out.
export function verdictOf(payload: Record<string, any>) {
  const request = payload?.requestDetails ?? {};
  const device = Array.isArray(payload?.deviceIntegrity?.deviceRecognitionVerdict)
    ? payload.deviceIntegrity.deviceRecognitionVerdict.filter((v: unknown) => typeof v === "string" && /^[A-Z_]{1,40}$/.test(v)).slice(0, 8)
    : [];
  const word = (v: unknown) => (typeof v === "string" && /^[A-Z_]{1,40}$/.test(v) ? v : null);
  return {
    nonce: typeof request.nonce === "string" ? request.nonce : "",
    packageOk: request.requestPackageName === PACKAGE,
    device,
    app: word(payload?.appIntegrity?.appRecognitionVerdict),
    account: word(payload?.accountDetails?.appLicensingVerdict),
  };
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return jsonResp({ error: "method" }, 405);
  const jwt = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const { data: user, error: userError } = await supabase.auth.getUser(jwt);
  if (userError || !user?.user?.id) return jsonResp({ error: "session" }, 401);
  if (Number(req.headers.get("content-length") ?? "0") > 16_384) return jsonResp({ error: "too_large" }, 413);
  const body = await req.json().catch(() => null);
  const token = typeof body?.token === "string" ? body.token : "";
  if (!/^[A-Za-z0-9._-]{20,12000}$/.test(token)) return jsonResp({ error: "token" }, 400);
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
  if (!raw) return jsonResp({ error: "not_configured" }, 503);
  let decoded: Record<string, any>;
  try {
    const access = await accessToken(JSON.parse(raw));
    const res = await fetch(`https://playintegrity.googleapis.com/v1/${PACKAGE}:decodeIntegrityToken`, {
      method: "POST",
      headers: { "Authorization": `Bearer ${access}`, "Content-Type": "application/json" },
      body: JSON.stringify({ integrity_token: token }),
      signal: AbortSignal.timeout(10_000),
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || !json?.tokenPayloadExternal) {
      logFailure("verify-integrity", "decode", res.status);
      return jsonResp({ error: "decode" }, 502);
    }
    decoded = json.tokenPayloadExternal;
  } catch (_) {
    logFailure("verify-integrity", "google");
    return jsonResp({ error: "google" }, 502);
  }
  const v = verdictOf(decoded);
  const { data, error } = await supabase.rpc("integrity_record", {
    p_driver: user.user.id, p_nonce: v.nonce, p_device: v.device, p_app: v.app, p_account: v.account, p_package_ok: v.packageOk,
  });
  if (error) {
    logFailure("verify-integrity", "record", error.code);
    return jsonResp({ error: "record" }, 500);
  }
  return jsonResp({ result: data });
});
