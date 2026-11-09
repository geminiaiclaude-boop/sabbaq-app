// engine-autoheal: writes a screen profile (docs/REMOTE_ENGINE_V5.md) for a ride-app version that broke accepting or
// reading, from that screen's field samples, with Claude. Called by the database (private.autoheal_kick, migration
// 0058) every time its 30-minute job finds such a version. Deployed with verify_jwt off, so it answers only a request
// carrying the database's own secret header (x-sabbaq-autoheal, generated inside the database, never typed by anyone).
// The answer is checked by the same rules as the phones (autoheal_submit) and published in shadow only.
// Secret ANTHROPIC_API_KEY: the Anthropic API key; without it the function records "no_key" and stops.
import Anthropic from "npm:@anthropic-ai/sdk";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false },
});

const MODEL = "claude-opus-5-5";

const SYSTEM = `You write one screen profile for Sabbaq, an Android app that reads ride offers from a ride app's screen
through Android accessibility and taps the accept button for the driver. A ride app just shipped a version whose offer
screen Sabbaq no longer handles. You get redacted samples of that version's screens: one line per node,
"depth | class | view id | clickable | [left,top,right,bottom] | text". Addresses and names are masked as runs of one
letter; numbers, currency marks and known words are kept. Screen height is about 2400 unless the bounds say otherwise.

Answer with one JSON object only, no prose, no code fence. It is a screen profile with these keys (all optional
except "when" and "accept"; never "id", "app", "mode" or "versions", which Sabbaq sets):
- "kind": "offer" (default), "trip" or "not_offer".
- "when": 1-8 selectors that are ALL on every offer screen and on no other screen (the offer card's markers).
- "unless": selectors that must NOT be on screen (to tell the offer from a trip or a dialog).
- "accept": {"find": [selectors, first match wins], "climb": 0-6 (parents to climb to a clickable control),
  "max_share": 0.05-1.0 (tallest control allowed, as a share of screen height; a taller clickable parent is a whole
  card that only opens the app, never the button), "point": "target" or "label" (where the tap lands)}.
- "price", "minutes", "rating": {"find": [selectors], "take": "number" or "currency_number", "range": [min, max],
  "pick": "first" or "last"}. A fare written inside the accept button is {"in": "accept"}.
- "destination", "pickup", "addresses": {"find": [selectors], "take": "text", "pick": "first" or "last"}.
- "payment": {"cash": [selectors], "card": [selectors]}; "wait_save": [selectors].
- "confirm": selectors all present once the offer was accepted (the trip screen); "still_offer": selectors that mean
  the offer is still showing after a tap.
- "after_accept": up to 3 {"find": [selectors], "within_ms": 100-5000} taps after the accept tap, only if the
  samples show a second confirmation dialog.

A selector is an object whose conditions must all hold: "id" (view id after ":id/", letters/digits/_), "text"
(equals), "starts" (starts with), "contains", "cls" (end of the class name, e.g. "Button"), "clickable" (true/false),
"region" ([from, to] fraction of screen height of the node's centre), "in": "accept". Texts compare without case,
with Latin digits, at most 40 characters. No regular expressions exist. Prefer stable markers: view ids when present,
button words, currency marks. Never use a masked text. Choose "climb" and "max_share" so the tap lands on the accept
button itself, not on a large clickable card around it.`;

function compact(nodes: Array<Record<string, unknown>>): string {
  return nodes.slice(0, 220).map((n) => {
    const b = Array.isArray(n.b) ? `[${(n.b as number[]).join(",")}]` : "";
    const t = typeof n.t === "string" ? (n.t as string).slice(0, 60) : "";
    return `${n.d ?? 0} | ${n.c ?? ""} | ${n.v ?? ""} | ${n.k ? "clickable" : ""} | ${b} | ${t}`;
  }).join("\n");
}

function firstJsonObject(text: string): Record<string, unknown> | null {
  const start = text.indexOf("{");
  const end = text.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  try {
    const parsed = JSON.parse(text.slice(start, end + 1));
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

Deno.serve(async (req: Request) => {
  const given = req.headers.get("x-sabbaq-autoheal") ?? "";
  const { data: authorized } = given ? await supabase.rpc("autoheal_authorized", { p_secret: given }) : { data: false };
  if (authorized !== true) return new Response(JSON.stringify({ error: "unauthorized" }), { status: 401 });
  const { provider, version } = await req.json().catch(() => ({}));
  if (typeof provider !== "string" || typeof version !== "string") return new Response(JSON.stringify({ error: "bad_request" }), { status: 400 });
  const note = (stage: string, detail?: string) =>
    supabase.rpc("autoheal_note", { p_secret: given, p_provider: provider, p_version: version, p_stage: stage, p_detail: detail ?? null });

  const apiKey = Deno.env.get("ANTHROPIC_API_KEY");
  if (!apiKey) { await note("no_key"); return new Response(JSON.stringify({ ok: false, reason: "no_key" })); }

  // The broken version's screens, newest first, and a few offers the previous versions read well, for contrast.
  const { data: broken } = await supabase.from("screen_samples").select("reason, nodes")
    .eq("provider", provider).eq("target_app_version", version).order("received_at", { ascending: false }).limit(10);
  if (!broken || broken.length === 0) { await note("no_samples"); return new Response(JSON.stringify({ ok: false, reason: "no_samples" })); }
  const { data: good } = await supabase.from("screen_samples").select("reason, nodes, target_app_version")
    .eq("provider", provider).neq("target_app_version", version).like("reason", "check_%")
    .order("received_at", { ascending: false }).limit(3);

  const parts = [
    `Ride app: ${provider}. Broken version: ${version}.`,
    ...broken.map((s, i) => `Sample ${i + 1} of version ${version} (why it was sent: ${s.reason}):\n${compact(s.nodes ?? [])}`),
    ...(good ?? []).map((s, i) => `For contrast, an offer an older version (${s.target_app_version}) read fine (${s.reason}):\n${compact(s.nodes ?? [])}`),
    "Write the profile for version " + version + ".",
  ];

  let profile: Record<string, unknown> | null = null;
  try {
    const client = new Anthropic({ apiKey });
    const response = await client.beta.messages.create({
      model: MODEL,
      max_tokens: 16000,
      betas: ["server-side-fallback-2026-07-01"],
      fallbacks: "default",
      output_config: { effort: "high" },
      system: SYSTEM,
      messages: [{ role: "user", content: parts.join("\n\n") }],
    } as never) as unknown as { stop_reason: string; content: Array<{ type: string; text?: string }> };
    if (response.stop_reason === "refusal") { await note("model_failed", "refusal"); return new Response(JSON.stringify({ ok: false, reason: "refusal" })); }
    const text = response.content.filter((b) => b.type === "text").map((b) => b.text ?? "").join("");
    profile = firstJsonObject(text);
    if (!profile) { await note("model_failed", "no_json"); return new Response(JSON.stringify({ ok: false, reason: "no_json" })); }
  } catch (e) {
    await note("model_failed", String(e).slice(0, 400));
    return new Response(JSON.stringify({ ok: false, reason: "model_error" }));
  }

  const { data: result, error } = await supabase.rpc("autoheal_submit",
    { p_secret: given, p_provider: provider, p_version: version, p_profile: profile, p_model: MODEL });
  return new Response(JSON.stringify(error ? { ok: false, reason: error.message } : result));
});
