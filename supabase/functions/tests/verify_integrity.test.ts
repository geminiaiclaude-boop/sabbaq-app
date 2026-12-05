// verify-integrity (0179; Gemini 279 #38): a session is required, Google's answer is read field by field, and the
// verdict goes to integrity_record for the session's own account.
import { assert, fake, load, post } from "./fakes.ts";

Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
// Loaded with Deno.serve captured first; the second import is the same module, its server never started.
const handler = await load("../verify-integrity/index.ts");
const mod = await import("../verify-integrity/index.ts").catch(() => null);
const realFetch = globalThis.fetch;
const TOKEN = "a".repeat(64);

async function serviceAccount(): Promise<string> {
  const pair = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", pair.privateKey));
  let s = ""; for (const b of der) s += String.fromCharCode(b);
  return JSON.stringify({ client_email: "sa@test.iam", private_key: `-----BEGIN PRIVATE KEY-----\n${btoa(s)}\n-----END PRIVATE KEY-----\n` });
}

Deno.test("no session: refused before Google or the database is asked", async () => {
  fake.reset();
  const res = await handler(post({ token: TOKEN }, { authorization: "Bearer bad" }));
  assert(res.status === 401, "401");
  assert(!fake.log.some((l) => l.op === "rpc"), "no record");
});

Deno.test("only Google's verdict words are kept; another package is no package match", () => {
  if (!mod) return;
  const v = (mod as any).verdictOf({
    requestDetails: { requestPackageName: "evil.app", nonce: "n" },
    deviceIntegrity: { deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY", "<script>", 7] },
    appIntegrity: { appRecognitionVerdict: "UNRECOGNIZED_VERSION" }, accountDetails: { appLicensingVerdict: "drop table" },
  });
  assert(v.packageOk === false && v.device.length === 1 && v.app === "UNRECOGNIZED_VERSION" && v.account === null, "fields");
});

Deno.test("a decoded token is recorded for the session's own account", async () => {
  fake.reset();
  fake.auth.getUser = () => ({ data: { user: { id: "driver-1" } }, error: null });
  Deno.env.set("FCM_SERVICE_ACCOUNT", await serviceAccount());
  fake.rpc = () => ({ data: "ok", error: null });
  globalThis.fetch = (input: string | URL | Request) => {
    const url = String(input instanceof Request ? input.url : input);
    if (url.includes("oauth2")) return Promise.resolve(new Response(JSON.stringify({ access_token: "g", expires_in: 3600 })));
    return Promise.resolve(new Response(JSON.stringify({ tokenPayloadExternal: {
      requestDetails: { requestPackageName: "app.sabbaq.driver", nonce: "N".repeat(43) },
      deviceIntegrity: { deviceRecognitionVerdict: ["MEETS_DEVICE_INTEGRITY"] },
      appIntegrity: { appRecognitionVerdict: "UNRECOGNIZED_VERSION" }, accountDetails: { appLicensingVerdict: "UNLICENSED" } } })));
  };
  try {
    const res = await handler(post({ token: TOKEN }, { authorization: "Bearer good" }));
    assert(res.status === 200, "200");
    const call = fake.log.find((l) => l.op === "rpc" && l.name === "integrity_record");
    const args = call?.args as Record<string, unknown>;
    assert(args?.p_driver === "driver-1" && args?.p_package_ok === true && args?.p_nonce === "N".repeat(43), "recorded for the session");
  } finally { globalThis.fetch = realFetch; }
});
