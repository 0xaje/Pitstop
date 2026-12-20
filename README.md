# Pitstop

**Ask the car, get a screen you can tap.**

Pitstop is an Android Auto assistant for finding a stop on the road: food, coffee, a charger, fuel, a rest. You ask, and the model answers with a car screen written in [OpenUI Lang](https://github.com/thesysdev/openui). Pitstop compiles that screen into Android Auto's own templates. The model chooses and arranges the stops. **Code decides what the driver is allowed to see.** Every place, number and price comes from live data through [Monid](https://monid.ai), never from the model.

Built for Burn The Chat 2026 (Wildcard track).

```
 driver ──ask──▶ car app ──▶ Pitstop server
                                 │ 1. intent      Nebius Token Factory (JSON, zod-checked)
                                 │ 2. live places Monid: discover → inspect → run (cost-capped)
                                 │ 3. the screen  Nebius streams OpenUI Lang, stop ids only
                 car app ◀─SSE───┘
   official openui-lang parser → driver-safety compiler → ListTemplate / PaneTemplate / GridTemplate / MessageTemplate
```

## Why it's built this way

A car screen is not a chat window. Android Auto allows only a fixed set of templates, limits how many rows can show while moving, and limits how often a screen may refresh. So Pitstop:

- **Uses OpenUI Lang as the contract.** One component library (`server/src/library.ts`) produces both the model's system prompt (lang-core's `library.prompt()`) and the spec the car loads into the official Kotlin parser (`com.openui:openui-lang`). The model and the car share one vocabulary.
- **Puts a deterministic safety compiler between the model and the driver** (`android/core`). It applies ten numbered rules and logs every decision it makes:

  | Rule | What it does |
  |---|---|
  | R1 | Rows beyond the host limit (and never more than 5 while moving) are dropped |
  | R2 | A stop id that isn't in the live data is dropped: the model can't invent places |
  | R3 | Text the model wrote may not contain digits. Numbers come only from data |
  | R4 | Text is trimmed harder while moving |
  | R5 | Detail panes only while parked; moving shows one row and "Park to see details" |
  | R6 | A highlight that isn't in the stop's own data is dropped |
  | R7 | Components the car can't place safely are dropped |
  | R8 | A stop is listed once |
  | R9 | If nothing is safe to show, the driver gets a plain notice |
  | R10 | Navigate and call actions are built from data, never from model text |

- **Streams, within the car's limits.** The answer is parsed on every chunk, and the car redraws at most once a second.
- **Shows its evidence.** The phone companion app shows each Monid call and its cost (this answer and the whole session), the OpenUI Lang the model wrote, every rule the compiler applied, and every line Pitstop said aloud.

## What the driver gets

- **Six tiles and free speech.** Food, Coffee, Charge, Fuel, Rest and Groceries run a fixed search with no model call for intent. **Ask** opens the car's own search screen; its mic button uses the car's voice input, so the driver can just say "find me a quiet coffee shop nearby".
- **A spoken answer.** Pitstop reads a short summary aloud ("Five stops. First, A.M Joe Filling Station, 900 metres away."). The sentence is built by code from the same data as the screen, never from model text, and it ducks music rather than stopping it. It uses Google's clearest installed voice when the phone has it. It can be turned off on the phone.
- **Answers in about a second when it counts.** When Pitstop opens, it fetches Food, Coffee, Fuel and Charge around the car in the background (four Monid searches, about $0.0006). A tile tapped after that shows the nearest three stops at once, written by code and run through the same compiler, and the model's screen replaces them about two seconds later. A tile tapped while that search is still running joins it instead of paying twice.
- **Stops on the way.** While moving, Pitstop uses the car's compass (or GPS bearing) to rank stops by detour, not straight-line distance, and marks each one "ahead", "to the side" or "behind".
- **Clear problem screens.** No connection, Monid unreachable, a slow search, over the search budget, location off (with an **Allow location** button), and no results each get their own plain screen. Each says what happened and offers Try again only when trying again can help.
- **Honest fallbacks.** If a Rest search finds no rest stops, Pitstop says so and looks for hotels instead, and the model is told to title the list as what it really is. A map result with no position and no address (page furniture such as a filter chip) is never shown as a place. A search that ignored the car's position and returned places hundreds of kilometres away is thrown out and run once more.

The approach of rendering OpenUI onto a host that only accepts fixed templates follows OpenUI's own Channels renderer (for Slack, Teams and others). Pitstop applies the same idea to a host where the limits exist for safety.

## Run it

Requirements: Node 22+, JDK 17+ (Android Studio's bundled JBR works), the Android SDK with the Desktop Head Unit, and a phone with Android Auto.

```powershell
copy .env.example .env   # then add your own NEBIUS_API_KEY and MONID_API_KEY
cd server; npm install; npm run spec; npm start
```

```powershell
cd android; .\gradlew :core:test :app:installDebug
adb reverse tcp:8797 tcp:8797
```

On the phone, open Android Auto's developer settings, choose **Start head unit server**, then run `desktop-head-unit.exe` on the laptop after `adb forward tcp:5277 tcp:5277`.

**Without keys**, Pitstop still runs end to end on labelled sample data. Every sample stop is marked as sample, the car titles the screen "Sample data", and the evidence log says which step was a stand-in. Sample data is never presented as live.

## Tests

- `android/core`: 25 JVM tests (`.\gradlew :core:test`). They drive every safety rule through the real parser with the real exported spec, plus the spoken summary, the instant first list and the direction line.
- `server`: 27 tests (`npm test`). They cover place normalisation (three real Monid map tools), tool choice and its 7-day memory, price-first ranking, schema-driven inputs, the search grid, tile searches, the Rest fallback, the charger and fuel category check, "on the way" ranking, the wrong-place check, network and budget errors (the budget test proves Monid is never called), fence stripping and parsing with lang-core.

## Demo video

The demo (about 80 seconds) is real footage: the Desktop Head Unit's car screen on the left and the phone on the right, recorded in Akure, Nigeria on 19 Dec 2026. Where a wait is shortened, a caption says so. Its outline is in [docs/DEMO.md](docs/DEMO.md).

`video/` holds the scripts that made it:

- `fire.py` draws the moving fire background from scratch in code.
- `build.py` cuts the takes and adds the captions and the narration.
- `narration.txt` holds the spoken lines.

The narration is the phone's own Google voice, written to files by a helper (`NarrationReceiver`) that exists only in debug builds, never in the app itself. The raw recordings, music and fonts are not in this repository.

## Honest limits

- Tested on Google's Desktop Head Unit 2.0 driven by a real phone (Samsung Galaxy S22 Ultra, Android 16, Android Auto 18.1), not in a car. The app supports Android 8.0 (API 26) and up and uses the Android for Cars App Library 1.8.0. The head unit's speed, compass and voice input were used for the driving and voice tests, at 800×480 and 1280×720.
- The driving state comes from the car's speed sensor, otherwise the phone's GPS speed. The phone app can also simulate driving for a stationary demo; it is always labelled, and it can only make Pitstop stricter: real speed always wins over "simulate parked".
- Call was pressed live with the phone in airplane mode: it opened the car's dialler with the stop's number filled in, and no call was placed. Navigate was pressed live and opened Google Maps with a route.
- Live place coverage depends on the tools in Monid's catalogue at the time of the request. When none is available, Pitstop says so instead of guessing.

## Credits

- [OpenUI](https://github.com/thesysdev/openui) (`@openuidev/lang-core`, `com.openui:openui-lang`) by Thesys, MIT.
- [Monid](https://monid.ai) for live tool discovery and runs.
- [Nebius Token Factory](https://tokenfactory.nebius.com) for the model.
- [Android for Cars App Library](https://developer.android.com/training/cars), Apache 2.0.
- Category icons from Google's Material Symbols, Apache 2.0.
