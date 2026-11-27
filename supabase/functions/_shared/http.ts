// The three functions answer alike (audit 13 EF-26): JSON with its type, never cached, never sniffed.
export function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store, private",
      "Pragma": "no-cache",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

// One line of JSON per failure in the function's log (audit 13 EF-27): which function, which stage, a short code; never
// a secret, a token or a person's data.
export function logFailure(fn: string, stage: string, code?: string | number | null): void {
  console.error(JSON.stringify({ fn, stage, code: code ?? null, at: new Date().toISOString() }));
}
