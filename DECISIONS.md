# Decisions

1. **Wildcard track, Desktop Head Unit on a real phone.** No car is available. The rules allow it, and the video will say exactly what the setup is.
2. **Official parser, not a port.** The car uses `com.openui:openui-lang:1.3.0` from Maven Central; the server uses `@openuidev/lang-core` 1.3.1. One library definition feeds both.
3. **Car App Library templates, not Compose.** Android Auto doesn't allow custom drawing, so OpenUI compiles to templates. This follows the precedent of OpenUI Channels.
4. **The safety compiler is code in a pure-JVM module.** It can be unit-tested and gives the same result every time. The model can't get around it.
5. **Ids, not names.** The model only places stop ids, as Nebius's cookbook recommends. Names, numbers and actions come from data.
6. **No digits in model text (R3).** This is the simplest rule that stops invented prices, times and distances.
7. **No travel-time estimates.** Distance is straight-line, computed from coordinates. ETA is shown only when a tool supplies it.
8. **Monid discover at run time, with an allowlist.** Monid finds the tools, and we decide which ones are fit to show a driver. There's an env override to pin one tool.
9. **Sample mode when a key is missing, always labelled.** The whole loop can be tested without spending, and nothing fake looks real.
10. **Port 8797.** Port 8787 was already in use by another program on the dev laptop.
11. **The row tap opens detail; navigate and call live in the detail pane.** This keeps one predictable tap target per row and makes R5 visible.
12. **Simulation can only make Pitstop stricter.** A sticky "simulate parked" once hid real car speed, which broke R5. Now real speed always wins; simulation can only add "moving".
13. **One Monid tool choice per hour, remembered for 7 days, cheapest first.** Discover returns a different list each call, so parallel searches once chose different tools and one found nothing. Merging two discover queries with a 7-day memory, ranking by exact price, and sharing one choice fixed that.
14. **A ~550 m search grid.** Searches are centred on a rounded position, so asking again a street away is a free cache hit instead of a new paid search.
15. **Prefetch the four commonest tiles.** Monid is the slow step (6–16 s). Four background searches cost about $0.0006 and make the tiles answer at once.
16. **The first list is written by code, then replaced by the model.** The car shows the nearest stops immediately, as OpenUI Lang that passes the same compiler, so speed never bypasses safety.
17. **Spoken text comes from data, never from the model.** The sentence is built in `Spoken.kt` from the compiled screen and the stops, so it can't say a number the screen doesn't show.
18. **Ask the car for permission, not the driver's phone.** "Allow location" uses the Car App Library's own permission request.
19. **Bad results are thrown out, not shown.** A result with no position and no address isn't a place. If every result is over 50 km away, the tool ignored the position; Pitstop forgets that result and searches once more.
20. **Rest falls back to hotels, and says so.** Around Akure a "rest stop" search sometimes finds nothing. The model is told the list is hotels and must title it that way.
21. **Call is tested in airplane mode.** Every test number belongs to a real business, so Call was pressed only with the phone in airplane mode. It opens the car's dialler with the number filled in; no call can go out.
