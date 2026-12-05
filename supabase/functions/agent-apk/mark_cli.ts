// Marks an APK on disk as the agent-apk function does (apk_block.ts), for scripts/agents/check_marked_apk.sh; never
// deployed (the function is index.ts and its imports): deno run --allow-read --allow-write mark_cli.ts in out slug
import { markApk } from "./apk_block.ts";

const [input, output, slug] = Deno.args;
await Deno.writeFile(output, markApk(await Deno.readFile(input), slug));
console.log(`marked ${output}`);
