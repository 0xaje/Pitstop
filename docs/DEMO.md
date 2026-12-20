# Demo video

**Watch it:** https://youtu.be/U3MLqsCnYlI

About 80 seconds, 1920×1080. Car screen (Android Auto Desktop Head Unit) on the left, the phone on the right, with captions, narration in the phone's Google voice, and music. Recorded live on 19 Dec 2026 in Akure, Nigeria. No car was used.

To rebuild it, run `python fire.py` and then `python build.py` inside the `video/` folder. The raw takes are not in this repository.

| Time | Part | What is on screen |
|---|---|---|
| 0:00 | The problem | "In a car, you can't read paragraphs. And assistants often guess, or say they found nothing." |
| 0:07 | What Pitstop is | Pitstop's home screen in the car, the evidence log on the phone |
| 0:12 | A real test | A general assistant is asked "Find me an EV charging station near me" and finds nothing, even after a broader search |
| 0:23 | Same question, Pitstop | Asked by voice through Pitstop's own search bar: four EV chargers, read aloud. About 7 seconds of loading is cut, and the caption says so |
| 0:35 | How it works | You ask → Monid live places → Nebius writes OpenUI Lang → the safety compiler decides what a driver may see |
| 0:46 | Parked and moving | Full SOLARGRID details while parked; one line and Navigate once the car's speed sensor reports movement (rule R5); details again when parked |
| 0:57 | Tile and Navigate | Fuel tile: real stations in about two seconds (prefetched). Navigate opens Google Maps with a route |
| 1:08 | Problem screens | No internet, maps unreachable, slow search, over budget, location off |
| 1:14 | Close | Pitstop, "Ask the car, get a screen you can tap", built with OpenUI, Monid, Nebius and Android for Cars |

## Fairness

- The general assistant's answers are shown uncut and word for word, from the same place and the same evening.
- Nothing is staged: every list, distance and route comes from live Monid data at recording time.
- The only edit inside a clip is the shortened wait, which the caption states.
