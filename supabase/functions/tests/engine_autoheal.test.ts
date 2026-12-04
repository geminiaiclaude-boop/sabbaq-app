// engine-autoheal (audit 06 M-04/M-10): the checks come before anything is noted or read, and a person's taps never
// come from the model.
import { assert, fake, load, post } from "./fakes.ts";

// The database's secret has its shape: 64 hex characters.
const SECRET = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const handler = await load("../engine-autoheal/index.ts");
const secret = { "x-sabbaq-autoheal": SECRET };
// The engine package deployed with the function, as publish_engine.py copies it: a gate that answers what the test
// sets (globalThis.__gateAnswer) and keeps what it was given (globalThis.__gateArgs).
const bundle = new URL("../engine-autoheal/engine_bundle.js", import.meta.url);
const deployed = await Deno.stat(bundle).then(() => true, () => false);
// A package built for deployment is put back as it was when the tests end: the stub never stays behind it (a stub left
// from one run passed for a deployed package in the next and turned the gate tests over).
const original = deployed ? await Deno.readFile(bundle) : null;
globalThis.addEventListener("unload", () => {
  if (original) Deno.writeFileSync(bundle, original);
  else { try { Deno.removeSync(bundle); } catch { /* none written */ } }
});
function packageWith(answer: Record<string, unknown>) {
  // deno-lint-ignore no-explicit-any
  (globalThis as any).__gateAnswer = answer;
  Deno.writeTextFileSync(bundle, "globalThis.sabbaq_engine = {app:{sabbaq:{core:{engine:{remote:{engineProfileGate:(s,p,a,n)=>" +
    "{globalThis.__gateArgs=[s,p,a,n];return JSON.stringify(globalThis.__gateAnswer);}}}}}}};");
}
function noPackage() { if (!deployed) Deno.removeSync(bundle); }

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

// A name of another shape is 400 here; a well-shaped name the server does not serve is the database's to refuse
// (private.ride_apps(), autoheal_note drops it: Gemini 279 #44).
Deno.test("a wrong target is 400 before anything is noted or read", async () => {
  for (const body of [{ provider: "Uber!", version: "1.0" }, { provider: "x".repeat(25), version: "1.0" }, { provider: "jeeny", version: "1.0; drop" }, { provider: "jeeny" }]) {
    fake.reset();
    rpcs({ autoheal_authorized: true });
    assert((await handler(post(body, secret))).status === 400, "400 " + JSON.stringify(body));
    assert(fake.log.every((l) => l.name === "autoheal_authorized"), "only the secret was checked");
  }
});

// The samples are read first (Gemini 279 #45: the deterministic draft needs no key); with no draft that passes, no key
// is still no_key.
Deno.test("no model key: noted and answered no_key", async () => {
  fake.reset();
  Deno.env.delete("ANTHROPIC_API_KEY");
  rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "miss_no_accept", nodes: [] }] });
  const res = await handler(post({ provider: "bolt", version: "6.2" }, secret));
  assert((await res.json()).reason === "no_key", "no_key");
  assert(fake.log.some((l) => l.name === "autoheal_note" && (l.args as Record<string, unknown>).p_stage === "no_key"), "noted");
});

Deno.test("the model's after_accept is dropped before the profile is submitted", async () => {
  fake.reset();
  packageWith({ passes: true, applied: 1, harms: [] });
  Deno.env.set("ANTHROPIC_API_KEY", "k");
  rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "no_accept", nodes: [{ i: 0, p: -1, t: "قبول" }] }], autoheal_submit: { ok: true, version: 12 } });
  fake.model = () => ({ stop_reason: "end_turn", content: [{ type: "text", text: 'An example {"a":1}, then the profile: {"id":"p1","when":[{"starts":"قبول"}],"accept":{"text":"قبول"},"after_accept":[{"tap":"x"}]}' }] });
  const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
  assert((await res.json()).ok === true, "submitted");
  const submit = fake.log.find((l) => l.name === "autoheal_submit")!.args as Record<string, Record<string, unknown>>;
  assert(submit.p_profile.id === "p1" && !("after_accept" in submit.p_profile), "after_accept dropped");
  // deno-lint-ignore no-explicit-any
  const args = (globalThis as any).__gateArgs as string[];
  assert(JSON.parse(args[0])[0].target_app_version === "24.1.0", "the gate read the samples");
  const gated = JSON.parse(args[1]);
  assert(gated.mode === "shadow" && gated.app === "jeeny" && gated.versions.from === "24.1.0", "the gate read the profile as it is published");
  assert(JSON.parse(args[3]).length >= 8, "the fixed negative screens are passed");
});

for (const [what, setup, reason] of [
  ["a profile the gate finds harmful is not submitted", async () => { packageWith({ passes: false, applied: 1, harms: ["neg_jeeny_chat:negative_made_offer"] }); }, "replay_harm"],
] as Array<[string, () => Promise<void>, string]>) {
  Deno.test(what, async () => {
    fake.reset();
    Deno.env.set("ANTHROPIC_API_KEY", "k");
    rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "no_accept", nodes: [] }], autoheal_submit: { ok: true } });
    fake.model = () => ({ stop_reason: "end_turn", content: [{ type: "text", text: '{"id":"p1","when":[{"starts":"x"}],"accept":{"find":[{"starts":"x"}]}}' }] });
    await setup();
    try {
      const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
      assert((await res.json()).reason === reason, reason);
      assert(!fake.log.some((l) => l.name === "autoheal_submit"), "not submitted");
      assert(fake.log.some((l) => l.name === "autoheal_note" && (l.args as Record<string, unknown>).p_stage === "replay_failed"), "noted");
    } finally { /* the package stays for the next test */ }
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

Deno.test("no engine package deployed with the function: nothing is submitted", async () => {
  fake.reset();
  Deno.env.set("ANTHROPIC_API_KEY", "k");
  rpcs({ autoheal_authorized: true, autoheal_samples: [{ reason: "no_accept", nodes: [] }], autoheal_submit: { ok: true } });
  fake.model = () => ({ stop_reason: "end_turn", content: [{ type: "text", text: '{"id":"p1","when":[{"starts":"x"}],"accept":{"find":[{"starts":"x"}]}}' }] });
  // A package without the gate (or none at all) leaves the bridge undefined.
  // deno-lint-ignore no-explicit-any
  const saved = (globalThis as any).sabbaq_engine; (globalThis as any).sabbaq_engine = undefined;
  try {
    const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
    const answer = await res.json();
    assert(answer.reason === "no_gate", "no gate: " + answer.reason);
    assert(!fake.log.some((l) => l.name === "autoheal_submit"), "not submitted");
  } finally {
    // deno-lint-ignore no-explicit-any
    (globalThis as any).sabbaq_engine = saved;
    noPackage();
  }
});

Deno.test("a database that did not give the samples is samples_failed, not no_samples (audit 13 EF-08)", async () => {
  fake.reset();
  Deno.env.set("ANTHROPIC_API_KEY", "k");
  fake.rpc = (name) => name === "autoheal_authorized" ? { data: true, error: null }
    : name === "autoheal_samples" ? { data: null, error: { message: "timeout" } } : { data: null, error: null };
  const res = await handler(post({ provider: "jeeny", version: "24.1.0" }, secret));
  assert((await res.json()).reason === "samples_failed", "samples_failed");
  assert(fake.log.some((l) => l.name === "autoheal_note" && (l.args as Record<string, unknown>).p_stage === "samples_failed"), "noted as such");
});
