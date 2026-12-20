/** Runs one live place search the way Pitstop does and prints where the results are. Costs one search. */
import { Budget, inspect, run } from "../src/monid.js";
import { buildInput, haversine } from "../src/places.js";

const [lat, lng, q] = [Number(process.argv[2] ?? 7.3154), Number(process.argv[3] ?? 5.2458), process.argv[4] ?? "restaurant"];
const tool = { provider: "litescrape", endpoint: "/google/maps" };
const { input } = await inspect(tool.provider, tool.endpoint, () => {});
const body = buildInput(input, { kind: "food", search: q }, lat, lng, 0.02);
console.log("input", JSON.stringify(body));
const r = await run(tool.provider, tool.endpoint, body, new Budget(0.02), () => {}, 0.00015);
const items: any[] = (r.output as any)?.local_results ?? [];
console.log("cost", r.costUsd, "results", items.length, "search_metadata", JSON.stringify((r.output as any)?.search_parameters ?? (r.output as any)?.search_information ?? {}).slice(0, 300));
for (const it of items.slice(0, 8)) {
  const g = it.gps_coordinates ?? {};
  console.log(`${(haversine(lat, lng, g.latitude, g.longitude) / 1000).toFixed(1)} km  ${it.title}  (${it.address ?? ""})`.slice(0, 140));
}
