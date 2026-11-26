// engine-autoheal (audit 06 M-04/M-10): the checks come before anything is noted or read, and a person's taps never
// come from the model.
import { assert, fake, load, post } from "./fakes.ts";

Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const handler = await load("../engine-autoheal/index.ts");
const secret = { "x-sabbaq-autoheal": "s" };
const realFetch = globalThis.fetch;

// An engine package as the active policy names it: its bytes, their digest, and a gate answering [answer].
async function packageWith(answer: Record<string, unknown>, digestOf?: string) {
  const js = `globalThis.sabbaq_engine = {app:{sabbaq:{core:{engine:{remote:{engineProfileGate:(s,p,a,n)=>{globalThis.__gateArgs=[s,p,a];return ${JSON.stringify(JSON.stringify(answer))};}}}}}}};`;
  const bytes = new TextEncoder().encode(js);
  const hex = [...new Uint8Array(await crypto.subtle.digest("SHA-256", bytes))].map((b) => b.toString(16).padStart(2, "0")).join("");
  fake.tables.engine_policies = [{ status: "active", body: { schema: 12, code: { url: "https://store.test/engine.js", sha256: digestOf ?? hex } } }];
  globalThis.fetch = () => Promise.resolve(new Response(bytes));
}

function rpcs(answers: Record<string, unknown>) {
  fake.rpc = (name) => name in answers ? { data: answers[name], error: null } : { data: null, error: null };
}

Deno.test("a GET is refused", async () => {
  fake.reset();
  assert((await handler(new Request("http://edge.test/"))).status === 405, "405");
});

Deno.test("no secret: 401 and nothing asked", async () => {
  fake.reset();
  assert((await handler(post({ provider: "jeeny", version: "24.1.0" }))).status === 401, "401");
  assert(fake.log.length === 0, "no rpc");
});

Deno.test("a database that did not answer is 503", async () => {
  fake.reset();
  fake.rpc = () => ({ data: null, error: { message: "relation x does not exist" } });
  const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
  assert(res.status === 503, "503");
  assert(!(await res.text()).includes("relation"), "never the database's words");
});

Deno.test("a wrong target is 400 before anything is noted or read", async () => {
  for (const body of [{ provider: "uber", version: "1.0" }, { provider: "jeeny", version: "1.0; drop" }, { provider: "jeeny" }]) {
    fake.reset();
    rpcs({ autoheal_authorized: true });
    assert((await handler(post(body, secret))).status === 400, "400 " + JSON.stringify(body));
    assert(fake.log.every((l) => l.name === "autoheal_authorized"), "only the secret was checked");
  }
});

Deno.test("no model key: noted and answered no_key", async () => {
  fake.reset();
  Deno.env.delete("ANTHROPIC_API_KEY");
  rpcs({ autoheal_authorized: true });
  const res = await handler(post({ provider: "bolt", version: "6.2" }, secret));
  assert((await res.json()).reason === "no_key", "no_key");
  assert(fake.log.some((l) => l.name === "autoheal_note" && (l.args as Record<string, unknown>).p_stage === "no_key"), "noted");
});

Deno.test("the model's after_accept is dropped before the profile is submitted", async () => {
  fake.reset();
  await packageWith({ passes: true, applied: 1, harms: [] });
  Deno.env.set("ANTHROPIC_API_KEY", "k");
  rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "no_accept", nodes: [{ i: 0, p: -1, t: "قبول" }] }], autoheal_submit: { ok: true, version: 12 } });
  fake.model = () => ({ stop_reason: "end_turn", content: [{ type: "text", text: 'Here: {"id":"p1","accept":{"text":"قبول"},"after_accept":[{"tap":"x"}]}' }] });
  const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
  assert((await res.json()).ok === true, "submitted");
  const submit = fake.log.find((l) => l.name === "autoheal_submit")!.args as Record<string, Record<string, unknown>>;
  assert(submit.p_profile.id === "p1" && !("after_accept" in submit.p_profile), "after_accept dropped");
  // deno-lint-ignore no-explicit-any
  const args = (globalThis as any).__gateArgs as string[];
  assert(JSON.parse(args[0])[0].target_app_version === "24.1.0" && JSON.parse(args[1]).id === "p1", "the gate read the samples and the profile");
  globalThis.fetch = realFetch;
});

for (const [what, setup, reason] of [
  ["no engine package: nothing is submitted", async () => { fake.tables.engine_policies = [{ status: "active", body: { schema: 12 } }]; }, "no_gate"],
  ["a package whose bytes are not the named digest is never run", async () => { await packageWith({ passes: true, applied: 1 }, "0".repeat(64)); }, "gate_digest"],
  ["a profile the gate finds harmful is not submitted", async () => { await packageWith({ passes: false, applied: 1, harms: ["neg_jeeny_chat:negative_made_offer"] }); }, "replay_harm"],
] as Array<[string, () => Promise<void>, string]>) {
  Deno.test(what, async () => {
    fake.reset();
    Deno.env.set("ANTHROPIC_API_KEY", "k");
    rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "no_accept", nodes: [] }], autoheal_submit: { ok: true } });
    fake.model = () => ({ stop_reason: "end_turn", content: [{ type: "text", text: '{"id":"p1","accept":{"find":[{"starts":"x"}]}}' }] });
    await setup();
    try {
      const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
      assert((await res.json()).reason === reason, reason);
      assert(!fake.log.some((l) => l.name === "autoheal_submit"), "not submitted");
      assert(fake.log.some((l) => l.name === "autoheal_note" && (l.args as Record<string, unknown>).p_stage === "replay_failed"), "noted");
    } finally { globalThis.fetch = realFetch; }
  });
}

Deno.test("a refusal is noted and nothing is submitted", async () => {
  fake.reset();
  Deno.env.set("ANTHROPIC_API_KEY", "k");
  rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "no_accept", nodes: [] }] });
  fake.model = () => ({ stop_reason: "refusal", content: [] });
  const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
  assert((await res.json()).reason === "refusal", "refusal");
  assert(!fake.log.some((l) => l.name === "autoheal_submit"), "not submitted");
});
