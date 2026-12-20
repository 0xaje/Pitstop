import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
/**
 * Live places through Monid. For each need, Pitstop asks Monid's catalogue for a place-search tool,
 * keeps only tools on our allowlist and under the cost cap, reads the tool's input schema, fills it
 * from the driver's location, runs it, and normalises whatever shape comes back into Stops.
 * Nothing here is written by a model: every field is copied or computed from the tool's own output.
 */
import { config } from "./config.js";
import { Budget, MonidError, discover, inspect, run, type DiscoverResult, type JsonSchema, forgetRun } from "./monid.js";
import type { Emit, Need, Stop } from "./types.js";

/**
 * Tools we trust for place data. A discovered tool must match one of these patterns to be used:
 * Monid finds candidates; we decide which are fit to put in front of a driver.
 */
export const PLACE_ALLOWLIST: RegExp[] = (process.env.MONID_PLACE_ALLOWLIST ?? "maps|places|yelp|tripadvisor|openstreetmap|overpass|foursquare|openchargemap")
  .split("|")
  .filter(Boolean)
  .map((p) => new RegExp(p, "i"));

/** Endpoints of an allowed provider that don't return a list of places (reviews, posts, photos...). */
const NOT_A_PLACE_SEARCH = /(review|post|photo|popular|times|image|directions|autocomplete|details)/i;

export const PER_NEED_RESULTS = 6;

/** The search-centre grid: 0.005° is about 550 m. */
export const snap = (v: number) => Number((Math.round(v / 0.005) * 0.005).toFixed(3));

/** A stop further than this is not a stop on this drive, whatever the tool returned. */
export const MAX_STOP_DISTANCE_M = 50_000;

export interface PlaceTool {
  provider: string;
  endpoint: string;
  price?: number;
  p50Ms?: number;
}

type ChosenTool = PlaceTool & { input: Record<string, JsonSchema> };
let chosen: { at: number; tool: Promise<ChosenTool> } | null = null;
const CHOICE_TTL_MS = 60 * 60_000;

/**
 * The place tool, chosen once and shared for an hour. Concurrent searches (a prefetch runs four) would
 * otherwise each call discover, get slightly different lists and pick different tools, so a tile tap
 * would miss the prefetched result.
 */
export async function findPlaceTool(need: Need, emit: Emit): Promise<ChosenTool> {
  if (chosen && Date.now() - chosen.at < CHOICE_TTL_MS) {
    const tool = await chosen.tool;
    emit({ type: "trace", step: "monid.select", detail: `Using ${tool.provider}${tool.endpoint}, chosen earlier this hour` });
    return tool;
  }
  const p = chooseTool(need, emit);
  chosen = { at: Date.now(), tool: p };
  try {
    return await p;
  } catch (e) {
    chosen = null; // a failed choice is retried on the next search
    throw e;
  }
}

/** For tests: forget the shared choice. */
export function resetToolChoice() { chosen = null; }

async function chooseTool(need: Need, emit: Emit): Promise<ChosenTool> {
  const pinned = process.env.MONID_PLACE_TOOL; // "provider/endpoint", e.g. litescrape/google/maps
  if (pinned) {
    const i = pinned.indexOf("/");
    const t = { provider: pinned.slice(0, i), endpoint: pinned.slice(i) };
    return { ...t, input: (await inspect(t.provider, t.endpoint, emit)).input };
  }
  // One discovery covers every kind of stop: a nearby map search, with the need as its query.
  void need;
  // Discover lists vary from call to call, so ask two ways and merge: a good tool missing from one
  // list is usually in the other.
  const fresh = mergeTools(...(await Promise.all(DISCOVER_QUERIES.map((q) => discover(q, emit)))));
  const found = remember(fresh);
  if (found.length > fresh.length) {
    emit({ type: "trace", step: "monid.discover", detail: `Plus ${found.length - fresh.length} tools Monid listed earlier this week (remembered)` });
  }
  const ranked = rankTools(found, config.monid.maxCostPerCall);
  // Inspect candidates fastest first (free, cached) and take the first that can search around a position.
  for (const t of ranked.slice(0, 4)) {
    const { input } = await inspect(t.provider, t.endpoint, emit);
    if (!acceptsPosition(input)) {
      emit({ type: "trace", step: "monid.select", detail: `Skipped ${t.provider}${t.endpoint}: it can't search around a position` });
      continue;
    }
    emit({
      type: "trace",
      step: "monid.select",
      detail: `Chose ${t.provider}${t.endpoint}` +
        (t.price !== undefined ? ` · $${t.price} per search` : "") +
        (t.p50Ms !== undefined ? ` · ~${(t.p50Ms / 1000).toFixed(0)} s typical` : "") +
        ` (cheapest and fastest of ${ranked.length} allowed that searches by position)`,
    });
    return { ...t, input };
  }
  throw new MonidError("NO_TOOL", "Monid has no allowed place-search tool that searches around a position right now");
}

/** True when some input section takes coordinates (not just a place name). */
export function acceptsPosition(input: Record<string, JsonSchema>): boolean {
  for (const schema of Object.values(input)) {
    if (!schema || typeof schema !== "object") continue;
    for (const [name, p] of Object.entries(schema.properties ?? {})) {
      const n = name.toLowerCase();
      if (/^(lat|latitude|ll|customgeolocation|geojson)$/.test(n)) return true;
      if (p?.properties && ("latitude" in p.properties || "lat" in p.properties)) return true;
    }
  }
  return false;
}

/** Allowed, a place search, under the cap; cheapest price band, then fastest (a driver is waiting). */
export function rankTools(found: DiscoverResult[], cap: number): PlaceTool[] {
  const ok = found
    .map((r, rank) => ({ r, rank }))
    .filter(({ r }) => PLACE_ALLOWLIST.some((re) => re.test(`${r.provider}${r.endpoint}`)))
    .filter(({ r }) => !NOT_A_PLACE_SEARCH.test(r.endpoint))
    .filter(({ r }) => r.price === undefined || r.price <= cap);
  // Cheapest first: every question runs one search, so price matters more than a few seconds.
  // Then the fastest, then Monid's own ranking. A tool with no listed price goes last.
  ok.sort((a, b) => (a.r.price ?? Infinity) - (b.r.price ?? Infinity) || (a.r.p50Ms ?? Infinity) - (b.r.p50Ms ?? Infinity) || a.rank - b.rank);
  return ok.map(({ r }) => ({ provider: r.provider, endpoint: r.endpoint, price: r.price, p50Ms: r.p50Ms }));
}

export function pickTool(found: DiscoverResult[], cap: number): (PlaceTool & { considered: number }) | null {
  const ranked = rankTools(found, cap);
  return ranked[0] ? { ...ranked[0], considered: ranked.length } : null;
}

/**
 * Fills a tool's input from the need and the driver's position by reading its schema. Monid input has
 * sections (body, queryParams, pathParams); each is filled from its own property names.
 */
export function buildInput(
  input: Record<string, JsonSchema>,
  need: Need,
  lat: number,
  lng: number,
  maxCost: number,
): Record<string, Record<string, unknown>> {
  // Search around a centre snapped to a ~550 m grid: distances are still computed from the exact
  // position, and a car that has moved a little reuses the cached (or prefetched) result for free.
  lat = snap(lat);
  lng = snap(lng);
  const out: Record<string, Record<string, unknown>> = {};
  for (const [section, schema] of Object.entries(input)) {
    const filled = fillSection(schema ?? {}, need, lat, lng, maxCost);
    if (Object.keys(filled).length) out[section] = filled;
  }
  return out;
}

function fillSection(schema: JsonSchema, need: Need, lat: number, lng: number, maxCost: number): Record<string, unknown> {
  const props = schema.properties ?? {};
  const names = Object.keys(props).map((n) => n.toLowerCase());
  const typeOf = (p: JsonSchema) => (Array.isArray(p.type) ? p.type.find((x) => x !== "null") : p.type);
  // When the tool takes a position, the query is just the need; otherwise the position goes in the query.
  const takesPosition = names.some((n) => /^(lat|latitude|ll|coordinates|customgeolocation)$/.test(n));
  const query = takesPosition ? need.search : `${need.search} near ${lat.toFixed(5)},${lng.toFixed(5)}`;
  const hasViewport = names.includes("ll");
  const out: Record<string, unknown> = {};
  for (const [name, p] of Object.entries(props)) {
    const n = name.toLowerCase();
    const type = typeOf(p);
    const sub = p.properties ?? {};
    if (type === "object" && "latitude" in sub) out[name] = { latitude: lat, longitude: lng };
    else if (type === "object" && "lat" in sub) out[name] = "lon" in sub ? { lat, lon: lng } : { lat, lng };
    else if (n === "ll" && type === "string") out[name] = `@${lat.toFixed(5)},${lng.toFixed(5)},5000m`;
    else if (/^(lat|latitude)$/.test(n) && !hasViewport) out[name] = lat;
    else if (/^(lng|lon|long|longitude)$/.test(n) && !hasViewport) out[name] = lng;
    else if (/customgeolocation|geojson/.test(n)) out[name] = { type: "Point", coordinates: [lng, lat], radiusKm: 5 };
    else if (n === "type" && ((Array.isArray(p.enum) && p.enum.includes("search")) || /'search'|"search"/.test(String(p.description ?? "")))) out[name] = "search";
    else if (/^(q|query|search|keyword|keywords|term|searchstring|searchstringsarray)$/.test(n) && (type === "array" || type === "string")) {
      out[name] = type === "array" ? [query] : query;
    } else if (/^(max_cost_usd|maxcostusd)$/.test(n)) out[name] = maxCost;
    else if (/review/.test(n) && (type === "number" || type === "integer")) out[name] = 0;
    else if (/image|photo/.test(n) && (type === "number" || type === "integer")) out[name] = 0;
    else if (/^(maxcrawledplacespersearch|maxresults|maxitems)$/.test(n) && (type === "number" || type === "integer")) out[name] = PER_NEED_RESULTS;
    else if (/^(lang|language|hl)$/.test(n) && type === "string") out[name] = "en";
  }
  for (const r of schema.required ?? []) {
    if (out[r] === undefined && props[r]?.default !== undefined) out[r] = props[r]!.default;
  }
  return out;
}


const nearby = (all: Place[]) => all.filter((p) => p.distanceMeters === undefined || p.distanceMeters <= MAX_STOP_DISTANCE_M);
/** Every result came back, and every one is far away: the tool searched somewhere else. */
export const wrongPlace = (all: Place[], near: Place[]) => all.length > 0 && near.length === 0;
const km = (all: Place[]) => `${Math.round(Math.min(...all.map((p) => p.distanceMeters ?? Infinity)) / 1000).toLocaleString("en")} km`;

/**
 * For a charger or fuel, the map's own category must say so: a phone shop that matched the word
 * "charging" is no use to a driver with a flat battery. Other kinds are too varied to check this way.
 */
const KIND_CATEGORY: Partial<Record<Need["kind"], RegExp>> = {
  charge: /charg|\bev\b|electric vehicle/i,
  fuel: /gas station|petrol|fuel|filling|service station/i,
};
export function fitsKind(kind: Need["kind"], p: { category?: string; facts: string[] }): boolean {
  const re = KIND_CATEGORY[kind];
  if (!re || (!p.category && !p.facts.length)) return true; // nothing to check against: keep it
  return re.test([p.category ?? "", ...p.facts].join(" "));
}

export async function searchPlaces(
  need: Need,
  lat: number,
  lng: number,
  budget: Budget,
  emit: Emit,
): Promise<Omit<Stop, "id">[]> {
  const tool = await findPlaceTool(need, emit);
  const schema = tool.input;
  const input = buildInput(schema, need, lat, lng, config.monid.maxCostPerCall);
  let result = await run(tool.provider, tool.endpoint, input, budget, emit, tool.price);
  let all = normalise(result.output, lat, lng);
  let near = nearby(all);
  // Map tools now and then ignore the position and return places somewhere else entirely. Such a
  // result is never kept or shown: forget it and search once more.
  if (wrongPlace(all, near)) {
    forgetRun(tool.provider, tool.endpoint, input);
    emit({ type: "trace", step: "monid.filter", detail: `All ${all.length} results were more than ${MAX_STOP_DISTANCE_M / 1000} km away (nearest ${km(all)}), so the search ignored the position. Searching once more` });
    const again = await run(tool.provider, tool.endpoint, input, budget, emit, tool.price);
    result = { ...again, costUsd: (result.costUsd ?? 0) + (again.costUsd ?? 0) };
    all = normalise(again.output, lat, lng);
    near = nearby(all);
    if (wrongPlace(all, near)) forgetRun(tool.provider, tool.endpoint, input);
  }
  const fetchedAt = Date.now();
  if (near.length < all.length) {
    emit({ type: "trace", step: "monid.filter", detail: `Dropped ${all.length - near.length} places more than ${MAX_STOP_DISTANCE_M / 1000} km away` });
  }
  const fit = near.filter((p) => fitsKind(need.kind, p));
  if (fit.length < near.length) {
    emit({ type: "trace", step: "monid.filter", detail: `Dropped ${near.length - fit.length} places whose map category isn't ${need.kind === "charge" ? "a charger" : "a fuel station"}` });
  }
  const places = fit.slice(0, PER_NEED_RESULTS);
  const perPlace = result.costUsd !== undefined && places.length ? result.costUsd / places.length : undefined;
  emit({ type: "trace", step: "monid.normalise", detail: `${places.length} places for "${need.search}" from ${tool.provider}${tool.endpoint}` });
  return places.map((p) => ({
    ...p,
    category: p.category ?? need.kind,
    source: { provider: tool.provider, endpoint: tool.endpoint, costUsd: perPlace, fetchedAt, sample: false },
  }));
}

// ── Normalisation: any reasonable place shape → Stop fields ──────────────────────────────────

type Place = Omit<Stop, "id" | "source">;

export function normalise(output: unknown, lat: number, lng: number): Place[] {
  const items = findItems(output);
  const out: Place[] = [];
  for (const it of items) {
    const p = place(it, lat, lng);
    if (p) out.push(p);
  }
  return out.sort((a, b) => (a.distanceMeters ?? Infinity) - (b.distanceMeters ?? Infinity));
}

/** Finds the first array of objects that look like places, anywhere in the output. */
function findItems(x: unknown, depth = 0): Record<string, any>[] {
  if (depth > 5 || x == null) return [];
  if (Array.isArray(x)) {
    const objs = x.filter((v) => v && typeof v === "object" && !Array.isArray(v)) as Record<string, any>[];
    if (objs.length && objs.some((o) => nameOf(o))) return objs;
    for (const v of x) {
      const found = findItems(v, depth + 1);
      if (found.length) return found;
    }
    return [];
  }
  if (typeof x === "object") {
    for (const k of ["items", "results", "places", "data", "output", "businesses", "elements", "pois"]) {
      const found = findItems((x as any)[k], depth + 1);
      if (found.length) return found;
    }
    for (const v of Object.values(x as object)) {
      const found = findItems(v, depth + 1);
      if (found.length) return found;
    }
  }
  return [];
}

function nameOf(o: Record<string, any>): string | undefined {
  const n = o.title ?? o.name ?? o.displayName?.text ?? o.displayName ?? o.tags?.name;
  return typeof n === "string" && n.trim() ? n.trim() : undefined;
}

function numberOf(...vals: unknown[]): number | undefined {
  for (const v of vals) {
    const n = typeof v === "string" && v.trim() !== "" ? Number(v) : v;
    if (typeof n === "number" && Number.isFinite(n)) return n;
  }
  return undefined;
}

function str(...vals: unknown[]): string | undefined {
  for (const v of vals) if (typeof v === "string" && v.trim()) return v.trim();
  return undefined;
}

function place(o: Record<string, any>, lat0: number, lng0: number): Place | null {
  const name = nameOf(o);
  if (!name) return null;
  const loc = o.location ?? o.geometry?.location ?? o.coordinates ?? o.gps_coordinates ?? o.geocodes?.main ?? o.center ?? {};
  const lat = numberOf(loc.lat, loc.latitude, o.lat, o.latitude, Array.isArray(o.coordinates) ? o.coordinates[1] : undefined);
  const lng = numberOf(loc.lng, loc.lon, loc.longitude, o.lng, o.lon, o.longitude, Array.isArray(o.coordinates) ? o.coordinates[0] : undefined);
  const hasPos = lat !== undefined && lng !== undefined && Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
  // A real place has a position or an address. Without either it is page furniture (a filter chip
  // such as "All", a heading), not somewhere a driver can go.
  if (!hasPos && !str(o.address, o.formattedAddress, o.formatted_address, o.vicinity, o.full_address)) return null;
  const closed = o.permanentlyClosed === true || o.temporarilyClosed === true || o.permanently_closed === true || o.temporarily_closed === true || o.business_status === "CLOSED_PERMANENTLY";
  const hoursText = str(o.open_state, typeof o.hours === "string" ? o.hours : undefined);
  const openNow = closed
    ? false
    : (typeof o.openNow === "boolean" ? o.openNow : undefined) ??
      (typeof o.currentOpeningHours?.openNow === "boolean" ? o.currentOpeningHours.openNow : undefined) ??
      (typeof o.opening_hours?.open_now === "boolean" ? o.opening_hours.open_now : undefined) ??
      (typeof o.hours?.is_open_now === "boolean" ? o.hours.is_open_now : undefined) ??
      openFromText(hoursText);
  const category = str(o.categoryName, o.category, o.primaryTypeDisplayName?.text, o.primaryType, o.type, Array.isArray(o.categories) ? (typeof o.categories[0] === "string" ? o.categories[0] : o.categories[0]?.title ?? o.categories[0]?.name) : undefined, Array.isArray(o.types) ? o.types[0] : undefined);
  const rating = numberOf(o.totalScore, o.rating, o.stars);
  return {
    name,
    category,
    lat: hasPos ? lat : undefined,
    lng: hasPos ? lng : undefined,
    distanceMeters: hasPos ? Math.round(haversine(lat0, lng0, lat!, lng!)) : numberOf(o.distance, o.distanceMeters),
    etaMinutes: numberOf(o.durationMinutes, o.travelTimeMinutes),
    rating: rating !== undefined && rating > 0 && rating <= 5 ? rating : undefined,
    ratingCount: numberOf(o.reviewsCount, o.userRatingCount, o.user_ratings_total, o.review_count, o.reviewCount, o.reviews),
    priceText: str(o.price, typeof o.priceLevel === "string" && !o.priceLevel.startsWith("PRICE_LEVEL") ? o.priceLevel : undefined, o.fuelPrice, o.chargingPrice),
    address: str(o.address, o.formattedAddress, o.formatted_address, o.vicinity, o.location?.formatted_address, o.street),
    phone: str(o.phone, o.phoneUnformatted, o.internationalPhoneNumber, o.nationalPhoneNumber, o.formatted_phone_number, o.display_phone),
    openNow,
    hoursText,
    facts: facts(o),
  };
}

/** Short phrases the place's own data supports: amenities, review tags, categories. */
function facts(o: Record<string, any>): string[] {
  const out = new Set<string>();
  const info = o.additionalInfo;
  if (info && typeof info === "object") {
    for (const group of Object.values(info)) {
      if (!Array.isArray(group)) continue;
      for (const entry of group) {
        if (entry && typeof entry === "object") {
          for (const [k, v] of Object.entries(entry)) if (v === true) out.add(k.toLowerCase());
        }
      }
    }
  }
  for (const t of Array.isArray(o.reviewsTags) ? o.reviewsTags : []) if (typeof t?.title === "string") out.add(t.title.toLowerCase());
  for (const t of Array.isArray(o.types) ? o.types : []) if (typeof t === "string") out.add(t.toLowerCase());
  for (const ext of Array.isArray(o.extensions) ? o.extensions : []) {
    if (!ext || typeof ext !== "object") continue;
    for (const v of Object.values(ext)) for (const x of Array.isArray(v) ? v : []) if (typeof x === "string") out.add(x.toLowerCase());
  }
  for (const c of Array.isArray(o.categories) ? o.categories : []) {
    const s = typeof c === "string" ? c : c?.title ?? c?.name;
    if (typeof s === "string") out.add(s.toLowerCase());
  }
  if (typeof o.description === "string" && o.description.length < 80) out.add(o.description.trim());
  return [...out].filter((s) => s.length <= 60).slice(0, 16);
}

/** "Open · Closes 8:30 PM" → true, "Closed · Opens 9 AM" → false, "Opens soon" → false. */
export function openFromText(t?: string): boolean | undefined {
  if (!t) return undefined;
  if (/^closed/i.test(t) || /^opens\b/i.test(t)) return false;
  if (/^(open|closes)\b/i.test(t)) return true;
  return undefined;
}

export function haversine(lat1: number, lng1: number, lat2: number, lng2: number): number {
  const R = 6_371_000;
  const toRad = (d: number) => (d * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(a));
}

export const DISCOVER_QUERIES = ["google maps places search near a location", "search nearby places by latitude and longitude"];

/** Merges discover lists, keeping each tool's first (best) position. */
export function mergeTools(...lists: DiscoverResult[][]): DiscoverResult[] {
  const seen = new Set<string>();
  const out: DiscoverResult[] = [];
  for (let i = 0; i < Math.max(...lists.map((l) => l.length)); i++) {
    for (const l of lists) {
      const r = l[i];
      if (!r || seen.has(`${r.provider}${r.endpoint}`)) continue;
      seen.add(`${r.provider}${r.endpoint}`);
      out.push(r);
    }
  }
  return out;
}

// Discover doesn't list every tool every time, so Pitstop remembers what it has seen for a week
// (server/.cache, never committed) and ranks today's list together with those.
const MEMORY_FILE = new URL("../.cache/discovered.json", import.meta.url);
const MEMORY_DAYS = 7;

export function remember(fresh: DiscoverResult[], now = Date.now(), file: URL = MEMORY_FILE): DiscoverResult[] {
  let memory: { seenAt: number; tool: DiscoverResult }[] = [];
  try { memory = JSON.parse(readFileSync(file, "utf8")); } catch { /* first run */ }
  const key = (t: DiscoverResult) => `${t.provider}${t.endpoint}`;
  const byKey = new Map(memory.filter((m) => now - m.seenAt < MEMORY_DAYS * 86_400_000).map((m) => [key(m.tool), m]));
  for (const t of fresh) byKey.set(key(t), { seenAt: now, tool: t });
  try {
    mkdirSync(new URL("./", file), { recursive: true });
    writeFileSync(file, JSON.stringify([...byKey.values()], null, 1));
  } catch { /* read-only disk: carry on with today's list */ }
  const freshKeys = new Set(fresh.map(key));
  return mergeTools(fresh, [...byKey.values()].map((m) => m.tool).filter((t) => !freshKeys.has(key(t))));
}
