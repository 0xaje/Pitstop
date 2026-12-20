/**
 * The offline sample, used only when a key is missing. Every sample stop is marked `sample: true` and
 * the car titles the screen "Sample data". The names are plainly made up and sit around the driver's
 * real position, so the app can be tried end to end without spending anything. Never presented as live.
 */
import type { Kind, Need, Stop } from "./types.js";
import { haversine } from "./places.js";

interface SampleSpec {
  name: string;
  kind: Kind;
  dLat: number;
  dLng: number;
  rating?: number;
  ratingCount?: number;
  facts: string[];
  openNow?: boolean;
}

const SPECS: SampleSpec[] = [
  { name: "Sample Kitchen", kind: "food", dLat: 0.004, dLng: 0.002, rating: 4.5, ratingCount: 120, facts: ["kids' menu", "outdoor seating", "jollof rice"], openNow: true },
  { name: "Sample Grill House", kind: "food", dLat: -0.006, dLng: 0.005, rating: 4.2, ratingCount: 64, facts: ["grilled fish", "parking"], openNow: true },
  { name: "Sample Coffee Bar", kind: "coffee", dLat: 0.002, dLng: -0.003, rating: 4.7, ratingCount: 88, facts: ["quiet", "wifi", "pastries"], openNow: true },
  { name: "Sample Fast Charge", kind: "charge", dLat: 0.009, dLng: 0.006, facts: ["fast charger", "open all day"], openNow: true },
  { name: "Sample Energy Station", kind: "fuel", dLat: -0.003, dLng: -0.007, rating: 3.9, ratingCount: 41, facts: ["restroom", "shop"], openNow: true },
  { name: "Sample Rest Area", kind: "rest", dLat: 0.012, dLng: -0.004, facts: ["restroom", "shade"], openNow: true },
  { name: "Sample Market", kind: "groceries", dLat: -0.008, dLng: -0.002, rating: 4.0, ratingCount: 30, facts: ["fresh produce"], openNow: false },
];

export function sampleStops(needs: Need[], lat: number, lng: number): Omit<Stop, "id">[] {
  const kinds = new Set(needs.map((n) => n.kind));
  const chosen = SPECS.filter((s) => kinds.has(s.kind));
  return (chosen.length ? chosen : SPECS).map((s) => {
    const plat = lat + s.dLat;
    const plng = lng + s.dLng;
    return {
      name: s.name,
      category: s.kind,
      lat: plat,
      lng: plng,
      distanceMeters: Math.round(haversine(lat, lng, plat, plng)),
      rating: s.rating,
      ratingCount: s.ratingCount,
      openNow: s.openNow,
      facts: s.facts,
      source: { provider: "sample", endpoint: "offline", fetchedAt: Date.now(), sample: true },
    };
  });
}

/** Stand-in for the model in sample mode: writes plain OpenUI Lang from the data. Labelled in the trace. */
export function sampleProgram(stops: Stop[], rowCap: number): string {
  if (!stops.length) return 'root = Screen(Notice("Nothing nearby", "No stops matched that request."))';
  const rows = stops.slice(0, Math.max(1, rowCap));
  const refs = rows.map((_, i) => `r${i + 1}`).join(", ");
  const lines = [`root = Screen(list)`, `list = StopList("Stops for you", [${refs}])`];
  rows.forEach((s, i) => {
    const reason = s.facts.find((f) => !/\d/.test(f));
    lines.push(`r${i + 1} = StopRow("${s.id}"${reason ? `, ${JSON.stringify(reason)}` : ""})`);
  });
  return lines.join("\n");
}
