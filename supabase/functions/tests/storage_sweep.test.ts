// storage-sweep (audit 15 §8.6): only the database's secret, and only the names the server listed in their own shape.
import { assert, fake, load, post } from "./fakes.ts";

const SECRET = "b".repeat(64);
Deno.env.set("SUPABASE_URL", "http://db.test");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service");
const handler = await load("../storage-sweep/index.ts");
const U = "13800000-0000-0000-0000-000000000001";

Deno.test("a secret not shaped like the database's is refused before any call", async () => {
  fake.reset();
  assert((await handler(post({}, { "x-sabbaq-push": "x" }))).status === 401, "401");
  assert(fake.log.length === 0, "nothing asked");
});

Deno.test("the listed orphans are removed, a name of another shape never", async () => {
  fake.reset();
  fake.rpc = (name, args) => {
    if (name === "push_send_authorized") return { data: true, error: null };
    if (name === "storage_orphans") {
      return { data: args.p_bucket === "support" ? [`${U}/aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa.jpg`, `../${U}/x.jpg`] : [], error: null };
    }
    return { data: null, error: null };
  };
  const res = await handler(post({}, { "x-sabbaq-push": SECRET }));
  assert(res.status === 200, "200");
  const removed = fake.log.filter((l) => l.op === "remove");
  assert(removed.length === 1 && (removed[0].args as string[]).length === 1, "one well-formed name removed");
  assert((await res.json()).deleted.support === 1, "counted");
});
