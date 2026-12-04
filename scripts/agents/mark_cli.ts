// Marks an APK on disk as the agent-apk function does (apk_block.ts): deno run --allow-read --allow-write mark_cli.ts in out slug
import { markApk } from "../../supabase/functions/agent-apk/apk_block.ts";

const [input, output, slug] = Deno.args;
await Deno.writeFile(output, markApk(await Deno.readFile(input), slug));
console.log(`marked ${output}`);
