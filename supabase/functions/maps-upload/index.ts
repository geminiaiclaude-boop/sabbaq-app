// maps-upload (owner 2026-12-01): writes one city-map file into the public «maps» bucket for the build scripts
// (scripts/maps/*.py --upload with SABBAQ_MAPS_UPLOAD_TOKEN), so a refresh needs neither the dashboard nor the service
// key. The token is known to the server by its digest only (0166). Only a country's map files are written: its packs,
// manifest, street names and district outlines; nothing else in the bucket and no other bucket. Deployed with
// verify_jwt off: the token is its only key.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

const PATH = /^(sa|jo)\/(?:[a-z0-9_-]{1,40}-[0-9]{8}\.pmtiles|manifest\.json|(?:names|districts)\/[a-z0-9_-]{1,40}\.json)$/;
const MAX_BYTES = 50 * 1024 * 1024;

async function hex(data: Uint8Array | string): Promise<string> {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  return Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes))).map((b) => b.toString(16).padStart(2, "0")).join("");
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return jsonResp({ error: "method" }, 405);
  const given = req.headers.get("x-upload-token") ?? "";
  if (given.length < 32) return jsonResp({ error: "unauthorized" }, 401);
  const { data: allowed, error: authError } = await supabase.rpc("maps_upload_authorized", { p_digest: await hex(given) });
  if (authError) return jsonResp({ error: "unavailable" }, 503);
  if (allowed !== true) return jsonResp({ error: "unauthorized" }, 401);
  const path = req.headers.get("x-path") ?? "";
  if (!PATH.test(path)) return jsonResp({ error: "bad_path" }, 400);
  const body = new Uint8Array(await req.arrayBuffer());
  if (body.length === 0 || body.length > MAX_BYTES) return jsonResp({ error: "bad_size" }, 400);
  const json = path.endsWith(".json");
  // Packs never change under their dated name; the manifest is read again within minutes; names and districts daily.
  const cacheControl = path.endsWith("manifest.json") ? "300" : json ? "86400" : "31536000";
  const { error } = await supabase.storage.from("maps").upload(path, body, {
    upsert: true, contentType: json ? "application/json" : "application/octet-stream", cacheControl,
  });
  if (error) { logFailure("maps-upload", "upload", (error as { statusCode?: string }).statusCode ?? null); return jsonResp({ error: "upload_failed" }, 502); }
  return jsonResp({ ok: true, path, bytes: body.length, sha256: await hex(body) }, 200);
});
