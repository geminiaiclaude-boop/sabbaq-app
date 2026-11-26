// The package's accept cycle (JS, inside the signed bundle) on the sessions SessionReplay wrote with the JVM: every
// answer must be the JVM's, step by step (audit 10 UPG-15). Usage: node session_check.js <engine.js> <sessions.json>
// (or: deno run --allow-read session_check.js <engine.js> <sessions.json>)
import fs from "node:fs";
import vm from "node:vm";
import process from "node:process";
const [engine, file] = process.argv.slice(-2);
vm.runInThisContext(fs.readFileSync(engine, "utf8"));
const api = globalThis.sabbaq_engine.app.sabbaq.core.engine.remote;
const parity = JSON.parse(fs.readFileSync(file, "utf8"));
if (api.engineConfigure(parity.config, parity.policy) !== "ok") throw new Error("configure");
let same = 0, differ = 0;
for (const s of parity.sessions) {
  api.engineHostReset();
  for (const [i, step] of s.steps.entries()) {
    const js = JSON.parse(api.engineHook("host", JSON.stringify(step.in)));
    // Compared as values: the JVM writes 10.0 where JavaScript writes 10, the same number.
    if (JSON.stringify(js) === JSON.stringify(JSON.parse(JSON.stringify(step.out)))) same++;
    else { differ++; if (differ <= 3) console.log("DIFFER", s.id, s.app, s.answer, "step", i, "\n jvm:", JSON.stringify(step.out), "\n js: ", JSON.stringify(js)); break; }
  }
}
console.log(`sessions ${parity.sessions.length} steps same ${same} differ ${differ}`);
if (differ > 0) process.exit(1);
