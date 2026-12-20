import assert from "node:assert/strict";
import { test } from "node:test";
import { createParser } from "@openuidev/lang-core";
import { pitstopLibrary, pitstopExample } from "../src/library.js";
import { FenceStripper, dataBlock, keywordIntent } from "../src/nebius.js";
import { acceptsPosition, buildInput, haversine, normalise, pickTool } from "../src/places.js";
import { sampleProgram, sampleStops } from "../src/sample.js";
import type { Stop } from "../src/types.js";

const AKURE = { lat: 7.2571, lng: 5.2058 };

test("normalises a Google-Maps-scraper shaped result, every number copied or computed", () => {
  const output = {
    items: [
      {
        title: "Mama's Kitchen",
        categoryName: "Nigerian restaurant",
        location: { lat: 7.26, lng: 5.21 },
        totalScore: 4.4,
        reviewsCount: 87,
        phone: "+234 803 000 0000",
        address: "Oba Adesida Rd, Akure",
        additionalInfo: { Offerings: [{ "Kids' menu": true }, { Alcohol: false }] },
        reviewsTags: [{ title: "jollof", count: 9 }],
      },
      { title: "Closed Place", location: { lat: 7.3, lng: 5.3 }, permanentlyClosed: true },
      { notAPlace: true },
    ],
  };
  const places = normalise(output, AKURE.lat, AKURE.lng);
  assert.equal(places.length, 2);
  const p = places[0]!;
  assert.equal(p.name, "Mama's Kitchen");
  assert.equal(p.rating, 4.4);
  assert.equal(p.ratingCount, 87);
  assert.equal(p.distanceMeters, Math.round(haversine(AKURE.lat, AKURE.lng, 7.26, 5.21)));
  assert.equal(p.etaMinutes, undefined, "travel time is never estimated");
  assert.deepEqual(p.facts.sort(), ["jollof", "kids' menu"]);
  assert.equal(places[1]!.openNow, false);
});

test("normalises a Places-API shaped result", () => {
  const output = { places: [{ displayName: { text: "Fuel Co" }, location: { latitude: 7.25, longitude: 5.2 }, rating: 3.8, userRatingCount: 12, formattedAddress: "Akure" }] };
  const [p] = normalise(output, AKURE.lat, AKURE.lng);
  assert.equal(p!.name, "Fuel Co");
  assert.equal(p!.address, "Akure");
  assert.ok(p!.distanceMeters! > 0);
});

test("ignores output with nothing place-like", () => {
  assert.deepEqual(normalise({ status: "ok", count: 3 }, 0, 0), []);
  assert.deepEqual(normalise(null, 0, 0), []);
});

// Shapes below are as Monid's discover and inspect returned them on 19 Dec 2026 (trimmed).
test("chooses a cheap place search first, then the fastest", () => {
  const found = [
    { provider: "serpapi", endpoint: "/google/maps", price: 0.015, p50Ms: 4000 },
    { provider: "anyapi", endpoint: "/maps.search_nearby", price: 0.00045, p50Ms: 15526 },
    { provider: "litescrape", endpoint: "/google/maps", price: 0.00015, p50Ms: 6065 },
    { provider: "litescrape", endpoint: "/google/maps-popular-times", price: 0.0001, p50Ms: 1000 },
    { provider: "tikhub", endpoint: "/api/v1/instagram/v1/fetch_location_posts", price: 0.001, p50Ms: 500 },
    { provider: "someone", endpoint: "/maps.expensive", price: 0.5, p50Ms: 100 },
  ];
  const t = pickTool(found, 0.02);
  assert.equal(`${t?.provider}${t?.endpoint}`, "litescrape/google/maps");
  assert.equal(t?.considered, 3);
  assert.equal(pickTool(found.slice(3), 0.02), null);
});

test("fills a body schema with nested coordinates (AnyAPI shape)", () => {
  const input = {
    body: {
      type: "object",
      properties: {
        query: { type: "string" },
        coordinates: { type: "object", properties: { latitude: { type: "number" }, longitude: { type: "number" } } },
        limit: { type: "integer", default: 20 },
        language: { type: "string" },
        max_cost_usd: { type: "number" },
      },
      required: ["query", "coordinates"],
    },
  };
  const out = buildInput(input, { kind: "coffee", search: "coffee shop" }, AKURE.lat, AKURE.lng, 0.02);
  assert.deepEqual(out, {
    body: { query: "coffee shop", coordinates: { latitude: 7.255, longitude: 5.205 }, language: "en", max_cost_usd: 0.02 },
  });
});

test("fills a queryParams schema with a viewport (Litescrape shape)", () => {
  const input = {
    queryParams: {
      type: "object",
      properties: {
        q: { type: "string" },
        type: { type: "string", enum: ["search", "place"] },
        ll: { type: "string" },
        lat: { type: "number" },
        lon: { type: "number" },
        hl: { type: "string" },
      },
    },
  };
  const out = buildInput(input, { kind: "food", search: "restaurant" }, AKURE.lat, AKURE.lng, 0.02);
  assert.deepEqual(out, { queryParams: { q: "restaurant", type: "search", ll: "@7.25500,5.20500,5000m", hl: "en" } });
});

test("puts the position in the query when the tool takes no coordinates", () => {
  const input = { body: { type: "object", properties: { searchStringsArray: { type: "array" }, maxCrawledPlacesPerSearch: { type: "integer" } } } };
  const out = buildInput(input, { kind: "food", search: "restaurant" }, AKURE.lat, AKURE.lng, 0.02);
  assert.deepEqual(out.body, { searchStringsArray: ["restaurant near 7.25500,5.20500"], maxCrawledPlacesPerSearch: 6 });
});

test("normalises Litescrape local_results", () => {
  const output = { local_results: [{ title: "Cafe One", rating: 4.3, reviews: 51, address: "Akure", phone: "0803", type: "Cafe", gps_coordinates: { latitude: 7.26, longitude: 5.2 } }] };
  const [p] = normalise(output, AKURE.lat, AKURE.lng);
  assert.equal(p!.name, "Cafe One");
  assert.equal(p!.ratingCount, 51);
  assert.equal(p!.category, "Cafe");
  assert.ok(p!.lat === 7.26 && p!.lng === 5.2);
});

test("reads opening state and amenities from a Litescrape result", () => {
  // Trimmed from a real Litescrape result in Akure, 19 Dec 2026 (place name replaced).
  const output = { local_results: [{ title: "A Restaurant", gps_coordinates: { latitude: 7.2571, longitude: 5.2058 }, open_state: "Open · Closes 8:30 PM", types: ["Restaurant", "Bakery"], extensions: [{ accessibility: ["Wheelchair accessible entrance"] }], permanently_closed: false }] };
  const [p] = normalise(output, AKURE.lat, AKURE.lng);
  assert.equal(p!.openNow, true);
  assert.equal(p!.hoursText, "Open · Closes 8:30 PM");
  assert.ok(p!.facts.includes("bakery") && p!.facts.includes("wheelchair accessible entrance"));
  const [q] = normalise({ local_results: [{ title: "B", gps_coordinates: { latitude: 0.001, longitude: 0.001 }, open_state: "Closed · Opens 9 AM" }] }, 0, 0);
  assert.equal(q!.openNow, false);
});

test("normalises AnyAPI output.data.items", () => {
  const output = { data: { items: [{ name: "Fuel Stop", latitude: 7.25, longitude: 5.21, rating: 4, reviewCount: 9, category: "Gas station", categories: ["Gas station", "Convenience store"] }] } };
  const [p] = normalise(output, AKURE.lat, AKURE.lng);
  assert.equal(p!.name, "Fuel Stop");
  assert.equal(p!.ratingCount, 9);
  assert.ok(p!.facts.includes("convenience store"));
});


test("keyword intent finds two needs", () => {
  assert.deepEqual(keywordIntent("lunch and a charge on the way").map((n) => n.kind).sort(), ["charge", "food"]);
  assert.deepEqual(keywordIntent("something").map((n) => n.kind), ["food"]);
});

test("code fences are dropped from streamed output, line by line", () => {
  const f = new FenceStripper();
  const out = ["```openui\nroot = Scr", "een(x)\nx = Notice(\"a\", \"b\")\n``", "`"].map((c) => f.push(c)).join("") + f.flush();
  assert.equal(out, 'root = Screen(x)\nx = Notice("a", "b")\n');
});

function parse(src: string) {
  const parser = createParser(pitstopLibrary.toJSONSchema() as never, "Screen");
  return parser.parse(src) as any;
}

test("the prompt's example parses with the shared library", () => {
  const r = parse(pitstopExample);
  assert.equal(r.root?.typeName, "Screen");
  assert.equal(r.meta.unresolved.length, 0);
});

test("the sample composer writes valid OpenUI Lang, ids only", () => {
  const stops: Stop[] = sampleStops([{ kind: "food", search: "restaurant" }], AKURE.lat, AKURE.lng).map((s, i) => ({ ...s, id: `s${i + 1}` }));
  assert.ok(stops.every((s) => s.source.sample), "sample stops are labelled");
  const src = sampleProgram(stops, 3);
  assert.ok(!/Sample Kitchen/.test(src), "names never appear in the program");
  const r = parse(src);
  assert.equal(r.root?.typeName, "Screen");
  assert.equal(r.meta.errors.length, 0);
});

test("the data block gives the model ids and facts", () => {
  const stops: Stop[] = sampleStops([{ kind: "coffee", search: "coffee" }], AKURE.lat, AKURE.lng).map((s, i) => ({ ...s, id: `s${i + 1}` }));
  const block = dataBlock(stops);
  assert.match(block, /^DATA:\ns1 \| Sample Coffee Bar \| coffee \| \d+ m away/);
});

test("a tool that only takes a place name can't search around the car", () => {
  // crawl4ai /google/maps-places, as inspected on 19 Dec 2026: query + named location only.
  const nameOnly = { body: { type: "object", properties: { query: { type: "string" }, location: { type: "string" }, limit: { type: "integer" } } }, bodyType: "json" as never };
  assert.equal(acceptsPosition(nameOnly), false);
  assert.equal(acceptsPosition({ queryParams: { type: "object", properties: { q: { type: "string" }, ll: { type: "string" } } } }), true);
  assert.equal(acceptsPosition({ body: { type: "object", properties: { coordinates: { type: "object", properties: { latitude: {}, longitude: {} } } } } }), true);
});

test("search centres snap to a ~550 m grid so nearby asks share one cached search", async () => {
  const { snap } = await import("../src/places.js");
  assert.equal(snap(7.2571), 7.255);
  assert.equal(snap(7.2589), 7.26);
  assert.equal(snap(-0.0024), 0);
  assert.equal(snap(5.2058), snap(5.2072));
});

test("each tile has a fixed search, so a tap matches its prefetch exactly", async () => {
  const { TILE_SEARCH, KINDS } = await import("../src/types.js");
  for (const k of KINDS) assert.ok(TILE_SEARCH[k] && TILE_SEARCH[k].length > 2, k);
});

test("tools Monid listed earlier are remembered when today's list leaves them out", async () => {
  const { remember, mergeTools } = await import("../src/places.js");
  const { pathToFileURL } = await import("node:url");
  const { tmpdir } = await import("node:os");
  const file = pathToFileURL(`${tmpdir()}/pitstop-memory-${process.pid}.json`);
  const t = (provider: string, price: number) => ({ provider, endpoint: "/maps", price } as any);
  remember([t("litescrape", 0.00015), t("anyapi", 0.00045)], 1_000, file);
  const today = remember([t("anyapi", 0.00045)], 2_000, file);
  assert.deepEqual(today.map((x) => x.provider), ["anyapi", "litescrape"]);
  // a week later the old tool is forgotten
  const later = remember([t("anyapi", 0.00045)], 1_000 + 8 * 86_400_000, file);
  assert.deepEqual(later.map((x) => x.provider), ["anyapi"]);
  assert.deepEqual(mergeTools([t("a", 1), t("b", 1)], [t("b", 1), t("c", 1)]).map((x) => x.provider), ["a", "b", "c"]);
});

test("on the way: a stop ahead beats a nearer one behind", async () => {
  const { onTheWay, relative, bearing } = await import("../src/route.js");
  // Driving due north (0°) from Akure.
  const car = { lat: 7.25, lng: 5.2 };
  assert.ok(Math.abs(bearing(car.lat, car.lng, 7.26, 5.2) - 0) < 0.5);
  assert.ok(Math.abs(bearing(car.lat, car.lng, 7.25, 5.21) - 90) < 0.5);
  const ahead = { name: "Ahead", lat: 7.27, lng: 5.2005, distanceMeters: 2200, facts: [], source: {} as any };
  const behind = { name: "Behind", lat: 7.245, lng: 5.2, distanceMeters: 550, facts: [], source: {} as any };
  const side = { name: "Side", lat: 7.25, lng: 5.21, distanceMeters: 1100, facts: [], source: {} as any };
  const ranked = onTheWay([behind, side, ahead], car.lat, car.lng, 0);
  assert.equal(ranked[0]!.name, "Ahead");
  assert.equal(relative(car.lat, car.lng, 0, behind.lat, behind.lng).direction, "behind");
  assert.equal(relative(car.lat, car.lng, 0, side.lat, side.lng).direction, "to the side");
  // Heading wraps: 350° and 10° both count a stop due north as ahead.
  assert.equal(relative(car.lat, car.lng, 350, ahead.lat, ahead.lng).direction, "ahead");
  assert.equal(relative(car.lat, car.lng, 10, ahead.lat, ahead.lng).direction, "ahead");
});

test("the model sees direction and detour in its data", async () => {
  const s: Stop = { id: "s1", name: "A", distanceMeters: 900, direction: "ahead", detourMeters: 120, facts: [], source: { provider: "p", endpoint: "/e", fetchedAt: 0, sample: false } } as Stop;
  assert.match(dataBlock([s]), /ahead, detour 120 m/);
});

test("an unreachable Monid is a named NETWORK error, never a crash or made-up places", async () => {
  process.env.MONID_BASE_URL = "http://127.0.0.1:9"; // nothing listens on the discard port
  const { config } = await import("../src/config.js");
  const saved = { base: config.monid.baseURL, key: config.monid.apiKey };
  (config.monid as any).baseURL = "http://127.0.0.1:9";
  (config.monid as any).apiKey = saved.key || "test-key";
  const { discover, MonidError } = await import("../src/monid.js");
  await assert.rejects(discover("network failure probe " + Date.now(), () => {}), (e: unknown) => e instanceof MonidError && (e.code === "NETWORK" || e.code === "TIMEOUT"));
  (config.monid as any).baseURL = saved.base;
  (config.monid as any).apiKey = saved.key;
});

test("a search over the question's budget is refused before Monid is called", async () => {
  const { run, Budget, MonidError } = await import("../src/monid.js");
  const budget = new Budget(0.0001);
  let calledMonid = false;
  const realFetch = globalThis.fetch;
  globalThis.fetch = (async () => { calledMonid = true; throw new Error("should not be called"); }) as any;
  try {
    await assert.rejects(run("litescrape", "/google/maps", { q: "budget probe " + Date.now() }, budget, () => {}, 0.00015), (e: unknown) => e instanceof MonidError && e.code === "BUDGET");
    assert.equal(calledMonid, false);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("page furniture like a filter chip named \"All\" is never a place", () => {
  const out = normalise({ local_results: [
    { title: "All" },
    { title: "Rest Stop Oda Road", gps_coordinates: { latitude: 7.25, longitude: 5.2 } },
    { title: "Mama's Kitchen", address: "12 Oyemekun Rd, Akure" },
  ] }, AKURE.lat, AKURE.lng);
  assert.deepEqual(out.map((p) => p.name), ["Rest Stop Oda Road", "Mama's Kitchen"]);
});

test("a search whose results are all far away is recognised as searching the wrong place", async () => {
  const { wrongPlace } = await import("../src/places.js");
  const far = normalise({ local_results: [{ title: "Far", gps_coordinates: { latitude: 40.7, longitude: -74 } }] }, AKURE.lat, AKURE.lng);
  const mixed = normalise({ local_results: [{ title: "Far", gps_coordinates: { latitude: 40.7, longitude: -74 } }, { title: "Near", gps_coordinates: { latitude: 7.26, longitude: 5.21 } }] }, AKURE.lat, AKURE.lng);
  const near = (ps: typeof far) => ps.filter((p) => (p.distanceMeters ?? 0) <= 50_000);
  assert.equal(wrongPlace(far, near(far)), true);
  assert.equal(wrongPlace(mixed, near(mixed)), false);
  assert.equal(wrongPlace([], []), false, "nothing found is an honest empty answer, not a wrong place");
});

test("a rest search that finds nothing falls back to hotels, and says so", async () => {
  const { searchWithFallback } = await import("../src/pipeline.js");
  const { Budget } = await import("../src/monid.js");
  const asked: string[] = [];
  const traces: string[] = [];
  const fake = async (n: { search: string }) => { asked.push(n.search); return n.search === "hotel" ? [{ name: "Hotel" } as any] : []; };
  const out = await searchWithFallback({ kind: "rest", search: "rest stop" }, 7, 5, new Budget(0.05), (e: any) => traces.push(e.detail ?? ""), fake as any);
  assert.deepEqual(asked, ["rest stop", "hotel"]);
  assert.equal(out.length, 1);
  assert.ok(traces.some((t) => t.includes('searching "hotel" instead')));
  asked.length = 0;
  await searchWithFallback({ kind: "food", search: "restaurant" }, 7, 5, new Budget(0.05), () => {}, fake as any);
  assert.deepEqual(asked, ["restaurant"], "kinds without a fallback search once");
});

test("chargers and fuel must be what the map says they are", async () => {
  const { fitsKind } = await import("../src/places.js");
  assert.equal(fitsKind("charge", { category: "Electric vehicle charging station", facts: [] }), true);
  assert.equal(fitsKind("charge", { category: "Cell phone store", facts: ["phone accessories"] }), false);
  assert.equal(fitsKind("fuel", { category: "Gas station", facts: [] }), true);
  assert.equal(fitsKind("fuel", { category: "Restaurant", facts: [] }), false);
  assert.equal(fitsKind("food", { category: "Bakery", facts: [] }), true, "other kinds aren't checked");
  assert.equal(fitsKind("charge", { facts: [] }), true, "a tool with no categories is not punished");
});
