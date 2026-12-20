/**
 * One question, end to end: intent (Nebius) → live places (Monid) → one car screen in OpenUI Lang
 * (Nebius, streamed). Every step is reported to the car as a trace frame, with what it cost.
 */
import { config, sampleMode } from "./config.js";
import { Budget, MonidError } from "./monid.js";
import { intent, keywordIntent, streamAnswer } from "./nebius.js";
import { searchPlaces } from "./places.js";
import { onTheWay } from "./route.js";
import { sampleProgram, sampleStops } from "./sample.js";
import { FALLBACK_SEARCH, TILE_SEARCH, type AskRequest, type Emit, type Kind, type Need, type Stop } from "./types.js";

export const MAX_STOPS = 10;

export async function answer(req: AskRequest, emit: Emit, signal: AbortSignal): Promise<void> {
  if (req.lat == null || req.lng == null) {
    emit({ type: "error", code: "NO_LOCATION", message: "Pitstop needs the phone's location to find stops. Allow location in the Pitstop phone app." });
    return;
  }

  // 1. Intent
  let needs: Need[];
  if (req.kind) {
    needs = [{ kind: req.kind, search: TILE_SEARCH[req.kind] }];
    emit({ type: "trace", step: "intent", detail: `Tile ${req.kind} → "${TILE_SEARCH[req.kind]}" (fixed search, no model call)` });
  } else if (sampleMode.model) {
    needs = keywordIntent(req.query);
    emit({ type: "trace", step: "intent", detail: `No Nebius key: keyword match → ${needs.map((n) => n.search).join(" + ")}` });
  } else {
    const t = Date.now();
    try {
      needs = await intent(req.query);
      emit({ type: "trace", step: "model.intent", detail: `${config.nebius.model} → ${needs.map((n) => `${n.kind}: "${n.search}"`).join(" + ")} (${Date.now() - t} ms)` });
    } catch (e) {
      needs = keywordIntent(req.query);
      emit({ type: "trace", step: "model.intent", detail: `Intent call failed (${(e as Error).message}); keyword match → ${needs.map((n) => n.search).join(" + ")}` });
    }
  }

  // 2. Places
  const notes: string[] = [];
  let found: Omit<Stop, "id">[] = [];
  if (sampleMode.places) {
    found = sampleStops(needs, req.lat, req.lng);
    emit({ type: "trace", step: "monid.sample", detail: `No Monid key: ${found.length} SAMPLE stops (made up, not live)` });
  } else {
    const budget = new Budget(config.monid.budgetPerQuestion);
    const settled = await Promise.allSettled(needs.map((n) => searchWithFallback(n, req.lat!, req.lng!, budget, emit, searchPlaces, notes)));
    const errors: MonidError[] = [];
    for (const s of settled) {
      if (s.status === "fulfilled") found.push(...s.value);
      else errors.push(s.reason instanceof MonidError ? s.reason : new MonidError("ERROR", String(s.reason?.message ?? s.reason)));
    }
    for (const e of errors) emit({ type: "trace", step: "monid.error", detail: `${e.code}: ${e.message}` });
    emit({ type: "trace", step: "monid.budget", detail: `Monid spend this question: $${budget.spent.toFixed(4)} of $${budget.limit}` });
    if (!found.length && errors.length) {
      emit({ type: "error", code: errors[0]!.code, message: friendly(errors[0]!) });
      return;
    }
  }
  const byDistance = dedupe(found).sort((a, b) => (a.distanceMeters ?? Infinity) - (b.distanceMeters ?? Infinity));
  const ranked = req.moving && req.heading != null ? onTheWay(byDistance, req.lat, req.lng, req.heading) : byDistance;
  if (ranked !== byDistance) {
    const ahead = ranked.filter((s) => s.direction === "ahead").length;
    emit({ type: "trace", step: "route", detail: `Heading ${Math.round(req.heading!)}°: ${ahead} of ${ranked.length} stops ahead; ranked by detour, not straight-line distance` });
  }
  const stops = ranked
    .slice(0, MAX_STOPS)
    .map((s, i) => ({ ...s, id: `s${i + 1}` }));
  emit({ type: "stops", stops });

  // 3. The screen, streamed as OpenUI Lang
  if (sampleMode.model) {
    emit({ type: "trace", step: "model.sample", detail: "No Nebius key: SAMPLE composer writes the OpenUI Lang (not the model)" });
    for (const line of sampleProgram(stops, req.rowCap).split("\n")) {
      if (signal.aborted) return;
      emit({ type: "delta", delta: line + "\n" });
      await new Promise((r) => setTimeout(r, 250));
    }
  } else {
    const t = Date.now();
    let first = 0;
    let chars = 0;
    try {
      for await (const d of streamAnswer(req.query, stops, req.moving, req.rowCap, signal, notes)) {
        if (!first) first = Date.now() - t;
        chars += d.length;
        emit({ type: "delta", delta: d });
      }
    } catch (e) {
      if (signal.aborted) return;
      emit({ type: "error", code: "MODEL", message: "The model stopped answering. Try again." });
      emit({ type: "trace", step: "model.error", detail: (e as Error).message });
      return;
    }
    emit({ type: "trace", step: "model.answer", detail: `${config.nebius.model} wrote ${chars} chars of OpenUI Lang · first token ${first} ms · done in ${Date.now() - t} ms` });
  }
  emit({ type: "done" });
}

function dedupe(stops: Omit<Stop, "id">[]): Omit<Stop, "id">[] {
  const seen = new Set<string>();
  return stops.filter((s) => {
    const key = `${s.name.toLowerCase()}|${s.lat?.toFixed(4)}|${s.lng?.toFixed(4)}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

function friendly(e: MonidError): string {
  switch (e.code) {
    case "INSUFFICIENT_BALANCE":
      return "Pitstop's live-data wallet is empty, so it can't look up places right now.";
    case "UNAUTHORIZED":
    case "FORBIDDEN":
      return "Pitstop's live-data key was refused. Check the Monid key on the server.";
    case "RATE_LIMITED":
      return "Too many place searches at once. Try again in a moment.";
    case "TIMEOUT":
      return "The place search took too long. Try again.";
    case "BUDGET":
    case "MAX_COST_EXCEEDED":
      return "That search would cost more than Pitstop allows for one question, so it wasn't run.";
    case "NO_TOOL":
      return "No live place-search tool is available right now.";
    case "NETWORK":
      return "Pitstop can't reach its live map source right now. Check the server's internet and try again.";
    default:
      return "Pitstop couldn't get live place data just now. Nothing was made up instead.";
  }
}

/**
 * Warm the cache for the tiles a driver is most likely to tap, around where they are now. Runs the
 * same fixed searches a tile tap runs, so the tap is answered from memory (or joins the run in flight).
 */
/** Runs the search; if nothing comes back and the kind has a fallback, says so and runs that instead. */
export async function searchWithFallback(need: Need, lat: number, lng: number, budget: Budget, emit: Emit, search = searchPlaces, notes: string[] = []) {
  const first = await search(need, lat, lng, budget, emit);
  const fallback = FALLBACK_SEARCH[need.kind];
  if (first.length || !fallback || fallback === need.search) return first;
  emit({ type: "trace", step: "monid.fallback", detail: `No "${need.search}" places nearby, so searching "${fallback}" instead` });
  notes.push(`No ${need.search} places were found nearby, so these are ${fallback} results instead. The title must say what they are.`);
  return search({ kind: need.kind, search: fallback }, lat, lng, budget, emit);
}

export async function prefetch(lat: number, lng: number, kinds: Kind[]): Promise<{ kind: Kind; places: number; error?: string }[]> {
  if (sampleMode.places) return kinds.map((kind) => ({ kind, places: 0, error: "sample mode" }));
  const budget = new Budget(config.monid.budgetPerQuestion);
  const quiet: Emit = (f) => { if (f.type === "trace") console.log(`  prefetch · ${f.detail}`); };
  const settled = await Promise.allSettled(kinds.map((kind) => searchPlaces({ kind, search: TILE_SEARCH[kind] }, lat, lng, budget, quiet)));
  const out = settled.map((s, i) => (s.status === "fulfilled" ? { kind: kinds[i]!, places: s.value.length } : { kind: kinds[i]!, places: 0, error: String((s.reason as Error)?.message ?? s.reason) }));
  lastPrefetchCost = budget.spent;
  return out;
}
export let lastPrefetchCost = 0;
