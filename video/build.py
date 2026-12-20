"""Builds the Pitstop demo video from the raw takes: car screen and phone side by side, captions,
Google-voice narration and background music, over a moving fire background (fire.py -> bg.mp4).
Run from this folder: python fire.py && python build.py
Needs the raw takes in raw/, the narration WAVs in narration/, music.wav, and these Windows fonts copied
into fonts/: segoeui.ttf, seguisb.ttf, segoeuib.ttf, impact.ttf (none are in the repository).

Every clip is real footage from the head unit and the phone, recorded 19 Dec 2026. Where waiting
time is cut, a caption says so.
"""
import os, subprocess, json

W, H, FPS = 1920, 1080, 30
INK, PAPER, GOLD, EMBER, ASH = "0x140d0a", "0xfff3e1", "0xffc531", "0xe2241b", "0x5b4a42"
RAW = "raw"
TMP = "build"; os.makedirs(TMP, exist_ok=True)
F_REG, F_SEMI, F_BOLD, F_DISP = "fonts/segoeui.ttf", "fonts/seguisb.ttf", "fonts/segoeuib.ttf", "fonts/impact.ttf"
MUSIC = "music.wav"            # the owner's chosen track (Mixkit), looped under the voice
BG_AT = [0.0]                  # where in bg.mp4 the next segment starts, so the fire runs on unbroken

# Phone clips start a few hundredths of a second after the car clip; phone2 of take 2 starts 170.645 s in.
def phone_at(take, t):
    if take == "take2":
        return ("take2-phone1.mp4", t - 0.080) if t < 170.5 else ("take2-phone2.mp4", t - 170.645)
    return (f"{take}-phone1.mp4", t - {"take3": 0.096, "take4": 0.109}[take])

def run(args):
    r = subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *args], capture_output=True, text=True)
    if r.returncode:
        raise SystemExit(r.stderr)

def dur(path):
    return float(subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", path], capture_output=True, text=True).stdout)

def fire(secs):
    """Input args for the next stretch of the fire background."""
    a = BG_AT[0]; BG_AT[0] += secs
    return ["-ss", f"{a:.3f}", "-t", f"{secs:.3f}", "-i", "bg.mp4"]

_n = [0]
def textfile(s):
    _n[0] += 1
    p = f"{TMP}/t{_n[0]}.txt"
    open(p, "w", encoding="utf8").write(s)
    return p

def dt(text, x, y, size, font=F_SEMI, color=INK, a=None, b=None, border=0, shadow=0):
    """A drawtext filter, reading the text from a file so quotes and colons need no escaping.
    border/shadow give the outlined, hard-shadow cartoon lettering."""
    f = f"drawtext=fontfile={font}:textfile={textfile(text)}:x={x}:y={y}:fontsize={size}:fontcolor={color}"
    if border:
        f += f":borderw={border}:bordercolor={INK}"
    if shadow:
        f += f":shadowx={shadow}:shadowy={shadow}:shadowcolor={INK}"
    if a is not None:
        f += f":enable='between(t,{a},{b - 0.05})'"
    return f

def slab(x, y, w, h, fill=PAPER, edge=5, drop=10, when=""):
    """A cream card with a black edge and a hard shadow."""
    e = f":enable='{when}'" if when else ""
    return [f"drawbox=x={x + drop}:y={y + drop}:w={w}:h={h}:color={INK}:t=fill{e}",
            f"drawbox=x={x - edge}:y={y - edge}:w={w + 2 * edge}:h={h + 2 * edge}:color={INK}:t=fill{e}",
            f"drawbox=x={x}:y={y}:w={w}:h={h}:color={fill}:t=fill{e}"]

CARD = (210, 902, 1500, 138)
def caption_card(when=""):
    return slab(*CARD, when=when)

def caption(text, a, b, sub=None):
    """The caption card's text: a main line, and an optional smaller line under it."""
    out = [dt(text, "(w-text_w)/2", 918, 42, F_BOLD, INK, a, b)]
    if sub:
        out.append(dt(sub, "(w-text_w)/2", 982, 28, F_SEMI, ASH, a, b))
    return out

def label(text, x, y):
    """A small cream tag above a screen."""
    return slab(x, y, 0, 0, edge=0, drop=0)[:0] + [
        f"drawtext=fontfile={F_BOLD}:textfile={textfile(text)}:x={x}:y={y}:fontsize=26:fontcolor={INK}"
        f":box=1:boxcolor={PAPER}:boxborderw=10"]

def frame(x, y, w, h):
    """A black frame with a hard shadow, drawn under a screen."""
    return [f"drawbox=x={x + 12}:y={y + 12}:w={w}:h={h}:color={INK}:t=fill",
            f"drawbox=x={x - 6}:y={y - 6}:w={w + 12}:h={h + 12}:color={INK}:t=fill",
            f"drawbox=x={x - 6}:y={y - 6}:w={w + 12}:h={h + 12}:color={GOLD}:t=2"]

CAR = (70, 135, 1240, 744)
PHONE = (W - 70 - 390, 135, 390, 744)

# ---------- segment types ----------

def card(name, secs, layers):
    """A title card over the fire."""
    run([*fire(secs), "-vf", ",".join(layers), "-r", f"{FPS}",
         "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p", f"{TMP}/{name}.mp4"])

def side(name, take, pieces, captions, car_label, phone_label):
    """Car screen on the left, phone on the right, for each (start, end) piece of a take, joined."""
    total = sum(b - a for a, b in pieces)
    inputs, chains, labels = [], [], []
    for i, (a, b) in enumerate(pieces):
        pf, pa = phone_at(take, a)
        inputs += ["-ss", f"{a:.3f}", "-t", f"{b - a:.3f}", "-i", f"{RAW}/{take}-car.mp4",
                   "-ss", f"{max(pa - 4, 0):.3f}", "-t", f"{b - a + 4:.3f}", "-i", f"{RAW}/{pf}"]
    nb = len(inputs) // 6          # two inputs (car, phone) per piece, 6 args each
    inputs += fire(total)
    t0 = 0.0
    for i, (a, b) in enumerate(pieces):
        c, p = 2 * i, 2 * i + 1
        chains.append(
            f"[{nb}:v]trim=start={t0:.3f}:duration={b - a:.3f},setpts=PTS-STARTPTS,"
            f"{','.join(frame(*CAR) + frame(*PHONE))}[bg{i}];"
            f"[{c}:v]crop=800:480:0:0,scale={CAR[2]}:{CAR[3]}:flags=lanczos,setsar=1,fps={FPS}[car{i}];"
            f"[{p}:v]crop=1080:2060:0:110,scale={PHONE[2]}:{PHONE[3]}:flags=lanczos,setsar=1,fps={FPS},trim=start={min(pa, 4):.3f},setpts=PTS-STARTPTS[ph{i}];"
            f"[bg{i}][car{i}]overlay={CAR[0]}:{CAR[1]}:shortest=1[x{i}];[x{i}][ph{i}]overlay={PHONE[0]}:{PHONE[1]}:shortest=1[v{i}]")
        labels.append(f"[v{i}]")
        t0 += b - a
    # each [bgN] reads the same fire input, so split it first
    split = f"[{nb}:v]split={len(pieces)}" + "".join(f"[f{i}]" for i in range(len(pieces)))
    chains = [split] + [ch.replace(f"[{nb}:v]trim", f"[f{i}]trim", 1) for i, ch in enumerate(chains)]
    chains.append(f"{''.join(labels)}concat=n={len(pieces)}:v=1:a=0[cat]")
    layers = label(car_label, CAR[0], CAR[1] - 52) + label(phone_label, PHONE[0] + PHONE[2] - 10 - 13 * len(phone_label), CAR[1] - 52) + caption_card()
    for c in captions:
        layers += caption(*c) if not isinstance(c, dict) else [dt(**c)]
    chains.append(f"[cat]{','.join(layers)}[out]")
    run([*inputs, "-filter_complex", ";".join(chains), "-map", "[out]", "-t", f"{total:.3f}",
         "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p", f"{TMP}/{name}.mp4"])

def slides(name, images, each, captions):
    total = each * len(images)
    inputs, chains, labels = [], [], []
    for img in images:
        inputs += ["-loop", "1", "-t", f"{each}", "-r", f"{FPS}", "-i", img]
    nb = len(images)
    inputs += fire(total)
    chains.append(f"[{nb}:v]split={nb}" + "".join(f"[f{i}]" for i in range(nb)))
    x = (W - CAR[2]) // 2
    for i in range(nb):
        chains.append(f"[f{i}]trim=start={i * each:.3f}:duration={each:.3f},setpts=PTS-STARTPTS,{','.join(frame(x, CAR[1], CAR[2], CAR[3]))}[bg{i}];"
                      f"[{i}:v]scale={CAR[2]}:{CAR[3]},setsar=1[im{i}];[bg{i}][im{i}]overlay={x}:{CAR[1]}:shortest=1[v{i}]")
        labels.append(f"[v{i}]")
    layers = caption_card()
    for c in captions:
        layers += caption(*c)
    chains.append(f"{''.join(labels)}concat=n={nb}:v=1:a=0,{','.join(layers)}[out]")
    run([*inputs, "-filter_complex", ";".join(chains), "-map", "[out]", "-r", f"{FPS}",
         "-c:v", "libx264", "-preset", "medium", "-crf", "18", "-pix_fmt", "yuv420p", f"{TMP}/{name}.mp4"])

# ---------- the story ----------

segments = []  # (name, narration file or None, narration start offset)

# 1. The problem
card("s1", 6.8, [
    dt("THE PROBLEM", "(w-text_w)/2", 220, 54, F_DISP, GOLD, border=4, shadow=5),
    dt("IN A CAR, YOU CAN'T READ PARAGRAPHS.", "(w-text_w)/2", 320, 104, F_DISP, PAPER, 0.3, 6.8, border=6, shadow=8),
    dt("And assistants often guess, or say they found nothing.", "(w-text_w)/2", 480, 52, F_BOLD, PAPER, 2.6, 6.8, border=4, shadow=5),
])
segments.append(("s1", "n1", 0.4))

# 2. What Pitstop is
side("s2", "take3", [(0.5, 6.0)], [
    {"text": "PITSTOP", "x": "(w-text_w)/2", "y": 908, "size": 66, "font": F_DISP, "color": EMBER},
    {"text": "Ask the car. Get a screen you can tap.", "x": "(w-text_w)/2", "y": 988, "size": 30, "font": F_BOLD, "color": INK},
], "Car screen · Android Auto head unit", "Phone · Pitstop's evidence log")
segments.append(("s2", "n2", 0.4))

# 3a. A real test: the general assistant
side("s3a", "take2", [(158.6, 169.4)], [
    ("Same question: \u201cFind me an EV charging station near me.\u201d", 0, 3.4, "Akure, Nigeria · 19 Dec 2026 · recorded live"),
    ("A general assistant: \u201cI couldn't find any EV charging stations nearby.\u201d", 3.4, 10.8, "Then, after a broader search: \u201cStill no results.\u201d"),
], "Car screen · Android Auto head unit", "Phone · general assistant")
segments.append(("s3a", "n3", 0.6))

# 3b. Pitstop, same question, by voice
side("s3b", "take2", [(186.0, 190.5), (191.0, 193.0), (200.0, 205.0)], [
    ("Pitstop, same question, by voice", 0, 4.5, "The car's own mic · Google turns speech into text · Pitstop answers"),
    ("Searching live maps through Monid", 4.5, 6.5, "Real wait: about 9 seconds (shortened here)"),
    ("Pitstop: four EV chargers, read aloud", 6.5, 11.5, "SOLARGRID, 7.2 km, open 24 hours · the phone still shows the assistant's \u201cno results\u201d"),
], "Car screen · Pitstop", "Phone · same moment")
segments.append(("s3b", "n4", 6.0))

# 4. How it works
boxes = [("1", "You ask", "a tile or your voice"),
         ("2", "Monid", "live places, cost-capped"),
         ("3", "Nebius writes", "the screen in OpenUI Lang"),
         ("4", "Safety compiler", "code decides what\na driver may see")]
layers = [dt("HOW IT WORKS", "(w-text_w)/2", 175, 84, F_DISP, PAPER, border=6, shadow=8)]
for i, (num, title, sub) in enumerate(boxes):
    x = 110 + i * 440
    a = 0.5 + i * 2.2
    layers += slab(x, 330, 360, 280, when=f"gte(t,{a})") + [
               dt(num, x + 28, 348, 70, F_DISP, EMBER, a, 99),
               dt(title, x + 28, 445, 42, F_BOLD, INK, a, 99),
               dt(sub, x + 28, 510, 24, F_SEMI, ASH, a, 99)]
    if i < 3:
        layers.append(dt("\u2192", x + 378, 440, 54, F_BOLD, GOLD, a + 1.2, 99, border=3))
layers += caption_card(when="gte(t,9.0)")
layers += caption("\u2192  An Android Auto screen you can tap", 9.0, 99, "Every name, number and button comes from live data, never from the model.")
card("s4", 11.4, layers)
segments.append(("s4", "n5", 0.6))

# 5. Parked detail, then moving
side("s5", "take3", [(19.0, 24.0), (28.8, 35.0)], [
    ("Parked: the full details", 0, 5.0, "Address, hours, Navigate and Call, all from the stop's own data"),
    ("Moving: the same screen drops to one line", 5.0, 8.2, "The car's own speed sensor · safety rule R5, written in code"),
    ("Parked again: the details come back", 8.2, 11.2, "The phone logs every rule the compiler applied"),
], "Car screen · Pitstop", "Phone · evidence log")
segments.append(("s5", "n6", 0.6))

# 6. A tile, then Navigate
side("s6", "take4", [(7.4, 13.0)], [
    ("Tap Fuel: real stations in about two seconds", 0, 5.6, "Pitstop fetched the common searches ahead, for about $0.0006"),
], "Car screen · Pitstop", "Phone · evidence log")
side("s6b", "take3", [(57.0, 62.0)], [
    ("One tap on Navigate: Google Maps takes you there", 0, 5.0, "Built from the stop's own position, never from model text"),
], "Car screen · Pitstop → Maps", "Phone · evidence log")
segments.append(("s6", "n7", 0.3))
segments.append(("s6b", None, 0))

# 7. When something fails
slides("s7", [f"../docs/shots/states/{n}.png" for n in ["offline", "monid-unreachable", "timeout", "over-budget", "no-location"]], 1.2, [
    ("When something fails, it says so plainly", 0, 6.0, "No internet · maps unreachable · slow search · over budget · location off"),
])
segments.append(("s7", "n8", 0.4))

# 8. Close
card("s8", 7.2, [
    dt("PITSTOP", "(w-text_w)/2", 170, 230, F_DISP, PAPER, border=9, shadow=12),
    dt("Ask the car. Get a screen you can tap.", "(w-text_w)/2", 455, 60, F_BOLD, PAPER, border=5, shadow=6),
    dt("BUILT WITH OPENUI \u00b7 MONID \u00b7 NEBIUS \u00b7 ANDROID FOR CARS", "(w-text_w)/2", 580, 48, F_DISP, GOLD, 1.2, 7.2, border=4, shadow=5),
    *caption_card(when="gte(t,2.0)"),
    *caption("Running live on Android Auto's Desktop Head Unit, driven by a real phone.", 2.0, 99, "No car was used. Every screen shown here is real."),
])
segments.append(("s8", "n9", 0.4))

# ---------- join, narration, background ----------

starts, t = {}, 0.0
with open(f"{TMP}/list.txt", "w") as f:
    for name, _, _ in segments:
        f.write(f"file '{name}.mp4'\n")
        starts[name] = t
        t += dur(f"{TMP}/{name}.mp4")
total = t
run(["-f", "concat", "-safe", "0", "-i", f"{TMP}/list.txt", "-c", "copy", f"{TMP}/video.mp4"])

ins, mix = ["-i", f"{TMP}/video.mp4", "-stream_loop", "-1", "-i", MUSIC], []
k = 2
for name, nar, off in segments:
    if not nar:
        continue
    ins += ["-i", f"narration/{nar}.wav"]
    ms = int((starts[name] + off) * 1000)
    mix.append(f"[{k}:a]aresample=44100,aformat=channel_layouts=stereo,adelay={ms}|{ms},volume=1.6[n{k}]")
    k += 1
voices = "".join(f"[n{i}]" for i in range(2, k))
fc = ";".join(mix) + f";{voices}amix=inputs={k - 2}:normalize=0,asplit=2[vo][vokey];" \
     f"[1:a]atrim=0:{total:.2f},asetpts=N/SR/TB,afade=t=in:d=1.5,afade=t=out:st={total - 3:.2f}:d=3,volume=0.30[bed];" \
     f"[bed][vokey]sidechaincompress=threshold=0.05:ratio=6:attack=20:release=400[duck];" \
     f"[duck][vo]amix=inputs=2:normalize=0,alimiter=limit=0.95[a]"
run([*ins, "-filter_complex", fc, "-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
     "-shortest", "pitstop-demo.mp4"])
print(json.dumps({"seconds": round(total, 1), "starts": {k: round(v, 1) for k, v in starts.items()}}))
