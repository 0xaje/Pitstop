"""Draws the video's moving background: flames rising from the bottom, fire dripping from the top,
and a few rising sparks, in flat cartoon colour bands. Made from scratch in code (drifting pointed
flame shapes), so there is no outside artwork. Writes bg.mp4. Run: python fire.py [seconds]
"""
import subprocess, sys
import numpy as np
from PIL import Image

OUT_W, OUT_H, FPS = 1920, 1080, 30
K = 0.5                      # drawn at half size, then scaled up: about 4x faster
W, H = int(OUT_W * K), int(OUT_H * K)
SECS = float(sys.argv[1]) if len(sys.argv) > 1 else 84
rng = np.random.default_rng(7)

INK = (20, 13, 10)
# heat bands, coolest first: deep red, red, flame orange, gold, hot yellow
BANDS = [(0.16, (120, 16, 10)), (0.30, (226, 36, 27)), (0.47, (255, 77, 28)), (0.64, (255, 197, 49)), (0.80, (255, 240, 106))]


class Flames:
    """A row of pointed flame tongues that drift, sway and flicker. Each colour band is the same
    outline, shrunk, so the fire reads as flat cartoon layers: red outside, yellow at the core."""
    def __init__(self, n, height, seed, point=1.7, floor=0.18):
        r = np.random.default_rng(seed)
        self.n, self.height, self.point, self.floor = n, height, point, floor
        self.c = r.uniform(0, W, n)            # tongue centres
        self.w = r.uniform(70, 170, n) * K         # half widths
        self.a = r.uniform(0.45, 1.0, n)       # heights, as a share of the band
        self.v = r.uniform(-25, 25, n) * K         # sideways drift, px/s
        self.f = r.uniform(1.5, 3.5, n)        # flicker speed
        self.p = r.uniform(0, 6.28, n)
        self.x = np.arange(W, dtype=np.float32)

    def heights(self, t, shrink, lag):
        cx = ((self.c + self.v * t) % W)[:, None]
        d = np.abs(((self.x[None, :] - cx + W / 2) % W) - W / 2)
        tip = np.clip(1 - d / (self.w[:, None] * (0.6 + 0.4 * shrink)), 0, 1) ** self.point
        amp = (self.a * (0.78 + 0.22 * np.sin(t * self.f + self.p + lag)))[:, None]
        h = np.maximum((amp * tip).max(axis=0), self.floor)
        return h * self.height * shrink


def paint(canvas, flames, t, y_base, flip=False):
    """Colours each pixel by the innermost flame layer it falls inside (ink outline, then red to yellow)."""
    n = flames.height + 4
    ys = np.arange(n, dtype=np.float32)[:, None]                 # distance from the fire's base
    shrinks = [1.0, 0.80, 0.60, 0.42, 0.26]
    hs = [flames.heights(t, 1.0, lag=2.0) + 4] + [flames.heights(t, sh, lag=sh * 2.0) for sh in shrinks]
    layer = np.zeros((n, W), np.uint8)
    for k, h in enumerate(hs, 1):
        layer[ys < h[None, :]] = k
    palette = np.array([(0, 0, 0), INK] + [col for _, col in BANDS], np.uint8)
    region = canvas[y_base:y_base + n] if flip else canvas[y_base - n:y_base][::-1]
    inside = layer > 0
    region[inside] = palette[layer[inside]]


base = np.zeros((H, W, 3), np.uint8)
base[:] = INK
# a warm glow that rises from the bottom
yy = np.linspace(0, 1, H)[:, None]
glow = np.clip((yy - 0.45) / 0.55, 0, 1) ** 2
base = (base + glow[..., None] * np.array([90, 18, 8])).clip(0, 255).astype(np.uint8)

bottom = Flames(34, int(440 * K), 1)   # rises from the bottom edge
top = Flames(20, int(150 * K), 2, point=1.1, floor=0.22)      # hangs from the top edge, so it drips

sparks = np.column_stack([rng.uniform(0, W, 40), rng.uniform(300 * K, H, 40), rng.uniform(40, 120, 40) * K, rng.uniform(0, 6.28, 40)])

ff = subprocess.Popen(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24",
                       "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-", "-vf", f"scale={OUT_W}:{OUT_H}:flags=bicubic", "-movflags", "frag_keyframe+empty_moov", "-c:v", "libx264", "-preset", "medium", "-crf", "20",
                       "-pix_fmt", "yuv420p", "bg.mp4"], stdin=subprocess.PIPE)
for f in range(int(SECS * FPS)):
    t = f / FPS
    frame = base.copy()
    paint(frame, bottom, t, H)
    paint(frame, top, t, 0, flip=True)
    # sparks drift up and sway, then start again at the bottom
    sparks[:, 1] -= sparks[:, 2] / FPS
    gone = sparks[:, 1] < 160 * K
    sparks[gone, 1] = H; sparks[gone, 0] = rng.uniform(0, W, gone.sum())
    for sx, sy, _, ph in sparks:
        x = int(sx + 18 * K * np.sin(t * 1.7 + ph)); y = int(sy)
        if 0 <= x < W - 3 and 0 <= y < H - 3:
            frame[y:y + 3, x:x + 3] = (255, 197, 49)
    ff.stdin.write(frame.tobytes())
    if f % (FPS * 10) == 0:
        print(f"{t:.0f} s drawn", flush=True)
ff.stdin.close(); ff.wait()
print("bg.mp4 written")
