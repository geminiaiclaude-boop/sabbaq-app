// storage-sweep (audit 15 §8.6, 0138): every day the server deletes the support and receipt files no message or request
// names any more, a day after their upload. It was the owner's panel alone that did it, on opening; a panel left closed
// for weeks kept every orphan. Called by the database's daily job (private.storage_sweep_kick) with its push secret;
// deployed with verify_jwt off: the secret is its only key. The lists are the server's (public.storage_orphans).
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { jsonResp, logFailure } from "../_shared/http.ts";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

const BUCKETS = ["support", "receipts"] as const;
// Each name as the server listed it: the owner's folder and one uuid file, nothing a path could climb out of.
const NAME = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.(jpg|m4a)$/;

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") return jsonResp({ error: "method" }, 405);
  const given = req.headers.get("x-sabbaq-push") ?? "";
  if (!/^[0-9a-f]{64}$/.test(given)) return jsonResp({ error: "unauthorized" }, 401);
  const { data: authorized, error: authError } = await supabase.rpc("push_send_authorized", { p_secret: given });
  if (authError) return jsonResp({ error: "server" }, 503);
  if (authorized !== true) return jsonResp({ error: "unauthorized" }, 401);
  const deleted: Record<string, number> = {};
  for (const bucket of BUCKETS) {
    deleted[bucket] = 0;
    // A few pages a day at most: what is left is taken the next day.
    for (let round = 0; round < 5; round++) {
      const { data, error } = await supabase.rpc("storage_orphans", { p_secret: given, p_bucket: bucket, p_limit: 200 });
      if (error) { logFailure("storage-sweep", "list", error.code ?? null); break; }
      const names = ((data ?? []) as unknown[]).filter((n): n is string => typeof n === "string" && NAME.test(n));
      if (names.length === 0) break;
      const { error: removeError } = await supabase.storage.from(bucket).remove(names);
      if (removeError) { logFailure("storage-sweep", "remove", null); break; }
      deleted[bucket] += names.length;
      if (names.length < 200) break;
    }
  }
  return jsonResp({ deleted });
});
