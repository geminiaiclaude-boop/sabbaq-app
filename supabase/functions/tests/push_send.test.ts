// push-send (audit 06 M-10): who may call it, and what a send does with the tokens FCM answers about.
import { assert, fake, load, post } from "./fakes.ts";

// The database's secret has its shape: 64 hex characters.
const SECRET = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const handler = await load("../push-send/index.ts");
const realFetch = globalThis.fetch;
// FCM v1's answer for a token that no longer exists.
const UNREGISTERED = JSON.stringify({ error: { code: 404, status: "NOT_FOUND", details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "UNREGISTERED" }] } });

async function serviceAccount(): Promise<string> {
  const pair = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", pair.privateKey));
  const pem = "-----BEGIN PRIVATE KEY-----\n" + btoa(String.fromCharCode(...der)) + "\n-----END PRIVATE KEY-----\n";
  return JSON.stringify({ project_id: "sabbaq-test", client_email: "sa@p.iam", private_key: pem, token_uri: "https://oauth.test/token" });
}

// push_tokens_page (0138) served from the fake table: by token, after the last one, one driver's or all.
function tokensPage(args: Record<string, unknown>) {
  const after = (args.p_after as string | null) ?? "";
  const limit = (args.p_limit as number) ?? 500;
  const rows = (fake.tables.push_tokens ?? [])
    .filter((t) => (!args.p_driver || t.driver_id === args.p_driver) && String(t.token) > after)
    .sort((a, b) => String(a.token).localeCompare(String(b.token))).slice(0, limit)
    .map((t) => ({ token: t.token, driver_id: t.driver_id }));
  return { data: rows, error: null };
}

function authorizedOnce(rows: unknown[]) {
  let claimed = false;
  fake.rpc = (name, args) => {
    if (name === "push_send_authorized") return { data: true, error: null };
    if (name === "push_claim") { const out = claimed ? [] : rows; claimed = true; return { data: out, error: null }; }
    if (name === "push_tokens_page") return tokensPage(args as Record<string, unknown>);
    return { data: null, error: null };
  };
}

Deno.test("a GET is refused", async () => {
  fake.reset();
  assert((await handler(new Request("http://edge.test/"))).status === 405, "405");
});

Deno.test("no secret header: 401 and the database is never asked", async () => {
  fake.reset();
  const res = await handler(post({}));
  assert(res.status === 401, "401");
  assert(fake.log.length === 0, "no rpc");
});

Deno.test("a database that did not answer is 503, not a wrong secret", async () => {
  fake.reset();
  fake.rpc = () => ({ data: null, error: { message: "down" } });
  assert((await handler(post({}, { "x-sabbaq-push": SECRET }))).status === 503, "503");
});

Deno.test("a wrong secret is 401", async () => {
  fake.reset();
  fake.rpc = () => ({ data: false, error: null });
  assert((await handler(post({}, { "x-sabbaq-push": SECRET }))).status === 401, "401");
});

Deno.test("a broadcast reaches every token, forgets the dead ones in batches under the URL limit, and records ok/total", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  // 1,030 tokens: two pages by key; 60 of them unknown to FCM.
  fake.tables.push_tokens = Array.from({ length: 1030 }, (_, i) => ({ token: (i < 60 ? "dead" : "live") + String(i).padStart(5, "0"), driver_id: null }));
  fake.tables.push_queue = [{ id: 7 }];
  authorizedOnce([{ id: 7, driver_id: null, reason: "sync" }]);
  let pushes = 0;
  globalThis.fetch = (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.startsWith("https://oauth.test")) return Promise.resolve(new Response(JSON.stringify({ access_token: "t", expires_in: 3600 })));
    pushes++;
    const token = JSON.parse(String(init?.body)).message.token as string;
    return Promise.resolve(token.startsWith("dead") ? new Response(UNREGISTERED, { status: 404 }) : new Response("{}", { status: 200 }));
  };
  try {
    const res = await handler(post({}, { "x-sabbaq-push": SECRET }));
    assert(res.status === 200, "200");
    assert((await res.json()).sent === 970, "970 sent");
    assert(pushes === 1030, "every token, both pages");
    const deletes = fake.log.filter((l) => l.op === "in" && l.name === "push_tokens").map((l) => (l.args as unknown[]).length);
    // Batches by the addresses' length (Gemini 279 #142), not by a count: 60 short test tokens are one delete.
    assert(deletes.reduce((a, n) => a + n, 0) === 60 && deletes.length >= 1, "every dead token deleted: " + deletes);
    assert(fake.tables.push_tokens.every((t) => String(t.token).startsWith("live")), "dead tokens gone");
    assert(String(fake.tables.push_queue[0].result) === "ok=970/1030", "result recorded");
  } finally { globalThis.fetch = realFetch; }
});

Deno.test("a 401 from FCM drops the token and sends once more with a fresh one before marking the row", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  fake.tables.push_tokens = [{ token: "a", driver_id: "d1" }];
  fake.tables.push_queue = [{ id: 9 }];
  authorizedOnce([{ id: 9, driver_id: "d1", reason: "sync" }]);
  let tokenCalls = 0, pushCalls = 0;
  globalThis.fetch = (input: string | URL | Request) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.startsWith("https://oauth.test")) { tokenCalls++; return Promise.resolve(new Response(JSON.stringify({ access_token: "t" + tokenCalls }))); }
    pushCalls++;
    return Promise.resolve(pushCalls === 1 ? new Response("", { status: 401 }) : new Response("{}", { status: 200 }));
  };
  try {
    const res = await handler(post({}, { "x-sabbaq-push": SECRET }));
    assert((await res.json()).sent === 1, "sent after the fresh token");
    assert(pushCalls === 2, "pushed twice");
    assert(String(fake.tables.push_queue[0].result) === "ok=1/1", "marked ok");
  } finally { globalThis.fetch = realFetch; }
});

Deno.test("one driver's wake-up that only met a busy FCM stays unsent for the next claim", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  fake.tables.push_tokens = [{ token: "a", driver_id: "d2" }];
  fake.tables.push_queue = [{ id: 11 }];
  authorizedOnce([{ id: 11, driver_id: "d2", reason: "sync" }]);
  globalThis.fetch = (input: string | URL | Request) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.startsWith("https://oauth.test")) return Promise.resolve(new Response(JSON.stringify({ access_token: "t" })));
    return Promise.resolve(new Response("", { status: 503 }));
  };
  try {
    await handler(post({}, { "x-sabbaq-push": SECRET }));
    assert(fake.tables.push_queue[0].sent_at === undefined, "not marked sent");
  } finally { globalThis.fetch = realFetch; }
});

Deno.test("a 404 that is not FCM's «unregistered» (a wrong project id) forgets no token (audit 13 EF-01)", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  fake.tables.push_tokens = [{ token: "a", driver_id: null }, { token: "b", driver_id: null }];
  fake.tables.push_queue = [{ id: 21 }];
  authorizedOnce([{ id: 21, driver_id: null, reason: "sync" }]);
  globalThis.fetch = (input: string | URL | Request) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.startsWith("https://oauth.test")) return Promise.resolve(new Response(JSON.stringify({ access_token: "t" })));
    return Promise.resolve(new Response(JSON.stringify({ error: { code: 404, status: "NOT_FOUND", message: "project not found" } }), { status: 404 }));
  };
  try {
    await handler(post({}, { "x-sabbaq-push": SECRET }));
    assert(fake.tables.push_tokens.length === 2, "every token kept");
  } finally { globalThis.fetch = realFetch; }
});

Deno.test("a service account without its fields sends nothing", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", JSON.stringify({ client_email: "x" }));
  authorizedOnce([{ id: 1, driver_id: null, reason: "sync" }]);
  const res = await handler(post({}, { "x-sabbaq-push": SECRET }));
  assert((await res.json()).reason === "bad_service_account", "bad_service_account");
  assert(!fake.log.some((l) => l.name === "push_claim"), "no row claimed");
});

Deno.test("a broadcast that reached no phone through a busy FCM stays unsent (audit 13 EF-02)", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  fake.tables.push_tokens = [{ token: "a", driver_id: null }, { token: "b", driver_id: null }];
  fake.tables.push_queue = [{ id: 31 }];
  authorizedOnce([{ id: 31, driver_id: null, reason: "sync" }]);
  globalThis.fetch = (input: string | URL | Request) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.startsWith("https://oauth.test")) return Promise.resolve(new Response(JSON.stringify({ access_token: "t" })));
    return Promise.resolve(new Response("", { status: 503 }));
  };
  try {
    await handler(post({}, { "x-sabbaq-push": SECRET }));
    assert(fake.tables.push_queue[0].sent_at === undefined, "the broadcast is taken again");
  } finally { globalThis.fetch = realFetch; }
});

Deno.test("with the runtime's waitUntil the call is answered at once and the sends run after it (audit 13 EF-04)", async () => {
  fake.reset();
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  fake.tables.push_tokens = [{ token: "a", driver_id: "d9" }];
  fake.tables.push_queue = [{ id: 41 }];
  authorizedOnce([{ id: 41, driver_id: "d9", reason: "sync" }]);
  let pending: Promise<unknown> | null = null;
  // deno-lint-ignore no-explicit-any
  (globalThis as any).EdgeRuntime = { waitUntil: (p: Promise<unknown>) => { pending = p; } };
  globalThis.fetch = (input: string | URL | Request) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.startsWith("https://oauth.test")) return Promise.resolve(new Response(JSON.stringify({ access_token: "t" })));
    return Promise.resolve(new Response("{}", { status: 200 }));
  };
  try {
    const res = await handler(post({}, { "x-sabbaq-push": SECRET }));
    assert(res.status === 202, "answered at once");
    await pending;
    assert(String(fake.tables.push_queue[0].result) === "ok=1/1", "sent after the answer");
  } finally {
    globalThis.fetch = realFetch;
    // deno-lint-ignore no-explicit-any
    delete (globalThis as any).EdgeRuntime;
  }
});

Deno.test("a secret not shaped like the database's is refused before any call to it (audit 13 EF-11)", async () => {
  fake.reset();
  const res = await handler(post({}, { "x-sabbaq-push": "x" }));
  assert(res.status === 401 && fake.log.length === 0, "401, nothing asked");
});

// Gemini 279 #142: dead tokens are deleted in batches by the address's length, never one over the limit unless alone.
Deno.test("dead tokens go in batches under the URL limit", async () => {
  const { byLength } = await import("../push-send/index.ts");
  const long = "t".repeat(4096);
  const batches = byLength([long, long, "a", "b"], 6_000);
  // The second long address starts a batch, the two short ones fit beside it: [long], [long, a, b].
  assert(batches.length === 2, JSON.stringify(batches.map((x: string[]) => x.length)));
  assert(batches.every((x: string[]) => x.join(",").length <= 6_000 || x.length === 1));
});
