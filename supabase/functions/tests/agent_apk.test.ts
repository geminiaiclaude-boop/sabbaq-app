// agent-apk (0210): the agent's mark in the signing block, and the function that streams the marked release. A small
// synthetic APK (body, signing block padded to 4096 as the signer leaves it, central directory, EOCD) stands for the
// release; the real one was checked with apksig (scripts/agents/check_marked_apk.sh).
import { assert, fake, load } from "./fakes.ts";
import { blockLength, cdOffsetOf, findEocd, markApk, readAgent, readPairs, SABBAQ_AGENT_ID } from "../agent-apk/apk_block.ts";

const V2_ID = 0x7109871a;
const PADDING_ID = 0x42726577;
const MAGIC = new TextEncoder().encode("APK Sig Block 42");

function block(pairs: Array<[number, Uint8Array]>, padTo4096: boolean): Uint8Array {
  const all = [...pairs];
  if (padTo4096) {
    const without = 8 + all.reduce((n, [, v]) => n + 12 + v.byteLength, 0) + 24;
    all.push([PADDING_ID, new Uint8Array((4096 - ((without + 12) % 4096)) % 4096)]);
  }
  const size = all.reduce((n, [, v]) => n + 12 + v.byteLength, 0) + 24;
  const out = new Uint8Array(size + 8);
  const d = new DataView(out.buffer);
  d.setBigUint64(0, BigInt(size), true);
  let at = 8;
  for (const [id, v] of all) {
    d.setBigUint64(at, BigInt(v.byteLength + 4), true);
    d.setUint32(at + 8, id, true);
    out.set(v, at + 12);
    at += 12 + v.byteLength;
  }
  d.setBigUint64(at, BigInt(size), true);
  out.set(MAGIC, at + 8);
  return out;
}

function apk(padTo4096 = true): Uint8Array {
  const body = new Uint8Array(5000).map((_, i) => (i * 31 + 7) & 0xff);
  const sig = block([[V2_ID, new Uint8Array(300).fill(9)]], padTo4096);
  const cd = new Uint8Array(200).fill(3);
  const eocd = new Uint8Array(22);
  const d = new DataView(eocd.buffer);
  d.setUint32(0, 0x06054b50, true);
  d.setUint32(16, body.byteLength + sig.byteLength, true);
  const out = new Uint8Array(body.byteLength + sig.byteLength + cd.byteLength + eocd.byteLength);
  out.set(body, 0); out.set(sig, body.byteLength); out.set(cd, body.byteLength + sig.byteLength);
  out.set(eocd, out.byteLength - 22);
  return out;
}

function parts(file: Uint8Array) {
  const eocd = findEocd(file);
  const cd = cdOffsetOf(file, eocd);
  const len = blockLength(file.subarray(cd - 24, cd));
  return { eocd, cd, len, start: cd - len };
}

const eq = (a: Uint8Array, b: Uint8Array) => a.byteLength === b.byteLength && a.every((x, i) => x === b[i]);

Deno.test("the mark is read back, and everything the signature covers is untouched", () => {
  const original = apk();
  const marked = markApk(original, "abc23456");
  assert(readAgent(marked) === "abc23456", "slug read back");
  assert(readAgent(original) === null, "no mark before");
  const o = parts(original), m = parts(marked);
  assert(eq(marked.subarray(0, m.start), original.subarray(0, o.start)), "body untouched");
  assert(eq(marked.subarray(m.cd, m.eocd), original.subarray(o.cd, o.eocd)), "central directory untouched");
  assert(m.cd === o.cd + (m.len - o.len), "the EOCD offset moved by the block's growth");
  const v2 = readPairs(marked.subarray(m.start, m.cd)).find((p) => p.id === V2_ID)!;
  assert(eq(v2.value, new Uint8Array(300).fill(9)), "the v2 signature pair is the same bytes");
});

Deno.test("a padded block stays a multiple of 4096; an unpadded one gets no padding", () => {
  assert(parts(markApk(apk(true), "abc23456")).len % 4096 === 0, "padded");
  const plain = markApk(apk(false), "abc23456");
  assert(!readPairs(plain.subarray(parts(plain).start, parts(plain).cd)).some((p) => p.id === PADDING_ID), "no padding added");
});

Deno.test("marking again replaces the mark, never adds a second", () => {
  const twice = markApk(markApk(apk(), "abc23456"), "zzzz2222");
  assert(readAgent(twice) === "zzzz2222", "the new slug");
  const p = parts(twice);
  assert(readPairs(twice.subarray(p.start, p.cd)).filter((x) => x.id === SABBAQ_AGENT_ID).length === 1, "one mark");
});

Deno.test("a slug outside the alphabet is refused", () => {
  for (const bad of ["ABC23456", "abc2345", "abc234561", "abc1o456", "../etc/x"]) {
    let threw = false;
    try { markApk(apk(), bad); } catch { threw = true; }
    assert(threw, bad);
  }
});

// ---- The function itself, with storage served by a fake fetch that answers byte ranges.
const URL_BASE = "http://db.test";
Deno.env.set("SUPABASE_URL", URL_BASE);
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const RELEASE = `${URL_BASE}/storage/v1/object/public/releases/sabbaq.apk`;
const FILE = apk();
let rangeStatus = 206;
const realFetch = globalThis.fetch;
globalThis.fetch = ((input: string | URL | Request, init?: RequestInit) => {
  const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
  if (url !== RELEASE) return realFetch(input, init);
  const m = /^bytes=(\d+)-(\d*)$/.exec(new Headers(init?.headers).get("Range") ?? "");
  if (!m) return Promise.resolve(new Response(FILE, { status: 200 }));
  const from = Number(m[1]), to = m[2] ? Number(m[2]) : FILE.byteLength - 1;
  return Promise.resolve(new Response(FILE.slice(from, to + 1), { status: rangeStatus }));
}) as typeof fetch;
const handler = await load("../agent-apk/index.ts");

function serve(active: boolean, apkUrl = RELEASE) {
  fake.reset();
  rangeStatus = 206;
  // The release row as admin_publish_app_update writes it (the function reads the row, not app_update_info).
  fake.tables["app_config"] = [{ key: "app_update", value: { apk_url: apkUrl, apk_size: FILE.byteLength, latest_name: "2.1.0" } }];
  fake.rpc = (name) => {
    if (name === "agent_link_status") return { data: { active }, error: null };
    return { data: null, error: null };
  };
}

Deno.test("an active link gets the release with the mark, and one download is counted", async () => {
  serve(true);
  const res = await handler(new Request("http://fn.test/agent-apk?a=abc23456"));
  assert(res.status === 200, `status ${res.status}`);
  const got = new Uint8Array(await res.arrayBuffer());
  assert(eq(got, markApk(FILE, "abc23456")), "the streamed file is the marked file");
  assert(Number(res.headers.get("Content-Length")) === got.byteLength, "length announced");
  assert(fake.log.filter((l) => l.name === "agent_count_download").length === 1, "counted once");
});

Deno.test("an unknown, inactive or malformed link gets the plain release, uncounted", async () => {
  for (const [active, slug] of [[false, "abc23456"], [true, "BAD"], [true, ""]] as const) {
    serve(active);
    const res = await handler(new Request(`http://fn.test/agent-apk?a=${slug}`));
    assert(res.status === 302 && res.headers.get("Location") === RELEASE, `${active}/${slug}`);
    assert(!fake.log.some((l) => l.name === "agent_count_download"), "not counted");
  }
});

Deno.test("the release is read from its row, never from app_update_info (signed-in drivers only)", async () => {
  serve(true);
  await handler(new Request("http://fn.test/agent-apk?a=abc23456"));
  assert(!fake.log.some((l) => l.name === "app_update_info"), "no app_update_info");
});

Deno.test("a release outside the project's bucket is never fetched", async () => {
  serve(true, "https://evil.test/sabbaq.apk");
  const res = await handler(new Request("http://fn.test/agent-apk?a=abc23456"));
  assert(res.status === 503, "refused");
});

Deno.test("storage that ignores ranges falls back to the plain release", async () => {
  serve(true);
  rangeStatus = 200;
  const res = await handler(new Request("http://fn.test/agent-apk?a=abc23456"));
  assert(res.status === 302 && res.headers.get("Location") === RELEASE, "plain");
});
