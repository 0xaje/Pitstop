/** Writes shared/pitstop.spec.json and shared/system-prompt.txt from the one library definition. */
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { librarySpec, systemPrompt } from "./library.js";

const shared = join(dirname(fileURLToPath(import.meta.url)), "..", "..", "shared");
mkdirSync(shared, { recursive: true });
writeFileSync(join(shared, "pitstop.spec.json"), JSON.stringify(librarySpec(), null, 2) + "\n");
writeFileSync(join(shared, "system-prompt.txt"), systemPrompt() + "\n");
console.log("wrote shared/pitstop.spec.json and shared/system-prompt.txt");
