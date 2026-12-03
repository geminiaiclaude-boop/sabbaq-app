// Stand-ins for the Edge functions' imports (import_map.json): the Supabase client and the Anthropic SDK answer from
// `fake`, which each test fills, and every call is written to `fake.log`. No network, no database.
type Row = Record<string, unknown>;
// As loose as the real client's answers for an untyped database (supabase-js types them any): the functions read
// fields of them, and «unknown» refused every read under the type check.
// deno-lint-ignore no-explicit-any
type Answer = { data: any; error: any };

export const fake = {
  rpc: (_name: string, _args: Row): Answer => ({ data: null, error: null }),
  tables: {} as Record<string, Row[]>,
  auth: {
    generateLink: (_a: Row): Answer => ({ data: { properties: { hashed_token: "hash" } }, error: null }),
    createUser: (_a: Row): Answer => ({ data: { user: { id: "u1" } }, error: null }),
    deleteUser: (_id: string): Answer => ({ data: null, error: null }),
    getUser: (_jwt: string): Answer => ({ data: { user: null }, error: { message: "no session" } }),
  },
  model: (_req: Row): unknown => ({ stop_reason: "end_turn", content: [] }),
  log: [] as Array<{ op: string; name: string; args?: unknown }>,
  reset() {
    this.rpc = () => ({ data: null, error: null });
    this.tables = {};
    this.log = [];
  },
};

class Query implements PromiseLike<Answer> {
  private filters: Array<(r: Row) => boolean> = [];
  private max = Infinity;
  private sortBy: string | null = null;
  private action: "select" | "delete" | "update" = "select";
  private patch: Row = {};
  constructor(private table: string) {}
  select(_cols: string) { this.action = "select"; return this; }
  order(col: string) { this.sortBy = col; return this; }
  gt(col: string, v: unknown) { this.filters.push((r) => String(r[col]) > String(v)); return this; }
  eq(col: string, v: unknown) { this.filters.push((r) => r[col] === v); return this; }
  in(col: string, vs: unknown[]) { this.filters.push((r) => vs.includes(r[col])); fake.log.push({ op: "in", name: this.table, args: vs }); return this; }
  limit(n: number) { this.max = n; return this; }
  delete() { this.action = "delete"; return this; }
  update(p: Row) { this.action = "update"; this.patch = p; return this; }
  then<A, B>(ok?: ((v: Answer) => A | PromiseLike<A>) | null, bad?: ((e: unknown) => B | PromiseLike<B>) | null): PromiseLike<A | B> {
    return Promise.resolve(this.run()).then(ok, bad);
  }
  private run(): Answer {
    const rows = fake.tables[this.table] ?? (fake.tables[this.table] = []);
    const hit = rows.filter((r) => this.filters.every((f) => f(r)));
    fake.log.push({ op: this.action, name: this.table, args: this.action === "update" ? this.patch : hit.length });
    if (this.action === "delete") { fake.tables[this.table] = rows.filter((r) => !hit.includes(r)); return { data: null, error: null }; }
    if (this.action === "update") { hit.forEach((r) => Object.assign(r, this.patch)); return { data: null, error: null }; }
    const sorted = this.sortBy ? [...hit].sort((a, b) => String(a[this.sortBy!]).localeCompare(String(b[this.sortBy!]))) : hit;
    return { data: sorted.slice(0, this.max), error: null };
  }
}

export function createClient(_url: string, _key: string, _opts?: unknown) {
  return {
    rpc: (name: string, args: Row) => { fake.log.push({ op: "rpc", name, args }); return Promise.resolve(fake.rpc(name, args)); },
    from: (table: string) => new Query(table),
    storage: { from: (bucket: string) => ({
      remove: (names: string[]) => { fake.log.push({ op: "remove", name: bucket, args: names }); return Promise.resolve({ data: null, error: null }); },
    }) },
    auth: { getUser: (jwt: string) => { fake.log.push({ op: "auth", name: "getUser", args: jwt }); return Promise.resolve(fake.auth.getUser(jwt)); },
      admin: {
      generateLink: (a: Row) => { fake.log.push({ op: "auth", name: "generateLink", args: a }); return Promise.resolve(fake.auth.generateLink(a)); },
      createUser: (a: Row) => { fake.log.push({ op: "auth", name: "createUser", args: a }); return Promise.resolve(fake.auth.createUser(a)); },
      deleteUser: (id: string) => { fake.log.push({ op: "auth", name: "deleteUser", args: id }); return Promise.resolve(fake.auth.deleteUser(id)); },
    } },
  };
}

export default class Anthropic {
  beta = { messages: { create: (req: Row) => { fake.log.push({ op: "model", name: "create", args: req }); return Promise.resolve(fake.model(req)); } } };
  constructor(_opts: unknown) {}
}

// Loads an Edge function with Deno.serve captured: the handler is returned instead of a server being started.
export async function load(path: string): Promise<(req: Request) => Promise<Response>> {
  let handler: ((req: Request) => Promise<Response>) | null = null;
  const original = Deno.serve;
  Object.defineProperty(Deno, "serve", { configurable: true, writable: true, value: (h: (req: Request) => Promise<Response>) => {
    handler = h;
    return { finished: Promise.resolve(), shutdown: () => Promise.resolve(), ref() {}, unref() {}, addr: null };
  } });
  try { await import(path); } finally { Object.defineProperty(Deno, "serve", { configurable: true, writable: true, value: original }); }
  if (!handler) throw new Error("no handler: " + path);
  return handler;
}

export const post = (body: unknown, headers: Record<string, string> = {}) =>
  new Request("http://edge.test/", { method: "POST", headers: { "Content-Type": "application/json", ...headers }, body: JSON.stringify(body) });

export function assert(cond: unknown, what = ""): asserts cond {
  if (!cond) throw new Error("failed: " + what);
}
