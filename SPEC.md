# Pitstop: specification

## Product
An Android Auto (POI category) app. The driver asks for a stop, by category tile or in their own words, and gets one tappable car screen built from live place data.

## Components (OpenUI Lang): `server/src/library.ts`, the single source of truth
| Component | Car template | Notes |
|---|---|---|
| `Screen(answer)` | root | holds exactly one answer |
| `StopList(title, rows: StopRow[])` | PlaceListMapTemplate | host draws the map and pins |
| `StopRow(stop, reason?, primary?)` | Row | `stop` is an id like `s2`; `primary` ∈ navigate/call/details |
| `StopDetail(stop, highlights?)` | PaneTemplate | parked only (R5) |
| `Categories(title, items: Category[])` | GridTemplate | |
| `Category(kind)` | GridItem | food, coffee, charge, fuel, rest, groceries |
| `Notice(title, text)` | MessageTemplate | |

`npm run spec` writes `shared/pitstop.spec.json` (loaded by the app through `Library.fromJson`) and `shared/system-prompt.txt`.

## Server API
- `GET /api/health`: text status (live or sample per half, and the Monid wallet balance when live).
- `POST /api/ask` `{query, lat, lng, moving, rowCap, kind?, heading?}` returns `text/event-stream` with `data:` JSON frames. `kind` (food, coffee, charge, fuel, rest, groceries) is sent by a tile: the search is fixed and the intent call is skipped. `heading` (0–360°) is sent only while moving and turns on "on the way" ranking.
  - `{"type":"trace","step","detail","costUsd?"}`: one per pipeline step (`model.intent`, `monid.discover|inspect|select|run|poll|filter|fallback|normalise|budget|error`, `route`, `model.answer`)
  - `{"type":"stops","stops":[Stop]}`: sent once, before any OpenUI. A Stop may carry `direction` ("ahead", "to the side", "behind") and `detourMeters` while moving
  - `{"type":"delta","delta"}`: OpenUI Lang text, one statement per line
  - `{"type":"error","code","message"}` or `{"type":"done"}`: ends the stream. Codes: NETWORK, TIMEOUT, RATE_LIMITED, BUDGET, MAX_COST_EXCEEDED, INSUFFICIENT_BALANCE, UNAUTHORIZED, FORBIDDEN, NO_TOOL, EMPTY
- `POST /api/prefetch` `{lat, lng, kinds?}` runs the tile searches (default food, coffee, fuel, charge) into the cache and returns `{kinds: [{kind, places, error?}], costUsd, ms}`.

## Monid usage
discover with two queries, merged with the tools seen in the last 7 days (`server/.cache/discovered.json`), allowlisted and under `MONID_MAX_COST_PER_CALL` → inspect (cached for one hour), skipping tools that can't search around a position → rank by exact price, then speed → one choice shared by every search for an hour → input built from the tool's schema, centred on a ~550 m grid so nearby asks share a cached result → refuse before calling if the listed price exceeds what's left of `MONID_BUDGET_PER_QUESTION` → run with `maxCost`, handling 200 and 202 + polling; an identical run already in flight is joined, not repeated → normalise into Stops, dropping results with no position and no address, and results over 50 km away (all of them far: forget the result and search once more) → Rest falls back to hotels when nothing is found. Pin a tool with `MONID_PLACE_TOOL=provider/endpoint`.

## Safety rules
R1 to R10 are listed in README.md and implemented in `android/core/.../SafetyCompiler.kt`, with one test per rule.

## Car behaviour
- Redraws are throttled to at most one per second.
- The loading title shows the current backend step.
- A change in driving state recompiles the same answer (a parked detail becomes one line, "Park to see details" and Navigate when the car moves).
- Moving = car speed (or GPS speed) above 2 m/s, or the phone's labelled "simulate moving". "Simulate parked" never overrides real speed.
- When stops arrive, the nearest three show at once as a code-written OpenUI program through the same compiler; the model's screen replaces it once it has as many rows, or when it finishes.
- A spoken summary, built by code from data, is read aloud when the answer is done (`android/core/.../Spoken.kt`).
- On open and when the car moves to a new grid cell (at most every 30 minutes per cell), the app calls `/api/prefetch`.
