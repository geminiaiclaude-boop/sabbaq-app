import json, pathlib, sys
eng = pathlib.Path(r"C:\Tools\engine-js\bout\js\sabbaq_engine.js").read_text(encoding="utf-8")
samples = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
policy = pathlib.Path(sys.argv[2]).read_text(encoding="utf-8")
rounds = int(sys.argv[3])
run = (eng + "\nvar SAMPLES = " + json.dumps(samples) + ";\nvar POLICY = " + json.dumps(policy) + ";\n"
       + "var out = sabbaq_engine.benchRead(SAMPLES, POLICY, " + str(rounds) + ");\n"
       + "(typeof print === 'function' ? print : console.log)(out);\n")
pathlib.Path(r"C:\Tools\engine-js\bench\run.js").write_text(run, encoding="utf-8")
print(len(run))
