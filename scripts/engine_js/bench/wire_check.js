// The remote engine (JS) on the parity file WireJvm wrote: the same answer text as the phone engine, and its speed.
// Usage: node wire_check.js <engine.js> <parity.json>
const fs = require("fs");
const vm = require("vm");
vm.runInThisContext(fs.readFileSync(process.argv[2], "utf8"));
const api = globalThis.sabbaq_engine.app.sabbaq.core.engine.remote;
const parity = JSON.parse(fs.readFileSync(process.argv[3], "utf8"));
if (api.engineConfigure(parity.config, parity.policy) !== "ok") throw new Error("configure");
let same = 0, differ = 0;
for (const c of parity.cases) {
  // Each case's own ride app and minutes rule (WireJvm); an older parity file is Jeeny's, unsettled.
  const js = api.engineRead(c.app || "jeeny", c.version, 2400, c.tree, c.settled === true, true, 60, 0, 0, false);
  // Compared as values: the JVM writes 10.0 where JavaScript writes 10, the same number.
  if (JSON.stringify(JSON.parse(js)) === JSON.stringify(JSON.parse(c.jvm))) same++; else { differ++; if (differ <= 3) console.log("DIFFER", c.id, "\n jvm:", c.jvm, "\n js: ", js); }
}
// The post-tap check on the same screens.
let vsame = 0, vdiffer = 0;
for (const c of parity.cases) { if (api.engineVerify(c.app || "jeeny", c.version, c.tree) === c.jvmVerify) vsame++; else { vdiffer++; if (vdiffer <= 3) console.log("VERIFY DIFFER", c.id); } }
console.log(`verify same ${vsame} differ ${vdiffer}`);
const rounds = 20, t0 = process.hrtime.bigint();
for (let r = 0; r < rounds; r++) for (const c of parity.cases) api.engineRead(c.app || "jeeny", c.version, 2400, c.tree, c.settled === true, true, 60, 0, 0, false);
const us = Number(process.hrtime.bigint() - t0) / 1000 / (rounds * parity.cases.length);
console.log(`api ${api.engineApi()} same ${same} differ ${differ} per_read_with_wire_us ${us.toFixed(0)}`);
// JS that reads otherwise than the JVM fails the check (audit A8-09).
if (differ > 0 || vdiffer > 0) process.exit(1);
