// ops-health (audit 13 §8.8): only the outside scheduler's token, and a problem posted to the webhook.
import { assert, fake, load } from "./fakes.ts";

Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const handler = await load("../ops-health/index.ts");
const TOKEN = "t".repeat(40);
const realFetch = globalThis.fetch;
const call = (token: string) => new Request("http://edge.test/", { method: "POST", headers: { "x-ops-token": token } });

// Since 0164 the database keeps the token's digest alone: a token of the right shape is checked there, and a wrong one
// never reaches the probe; a token too short to be one is refused before the database.
Deno.test("a wrong token is refused before the probe", async () => {
  fake.reset(); Deno.env.set("OPS_HEALTH_TOKEN", TOKEN);
  fake.rpc = (name: string) => ({ data: name === "ops_health_authorized" ? false : {}, error: null });
  assert((await handler(call("x".repeat(40)))).status === 401, "401");
  assert(!fake.log.some((l) => l.name === "ops_health_probe"), "the probe was not asked");
  fake.reset();
  assert((await handler(call("short"))).status === 401, "401 short");
  assert(fake.log.length === 0, "nothing asked for a short token");
});

Deno.test("a healthy server is 200 and posts nothing", async () => {
  fake.reset(); Deno.env.set("OPS_HEALTH_TOKEN", TOKEN); Deno.env.set("OPS_ALERT_WEBHOOK", "https://hook.test/x");
  fake.rpc = () => ({ data: { db_bytes: 1, db_limit_bytes: 100, cron_failed_1h: 0, push_stuck: 0, functions_errors_1h: 0 }, error: null });
  let posted = 0;
  globalThis.fetch = () => { posted++; return Promise.resolve(new Response("ok")); };
  try {
    assert((await handler(call(TOKEN))).status === 200, "200");
    assert(posted === 0, "no post");
  } finally { globalThis.fetch = realFetch; }
});

Deno.test("a database that does not answer is 503 and is posted", async () => {
  fake.reset(); Deno.env.set("OPS_HEALTH_TOKEN", TOKEN); Deno.env.set("OPS_ALERT_WEBHOOK", "https://hook.test/x");
  fake.rpc = () => ({ data: null, error: { code: "08006", message: "down" } });
  let body = "";
  globalThis.fetch = (_u: string | URL | Request, init?: RequestInit) => { body = String(init?.body); return Promise.resolve(new Response("ok")); };
  try {
    const res = await handler(call(TOKEN));
    assert(res.status === 503, "503");
    assert(body.includes("database did not answer"), "posted: " + body);
  } finally { globalThis.fetch = realFetch; }
});
