// agent-apk: the current release with the agent's mark (0210, apk_block.ts). GET /agent-apk?a=<slug>. An active agent's
// link gets the APK with its slug in the signing block, streamed: the body untouched from storage, the rebuilt tail
// after it; one download a day per requester is counted for the agent by a hash that names no address. An unknown,
// suspended or revoked link, the layer off, or any failure sends the release as it is (a redirect): nobody is ever
// left without the app. Deployed with verify_jwt off: a browser asks it.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";
import { agentValue, blockLength, cdOffsetOf, findEocd, rebuildBlock, shiftEocd } from "./apk_block.ts";
import { logFailure } from "../_shared/http.ts";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;
const supabase = createClient(SUPABASE_URL, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, { auth: { persistSession: false } });
const RELEASES = `${SUPABASE_URL}/storage/v1/object/public/releases/`;

async function range(url: string, from: number, to?: number): Promise<Uint8Array> {
  const r = await fetch(url, { headers: { Range: `bytes=${from}-${to ?? ""}` } });
  if (r.status !== 206) throw new Error(`range_${r.status}`);
  return new Uint8Array(await r.arrayBuffer());
}

async function keyHash(req: Request): Promise<string> {
  const ip = req.headers.get("cf-connecting-ip") ?? req.headers.get("x-real-ip") ?? "";
  const day = new Date().toISOString().slice(0, 10);
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(`agent-dl:${day}:${ip}:${req.headers.get("user-agent") ?? ""}`));
  return [...new Uint8Array(d)].slice(0, 16).map((b) => b.toString(16).padStart(2, "0")).join("");
}

Deno.serve(async (req: Request) => {
  if (req.method !== "GET" && req.method !== "HEAD") return new Response(null, { status: 405 });
  const slug = (new URL(req.url).searchParams.get("a") ?? "").toLowerCase().trim();
  // The published release as admin_publish_app_update stores it: app_update_info answers signed-in drivers only
  // (not_authenticated for this service call), so the row itself is read.
  const { data: rows } = await supabase.from("app_config").select("value").eq("key", "app_update").limit(1);
  const release = (rows?.[0] as { value?: Record<string, unknown> } | undefined)?.value;
  const apkUrl = typeof release?.apk_url === "string" ? release.apk_url : "";
  const size = Number(release?.apk_size ?? 0);
  // Only the project's own releases bucket: never a URL from elsewhere.
  if (!apkUrl.startsWith(RELEASES) || !(size > 0)) return new Response("no release", { status: 503 });
  const plain = () => new Response(null, { status: 302, headers: { Location: apkUrl, "Cache-Control": "no-store" } });

  if (!/^[2-9a-hjkmnp-z]{8}$/.test(slug)) return plain();
  const { data: status } = await supabase.rpc("agent_link_status", { p_slug: slug });
  if (status?.active !== true) return plain();

  try {
    // The tail: EOCD (in the last 64 KiB), then everything from the signing block to the end.
    const last = await range(apkUrl, Math.max(0, size - 65_557));
    const eocdAt = findEocd(last);
    const cd = cdOffsetOf(last, eocdAt);
    const footer = await range(apkUrl, cd - 24, cd - 1);
    const len = blockLength(footer);
    const start = cd - len;
    const tail = await range(apkUrl, start);
    if (start + tail.byteLength !== size) throw new Error("size_mismatch");
    const block = rebuildBlock(tail.subarray(0, len), agentValue(slug));
    const eocdInTail = size - (last.byteLength - eocdAt) - start;
    const centralDir = tail.subarray(len, eocdInTail);
    const eocd = shiftEocd(tail.subarray(eocdInTail), block.byteLength - len);
    const total = start + block.byteLength + centralDir.byteLength + eocd.byteLength;

    if (req.method === "GET") {
      const counted = await supabase.rpc("agent_count_download", { p_slug: slug, p_key_hash: await keyHash(req) });
      if (counted.error) logFailure("agent-apk", "count", counted.error.code ?? null);
    }
    const name = String(release?.latest_name ?? "sabbaq").replace(/[^A-Za-z0-9._-]/g, "") || "sabbaq";
    const headers = {
      "Content-Type": "application/vnd.android.package-archive",
      "Content-Length": String(total),
      "Content-Disposition": `attachment; filename="sabbaq-${name}.apk"`,
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    };
    if (req.method === "HEAD") return new Response(null, { status: 200, headers });

    const body = await fetch(apkUrl, { headers: { Range: `bytes=0-${start - 1}` } });
    if (body.status !== 206 || !body.body) throw new Error(`body_${body.status}`);
    const reader = body.body.getReader();
    let sent = 0;
    const stream = new ReadableStream<Uint8Array>({
      async pull(controller) {
        const { done, value } = await reader.read();
        if (!done) {
          sent += value.byteLength;
          controller.enqueue(value);
          return;
        }
        if (sent !== start) { controller.error(new Error("short_body")); return; }
        controller.enqueue(block);
        controller.enqueue(centralDir);
        controller.enqueue(eocd);
        controller.close();
      },
      cancel() { reader.cancel().catch(() => undefined); },
    });
    return new Response(stream, { status: 200, headers });
  } catch (e) {
    logFailure("agent-apk", "mark", e instanceof Error ? e.message.slice(0, 40) : "unknown");
    return plain();
  }
});
