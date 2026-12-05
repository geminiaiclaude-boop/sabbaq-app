// release-upload (owner 2026-12-01): writes one release APK into the public «releases» bucket, so a release needs neither
// the dashboard nor the service key (docs/RELEASE_RUNBOOK.md §5). The token is known to the server by its digest only
// (0173). Only a new «sabbaq-<versionName>.apk» is written, never over an existing one, and the server says its SHA-256.
// Deployed with verify_jwt off: the token is its only key.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

const PATH = /^sabbaq-[0-9]+\.[0-9]+\.[0-9]+-[0-9]{8}\.[0-9]{4}\.apk$/;
const MAX_BYTES = 60 * 1024 * 1024;

async function hex(data: Uint8Array | string): Promise<string> {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  return Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes))).map((b) => b.toString(16).padStart(2, "0")).join("");
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return jsonResp({ error: "method" }, 405);
  const given = req.headers.get("x-upload-token") ?? "";
  if (given.length < 32) return jsonResp({ error: "unauthorized" }, 401);
  const { data: allowed, error: authError } = await supabase.rpc("release_upload_authorized", { p_digest: await hex(given) });
  if (authError) return jsonResp({ error: "unavailable" }, 503);
  if (allowed !== true) return jsonResp({ error: "unauthorized" }, 401);
  const path = req.headers.get("x-path") ?? "";
  if (!PATH.test(path)) return jsonResp({ error: "bad_path" }, 400);
  const body = new Uint8Array(await req.arrayBuffer());
  if (body.length === 0 || body.length > MAX_BYTES) return jsonResp({ error: "bad_size" }, 400);
  const { error } = await supabase.storage.from("releases").upload(path, body, {
    upsert: false, contentType: "application/vnd.android.package-archive", cacheControl: "31536000",
  });
  if (error) { logFailure("release-upload", "upload", (error as { statusCode?: string }).statusCode ?? null); return jsonResp({ error: "upload_failed" }, 502); }
  return jsonResp({ ok: true, path, bytes: body.length, sha256: await hex(body) }, 200);
});
