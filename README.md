# Pitstop

**Ask the car, get a screen you can tap.**

Pitstop is an Android Auto assistant for finding your next stop on the road: food, coffee, an EV charger, fuel, a place to rest, or groceries. You tap a tile or say what you need. An AI model answers by writing a car screen in [OpenUI Lang](https://www.openui.com/docs/openui-lang), and Pitstop compiles that screen into Android Auto's own templates. **The model chooses. Code decides what the driver may see.** Every place, number and price comes from live data through [Monid](https://monid.ai), never from the model.

Built for **[Burn The Chat 2026](https://www.burnthechat.com)**, the OpenUI buildathon, in the **Wildcard** track ("Playing with Fire"), and entered for **Best Use of Monid**.

- **Demo video:** https://youtu.be/U3MLqsCnYlI
- **Video outline:** [docs/DEMO.md](docs/DEMO.md)
- **Landing page:** [web/index.html](web/index.html) (open it in a browser)

---

## Contents

- [The problem](#the-problem)
- [What the driver gets](#what-the-driver-gets)
- [How it works](#how-it-works)
- [Built with the buildathon's partners](#built-with-the-buildathons-partners)
- [The safety compiler](#the-safety-compiler)
- [Tech stack](#tech-stack)
- [Project structure](#project-structure)
- [Run it locally](#run-it-locally)
- [Configuration](#configuration)
- [Tests](#tests)
- [Tested on, and honest limits](#tested-on-and-honest-limits)
- [Documentation](#documentation)
- [Credits](#credits)
- [License](#license)

---

## The problem

A car is the worst place for a chatbot. A driver can't read paragraphs, and an assistant that doesn't know often guesses, or says it found nothing.

In our demo, recorded in Akure, Nigeria, a general assistant was asked for an EV charger nearby. It found none, even after a broader search. Pitstop, asked the same question in the same place, found four chargers, showed them on the car screen and read the answer aloud.

Android Auto also has strict rules for any app on a car screen. It allows only a fixed set of templates, a limited number of rows while moving, and a limited refresh rate. Free-form AI output can't go straight onto that screen. Pitstop is built around those limits.

## What the driver gets

- **Six tiles and free speech.** Food, Coffee, Charge, Fuel, Rest and Groceries run a fixed search with no model call for intent. **Ask** opens the car's own search screen. Its mic uses the car's voice input, so the driver can just say "find me a quiet coffee shop nearby".
- **A spoken answer.** Pitstop reads a short summary aloud ("Five stops. First, A.M Joe Filling Station, 900 metres away."). Code builds the sentence from the same data as the screen, never from model text. It lowers music rather than stopping it, uses the phone's clearest installed Google voice, and can be turned off on the phone.
- **Instant answers after a background fetch.** When Pitstop opens, it fetches Food, Coffee, Fuel and Charge around the car in the background: four Monid searches for about $0.0006. A tile tapped after that shows the nearest three stops in about 0.2 seconds. Those rows are written by code and pass through the same safety compiler. The model's screen replaces them about two seconds later. A tile tapped while that search is still running joins it instead of paying twice.
- **Stops on the way.** While moving, Pitstop uses the car's compass (or GPS bearing) to rank stops by detour, not straight-line distance, and marks each one "ahead", "to the side" or "behind".
- **One-tap actions.** Navigate opens Google Maps with a route. Call opens the car's dialler with the stop's number. Both are built from the stop's own data.
- **Clear problem screens.** Each problem gets its own plain screen:
  - no connection
  - Monid unreachable
  - a search that took too long (stopped at 30 seconds)
  - over the search budget
  - location off, with an **Allow location** button
  - no results

  Each screen says what happened, and offers Try again only when trying again can help.
- **Honest fallbacks.** If a Rest search finds no rest stops, Pitstop searches hotels and the list says so. Results with no position and no address are never shown as places. A search that ignored the car's position, returning places over 50 km away, is thrown out and run once more.
- **Evidence on the phone.** The phone companion app shows:
  - each Monid call and its cost (this answer and the whole session)
  - the OpenUI Lang the model wrote
  - every safety rule applied
  - every line Pitstop said aloud

## How it works

```
 driver ──ask──▶ car app ──▶ Pitstop server
                                 │ 1. intent      Nebius Token Factory (JSON, checked by a schema)
                                 │ 2. live places Monid: discover → inspect → run (cost-capped)
                                 │ 3. the screen  Nebius streams OpenUI Lang, using stop ids only
                 car app ◀─SSE───┘
   official OpenUI Kotlin parser → safety compiler → Android Auto templates
   (PlaceListMapTemplate · PaneTemplate · GridTemplate · MessageTemplate)
```

1. **Understand.** A model on Nebius Token Factory turns the question into one or two place searches, as JSON checked by a schema. Tiles skip this step.
2. **Find live places.** Monid finds a map tool, Pitstop keeps only allowlisted tools under a cost cap, reads the tool's inputs, and searches around the car.
3. **Write the screen.** The model streams OpenUI Lang that places stops by id only, for example `StopRow("s2", "fast charger")`. The app fills in names, distances and ratings from the data.
4. **Compile for the car.** The official OpenUI Kotlin parser reads each chunk as it streams in. The safety compiler turns it into Android Auto templates and redraws at most once a second.

## Built with the buildathon's partners

Burn The Chat is the OpenUI buildathon (OpenUI is made by Thesys), with Monid as the bonus-award sponsor and Nebius as the credits partner. Each one does a job in Pitstop that nothing else in the stack does.

### OpenUI by Thesys: the screen format (host)

[OpenUI](https://www.openui.com) lets an AI answer with real UI instead of a wall of text. The model writes OpenUI Lang, a compact language for interfaces, and a renderer draws it.

Why it matters for Pitstop:
- **One vocabulary for the model and the car.** One component library (`server/src/library.ts`) produces both the model's system prompt (through `@openuidev/lang-core`'s `library.prompt()`) and the spec the car loads into the official Kotlin parser (`com.openui:openui-lang`). The two can't drift apart.
- **Streaming.** The car parses OpenUI Lang chunk by chunk, so the screen builds while the model is still writing.
- **A format code can check.** Because the answer is structured, not prose, a compiler can inspect every component and every stop id before the driver sees anything. That is what makes the safety rules possible.
- **A proven pattern.** Rendering OpenUI onto a host that only accepts fixed templates follows OpenUI's own Channels renderer (Slack, Teams and others). Pitstop applies the same idea to a host whose limits exist for safety.

### Monid: live places (Best Use of Monid)

[Monid](https://monid.ai) gives AI apps one wallet and one API for many data tools, found at run time.

Why it matters for Pitstop:
- **Live data is the product.** A driver needs places that exist now, near the car. Monid supplies them from live Google Maps results, so the model never has to remember or invent a place.
- **Discovery at run time.** Pitstop asks Monid's discover for map tools, inspects each schema, skips tools that can't search around a position, and ranks the rest by exact price, then speed. The choice is shared for an hour and remembered for 7 days.
- **Inputs from the tool's own schema**, centred on a ~550 m grid so nearby asks share a cached result.
- **Cost you can see and cap.** Each question has a budget. A search whose listed price exceeds what's left is refused before Monid is called, and the car says so. Identical searches already running are joined, not repeated. Every call's cost shows on the phone.
- **Real numbers.** A search costs $0.00015. The second, larger round of live tests on 19 December 2026 cost $0.008 in total.

### Nebius Token Factory: the model (credits partner)

[Nebius Token Factory](https://tokenfactory.nebius.com) runs open models behind an OpenAI-compatible API.

Why it matters for Pitstop:
- **It writes the screen.** The default model, DeepSeek V4.1 Flash, turns a question into searches and then streams the OpenUI Lang answer fast enough for a car.
- **Ids, not names.** Following Nebius's cookbook advice, the model places only stop ids. Names, numbers and actions come from data.
- **Swappable.** Any Token Factory model can be set with `NEBIUS_MODEL`.

### Android for Cars App Library: the car screen

Google's [Android for Cars App Library](https://developer.android.com/training/cars) is the official way to put an app on Android Auto. Pitstop is a POI (points of interest) app, so it gets map lists, detail panes, grids and notices, and the car keeps control of what is safe to show.

## The safety compiler

A deterministic compiler in `android/core` sits between the model and the driver. It applies ten numbered rules, logs every decision, and has a test for each rule.

| Rule | What it does |
|---|---|
| R1 | Rows beyond the host's limit are dropped, and never more than 5 while moving |
| R2 | A stop id that isn't in the live data is dropped: the model can't invent places |
| R3 | Text the model wrote may not contain digits. Numbers come only from data |
| R4 | Text is trimmed harder while moving |
| R5 | Detail panes only while parked. Moving shows one row and "Park to see details" |
| R6 | A highlight that isn't in the stop's own data is dropped |
| R7 | Components the car can't place safely are dropped |
| R8 | A stop is listed once |
| R9 | If nothing is safe to show, the driver gets a plain notice |
| R10 | Navigate and call are built from data, never from model text |

Even the instant first list is OpenUI Lang, written by code and run through the same compiler, so a fast answer never skips the rules.

## Tech stack

| Part | Technology |
|---|---|
| Car app | Kotlin, Android for Cars App Library 1.8.0 (`androidx.car.app`), POI category |
| UI format | OpenUI Lang: `com.openui:openui-lang` 1.3.0 (car), `@openuidev/lang-core` 1.3.1 (server) |
| Safety compiler | Pure Kotlin/JVM module (`android/core`), unit-tested with JUnit |
| Server | Node.js 22+, TypeScript, run with `tsx`; no web framework |
| Model | Nebius Token Factory through the `openai` client; replies checked with `zod` |
| Live places | Monid (discover → inspect → run, with polling and cost caps) |
| Voice | The car's own voice input; Android TextToSpeech with Google's voice for answers |
| Build | Gradle 9 with Android Gradle Plugin 9, compile SDK 37, min SDK 26 (Android 8.0) |
| Test rig | Android Auto Desktop Head Unit 2.0, driven by a real phone |

## Project structure

```
android/
  core/      Pure-Kotlin: OpenUI answer session, safety compiler, spoken summary, instant list (+ tests)
  app/       The Android Auto app: car screens, car sensors, voice, prefetch, phone companion
server/
  src/       Pitstop server: Nebius intent and streaming, Monid client, place checks, SSE API
  test/      Server tests
  scripts/   Small tools (e.g. one live search probe)
shared/      Generated from server/src/library.ts: the car's spec and the model's prompt. Don't edit by hand
web/         Landing page
docs/        Demo outline and screenshots
video/       Scripts that built the demo video (fire background, cuts, captions, narration text)
```

## Run it locally

Pitstop isn't hosted online. Everything runs on your own computer, and you can stop at whichever level suits you.

### 1. Just look (nothing to install)

- Watch the demo: https://youtu.be/U3MLqsCnYlI
- Browse the screenshots in [docs/shots/](docs/shots/).
- Open [web/index.html](web/index.html) in a browser for the full walkthrough.

### 2. Run the server (no phone, no keys needed)

This shows the whole pipeline (intent, places, OpenUI Lang) answering a question. Needs **Node 22+**.

```bash
git clone https://github.com/0xaje/Pitstop.git
cd Pitstop/server
npm install
npm run spec
npm start
```

The server starts on `http://127.0.0.1:8797`. Then, in a second terminal, ask it something:

```bash
curl -N -X POST http://127.0.0.1:8797/api/ask -H "content-type: application/json" -d "{\"query\":\"coffee nearby\",\"lat\":7.25,\"lng\":5.19,\"moving\":false,\"rowCap\":6}"
```

(On Windows, use `curl.exe` in PowerShell.) You'll see the answer stream back: trace steps, the stops, then the OpenUI Lang screen line by line.

Without keys, every place is **labelled sample data** and a simple stand-in writes the OpenUI Lang. To use live places and the real model, add your own keys:

```bash
cp .env.example .env      # Windows: copy .env.example .env
# then set NEBIUS_API_KEY (https://tokenfactory.nebius.com)
# and MONID_API_KEY (https://app.monid.ai/access/api-keys) in .env
```

Restart the server, and `curl http://127.0.0.1:8797/api/health` shows `places live (Monid)` and the model's name instead of `SAMPLE`.

### 3. Run it on a car screen (phone + laptop)

This is how the demo was recorded. You need:
- an Android phone (Android 8.0 or later) with Android Auto
- a USB cable or Wi-Fi debugging
- **JDK 17+** (Android Studio's bundled JBR works)
- the **Android SDK** with Platform-Tools (`adb`) and the **Android Auto Desktop Head Unit**. Install it in Android Studio: SDK Manager → SDK Tools → "Android Auto Desktop Head Unit Emulator".

Steps:

1. **Start the server** as in level 2, on the same computer.
2. **Turn on Android Auto developer mode** on the phone:
   1. Open Android Auto's settings.
   2. Tap **Version** ten times.
   3. In the ⋮ menu, open **Developer settings** and turn on **Unknown sources**.
3. **Install the app** with the phone connected by `adb`:
   ```bash
   cd android
   ./gradlew :core:test :app:installDebug      # Windows: .\gradlew ...
   adb reverse tcp:8797 tcp:8797
   ```
   `adb reverse` lets the phone reach the server on your computer as `127.0.0.1:8797`.
4. **Open the car screen.**
   1. In Android Auto's ⋮ menu on the phone, choose **Start head unit server**.
   2. On the computer, run the following from the SDK's `extras/google/auto` folder:
      ```bash
      adb forward tcp:5277 tcp:5277
      desktop-head-unit -c config/default_sensors.ini
      ```
   The sensors config gives the head unit a speed and compass, so you can test driving. Type `speed 15` in the head unit's console to "drive", and `speed 0` to park.
5. **Open Pitstop** from the car screen's app list. The phone's Pitstop app shows the evidence log, the spend, and the labelled drive simulation.

## Configuration

All settings live in `.env` (never committed). See [.env.example](.env.example).

| Setting | Default | What it does |
|---|---|---|
| `NEBIUS_API_KEY` | none | Nebius Token Factory key. Without it, the model half runs on sample data |
| `NEBIUS_MODEL` | `deepseek-ai/DeepSeek-V4.1-Flash-1017` | Any Token Factory model id |
| `MONID_API_KEY` | none | Monid key. Without it, places are labelled sample data |
| `MONID_MAX_COST_PER_CALL` | `0.02` | Hard cap per Monid call, in USD |
| `MONID_BUDGET_PER_QUESTION` | `0.05` | Hard cap for all Monid calls behind one question, in USD |
| `MONID_RUN_TIMEOUT_MS` | `30000` | How long a search may take before the car shows "Search took too long" |
| `MONID_PLACE_TOOL` | none | Pin one Monid tool as `provider/endpoint` instead of discovering |
| `PORT` | `8797` | Server port |
| `OPENUI_TELEMETRY_DISABLED` | `1` | Opts out of lang-core telemetry |

## Tests

- **`android/core`: 25 JVM tests** (`.\gradlew :core:test`). They drive every safety rule through the real parser with the real exported spec, plus the spoken summary, the instant first list and the direction line.
- **`server`: 27 tests** (`npm test`). They cover:
  - place clean-up for three real Monid map tools
  - tool choice and its 7-day memory, and price-first ranking
  - schema-driven inputs, the search grid and tile searches
  - the Rest fallback, and the charger and fuel category check
  - "on the way" ranking and the wrong-place check
  - network and budget errors (the budget test proves Monid is never called)
  - stripping code fences, and parsing with lang-core

## Tested on, and honest limits

- **Tested on Google's Desktop Head Unit 2.0, driven by a real phone, not in a car.** The phone was a Samsung Galaxy S22 Ultra on Android 16 with Android Auto 18.1. The head unit's speed, compass and voice input were used for the driving and voice tests, at 800×480 and 1280×720.
- **The app supports Android 8.0 (API 26) and up.**
- **Driving state** comes from the car's speed sensor, otherwise the phone's GPS speed (moving means above 2 m/s). The phone app can also simulate driving for a stationary demo. It is always labelled, and it can only make Pitstop stricter: real speed always wins over "simulate parked".
- **Call** was pressed live with the phone in airplane mode. It opened the car's dialler with the stop's number filled in, and no call was placed. Navigate was pressed live and opened Google Maps with a route.
- **Place coverage** depends on the tools in Monid's catalogue at the time of the request. When none is available, Pitstop says so instead of guessing.
- **The demo video** is real footage from the head unit and the phone. One loading wait is shortened, and a caption says so.

## Documentation

| File | What's in it |
|---|---|
| [SPEC.md](SPEC.md) | Components, server API, Monid flow, car behaviour |
| [DECISIONS.md](DECISIONS.md) | Why each design choice was made |
| [PROGRESS.md](PROGRESS.md) | What was built, what was checked live, and bugs found and fixed |
| [docs/DEMO.md](docs/DEMO.md) | The demo video, part by part |

### Demo video scripts

`video/` holds the scripts that made the demo video:

- `fire.py` draws the moving fire background from scratch in code.
- `build.py` cuts the takes and adds the captions, the narration and the music.
- `narration.txt` holds the spoken lines.

The narration is the phone's own Google voice, written to files by a helper (`NarrationReceiver`) that exists only in debug builds, never in the app itself. The raw recordings, music and fonts are not in this repository.

## Credits

- **[OpenUI](https://github.com/thesysdev/openui)** by Thesys (`@openuidev/lang-core`, `com.openui:openui-lang`), MIT. Burn The Chat is OpenUI's buildathon.
- **[Monid](https://monid.ai)**: live tool discovery and cost-capped runs.
- **[Nebius Token Factory](https://tokenfactory.nebius.com)**: the model.
- **[Android for Cars App Library](https://developer.android.com/training/cars)**, Apache 2.0.
- Category icons from Google's **Material Symbols**, Apache 2.0.
- Demo music: "Mysterious Bass Pulse" from Mixkit (used in the video only, not in this repository).

## License

MIT. See [LICENSE](LICENSE).
