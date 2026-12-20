/** Lists the map tools Monid discover returns right now, and the order Pitstop ranks them in. Free: discover isn't billed. */
import { discover } from "../src/monid.js";
import { rankTools } from "../src/places.js";
import { config } from "../src/config.js";

import { DISCOVER_QUERIES, mergeTools } from "../src/places.js";
import { remember } from "../src/places.js";
const found = remember(mergeTools(...(await Promise.all(DISCOVER_QUERIES.map((q) => discover(q, () => {}))))));
for (const r of found) console.log(`${r.provider}${r.endpoint}  price ${r.price ?? "?"}  p50 ${r.p50Ms ?? "?"} ms`);
console.log("ranked:", rankTools(found, config.monid.maxCostPerCall).map((t) => `${t.provider}${t.endpoint}`).join("  >  "));
