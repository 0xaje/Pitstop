# Progress

## Built
- Component library, exported spec and prompt (`npm run spec`).
- `android/core`: the safety compiler (R1 to R10), the streaming answer session on the official parser, the spoken summary and the instant first list. 25/25 tests pass.
- `android/app`: CarAppService (POI). Home grid, voice and typed ask, streamed answer, stop detail and problem screens. Car speed and compass, spoken answers, background prefetch, and the phone companion with its evidence log, session spend and labelled drive simulation.
- `server`: Nebius intent and streaming; the Monid client (discover, inspect, run, poll, budget, cache, in-flight sharing); tool memory and price-first choice; the place normaliser and its checks; "on the way" ranking; prefetch; the Rest fallback; SSE; labelled sample mode. 27/27 tests pass.

## Checked live on the head unit (19 Dec 2026)
Driven on Google's Desktop Head Unit from a Samsung Galaxy S22 Ultra (Android 16, Android Auto 18.1), with real keys, near Akure, Nigeria. Screenshots are in `docs/shots/`.

| What | Result |
|---|---|
| Tiles | Food, Coffee, Charge, Fuel, Rest and Groceries all returned real nearby places |
| Voice | The car's mic turned spoken audio into exactly "find me a quiet coffee shop nearby". Then the owner spoke live: "find me where to charge" and "find me supermarket" were heard exactly and answered |
| Spoken answer | "Five stops. First, A.M Joe Filling Station Isinigbo, 900 metres away." (logged; audio streams seen on the head unit) |
| Speed | After prefetch the first list showed 0.2 s after the tap, with the model's screen about 2 s later. Without a cache, a Monid search takes 6–16 s |
| Prefetch | Four searches in about 10 s for $0.0006. A tile tapped mid-prefetch joined it and answered in 3.5 s |
| On the way | Heading 0° put a stop 5.7 km ahead above one 1 km to the side |
| R5 with real car speed | At head unit speed 15 the detail drops to one line, "Park to see details" and Navigate. At speed 0 it expands. "Simulate parked" doesn't override real speed |
| Moving list cap | 5 rows while moving |
| Problem screens | No connection, Monid unreachable, over budget (Monid not called), location off (with Allow location) and search took too long |
| Navigate | Opened Google Maps with a route to the stop |
| Call (airplane mode on) | Opened the car's dialler with the stop's own number from Maps. The phone's call log shows no call. (No screenshot kept, because it shows a business's phone number.) |
| Night mode | The car's night theme applied to the stop list (the templates follow the host theme) |
| Screen sizes | 800×480 and 1280×720 (wide, beside Maps) |
| Monid spend | The wallet went from $10.99047 (after the first ~10 questions) to $10.98252 after all later tests: $0.008 for this round. Earlier spend was well under one cent |

## Bugs found live and fixed
- Missing `MAP_TEMPLATES` and `CAR_SPEED` permissions (crash).
- The map list needs a DistanceSpan on every row; a list without distances uses a plain list.
- The host refuses to swap template types within one screen; the moving detail is a pane.
- Head unit speed needs the sensors config (`-c config/default_sensors.ini`).
- "Simulate parked" hid real speed (R5). Simulation can now only add restrictions.
- Parallel searches chose different Monid tools, and one found nothing. Fixed with one shared choice, merged discovery, a 7-day memory and price-first ranking.
- A Rest search showed a filter chip named "All" as a place. Results with no position and no address are now dropped.
- A Food search once returned 20 places all over 50 km away and showed "nothing found". Now that result is forgotten and the search runs once more.
- The server waited up to 120 s for a search, but the app gives up at 90 s, so a slow search showed "Can't reach Pitstop". The search limit is now 30 s, so the right screen shows.
- Google's voice engine froze a tap ("isn't responding"). All speech now runs off the tap thread.
- Charge and Fuel now keep only places whose map category says charger or fuel station.
- The model claimed "restroom" for hotels. The prompt now forbids amenities that aren't in the data, and the model is told when a fallback ran.

## Not tested live
- A real car.

## Submitted (20 Dec 2026)
- Demo video: https://youtu.be/U3MLqsCnYlI
- Entered on burnthechat.com in the Wildcard track, with Best Use of Monid and Leaderboard, and shared publicly on X.
- The server is not hosted online: the demo runs the server on the laptop, reached by the phone through `adb reverse`.
