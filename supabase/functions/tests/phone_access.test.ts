// phone-access (audit 06 M-10): what reaches the decision, and what a failed sign-up leaves behind.
import { assert, fake, load, post } from "./fakes.ts";

Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const handler = await load("../phone-access/index.ts");

const decide = (answer: Record<string, unknown>) => { fake.rpc = (name) => name === "phone_access_decide" ? { data: answer, error: null } : { data: null, error: null }; };
const decideArgs = () => fake.log.find((l) => l.name === "phone_access_decide")!.args as Record<string, unknown>;

Deno.test("a GET is refused", async () => {
  fake.reset();
  assert((await handler(new Request("http://edge.test/"))).status === 405, "405");
});

Deno.test("a nameless sign-up is refused before it spends one of the number's tries", async () => {
  fake.reset();
  const res = await handler(post({ action: "register", phone: "0500000000", password: "secret1", full_name: " a " }));
  assert(res.status === 400 && (await res.json()).error === "name_required", "name_required");
  assert(fake.log.length === 0, "decision never asked");
});

Deno.test("the sender is a daily digest of Cloudflare's address, else the last forwarded hop, else none", async () => {
  fake.reset(); decide({ decision: "check", registered: true });
  await handler(post({ action: "check", phone: "0500000000" }, { "cf-connecting-ip": "1.2.3.4", "x-forwarded-for": "9.9.9.9" }));
  const a = decideArgs().p_sender as string;
  fake.reset(); decide({ decision: "check", registered: true });
  await handler(post({ action: "check", phone: "0500000000" }, { "x-forwarded-for": "6.6.6.6, 1.2.3.4" }));
  const b = decideArgs().p_sender as string;
  assert(/^[0-9a-f]{32}$/.test(a) && a === b, "same address, same digest, the last hop");
  fake.reset(); decide({ decision: "check", registered: true });
  await handler(post({ action: "check", phone: "0500000000" }));
  assert(decideArgs().p_sender === "", "no address: none");
});

Deno.test("a password over 200 characters is not cut: it reaches the decision as none", async () => {
  fake.reset(); decide({ decision: "wrong_password" });
  const res = await handler(post({ action: "login", phone: "0500000000", password: "x".repeat(201) }));
  assert(decideArgs().p_password === null, "null, not cut");
  assert(res.status === 401, "wrong_password is 401");
});

Deno.test("a sign-in answers a one-time hash that no cache keeps", async () => {
  fake.reset(); decide({ decision: "login", email: "phone-966500000000@users.sabbaq.invalid" });
  const res = await handler(post({ action: "login", phone: "0500000000", password: "secret1" }));
  assert((await res.json()).token_hash === "hash", "hash");
  assert((res.headers.get("Cache-Control") ?? "").includes("no-store"), "no-store");
});

Deno.test("a sign-up whose binding failed removes the new user, and a failed call is the server's fault", async () => {
  fake.reset();
  fake.rpc = (name) => name === "phone_access_decide" ? { data: { decision: "register", phone: "+966500000000" }, error: null }
    : name === "phone_access_bind" ? { data: null, error: { message: "x" } } : { data: null, error: null };
  const res = await handler(post({ action: "register", phone: "0500000000", password: "secret1", full_name: "سائق" }));
  assert(res.status === 500, "server, not taken");
  assert(fake.log.some((l) => l.name === "deleteUser" && l.args === "u1"), "new user removed");
});

Deno.test("an address a public sign-up took first is freed and the real account created", async () => {
  fake.reset();
  let creates = 0;
  fake.auth.createUser = () => (++creates === 1 ? { data: null, error: { code: "email_exists" } } : { data: { user: { id: "u2" } }, error: null });
  fake.rpc = (name) => name === "phone_access_decide" ? { data: { decision: "register", phone: "+966500000001" }, error: null }
    : name === "phone_access_squatter" ? { data: "squat", error: null }
    : name === "phone_access_bind" ? { data: { ok: true }, error: null } : { data: null, error: null };
  const res = await handler(post({ action: "register", phone: "0500000001", password: "secret1", full_name: "سائق" }));
  assert(res.status === 200, "signed in");
  assert(fake.log.some((l) => l.name === "deleteUser" && l.args === "squat"), "squatter removed");
  fake.auth.createUser = () => ({ data: { user: { id: "u1" } }, error: null });
});

Deno.test("a reset code in Arabic-Indic digits is the same code, a malformed one is a wrong code (audit 13 EF-06)", async () => {
  fake.reset(); decide({ decision: "login", email: "phone-966500000002@users.sabbaq.invalid" });
  await handler(post({ action: "login", phone: "0500000002", password: "secret12", reset: "١٢٣٤٥٦" }));
  assert(decideArgs().p_reset === "123456", "Latin digits reach the decision");
  fake.reset(); decide({ decision: "login", email: "x" });
  const res = await handler(post({ action: "login", phone: "0500000002", password: "secret12", reset: "12345" }));
  assert(res.status === 401 && (await res.json()).error === "wrong_reset", "wrong_reset, not a password sign-in");
  assert(!fake.log.some((l) => l.name === "phone_access_decide"), "the decision is never asked");
});

Deno.test("a name keeps no control or invisible character, and a big body is refused (audit 13 EF-11/EF-17)", async () => {
  fake.reset();
  fake.rpc = (name) => name === "phone_access_decide" ? { data: { decision: "register", phone: "+966500000003" }, error: null }
    : name === "phone_access_bind" ? { data: { ok: true }, error: null } : { data: null, error: null };
  await handler(post({ action: "register", phone: "0500000003", password: "secret12", full_name: "سا​ئق\u0007 جديد" }));
  const created = fake.log.find((l) => l.name === "createUser")!.args as { user_metadata: { full_name: string } };
  assert(created.user_metadata.full_name === "سائق جديد", "cleaned: " + created.user_metadata.full_name);
  const big = new Request("http://edge.test/", { method: "POST", headers: { "content-length": "9000" }, body: "x".repeat(9000) });
  assert((await handler(big)).status === 413, "413");
});

Deno.test("a streamed body past the limit is refused though it names no length (audit 13 EF-11)", async () => {
  fake.reset();
  const chunk = new TextEncoder().encode("x".repeat(4096));
  const stream = new ReadableStream<Uint8Array>({ start(c) { for (let i = 0; i < 3; i++) c.enqueue(chunk); c.close(); } });
  const res = await handler(new Request("http://edge.test/", { method: "POST", body: stream }));
  assert(res.status === 413, "413");
  assert(fake.log.length === 0, "nothing asked");
});
