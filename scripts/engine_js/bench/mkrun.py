"""Writes the bench script for the JS engine: the package, the samples and the policy in one file node or QuickJS runs.

Usage: python scripts/engine_js/bench/mkrun.py <sabbaq_engine.js> <samples.json> <policy.json> <rounds> <out run.js>
(audit 10 UPG-11: the package and the output were fixed paths of one machine, so the bench ran an old build silently).
"""
import json
import pathlib
import sys

if len(sys.argv) != 6:
    sys.exit(__doc__)
eng = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
samples = pathlib.Path(sys.argv[2]).read_text(encoding="utf-8")
policy = pathlib.Path(sys.argv[3]).read_text(encoding="utf-8")
rounds = int(sys.argv[4])
run = (eng + "\nvar SAMPLES = " + json.dumps(samples) + ";\nvar POLICY = " + json.dumps(policy) + ";\n"
       + "var out = sabbaq_engine.benchRead(SAMPLES, POLICY, " + str(rounds) + ");\n"
       + "(typeof print === 'function' ? print : console.log)(out);\n")
pathlib.Path(sys.argv[5]).write_text(run, encoding="utf-8")
print(len(run))
