#!/usr/bin/env python3
"""Cut both platforms' launcher icons from docs/brand/app-icon-source.webp.

    python3 tools/make-app-icon.py           # writes into the two app trees
    python3 tools/make-app-icon.py --check   # fails if what is committed differs

Needs Pillow, and nothing else. It is not wired into CI: the icons change when
the artwork does, which is rarely, and a build that redraws them on every push
would be five binary files churning for no reason.

### What the artwork is, and why this is not a crop

The source is a rounded square on a pure black field. Its backdrop is a dark
vertical gradient with a rim light hugging the border, and its corners are
rounder than the squircle iOS masks with — so iOS shows a band of field
*outside* the artwork's rounding that has to be filled with something. A flat
fill cannot work: pick any one colour and the rounded square shows through it
as a ghost, because the backdrop it has to match is a gradient.

What does work is reflecting the backdrop outward across its own border. That
is continuous at the seam by construction, and it carries the rim light around
the corner instead of smearing one sample across it. Two details matter:

  * the artwork's outermost ring is antialiased against the black field and so
    is darker than the rim just inside it. Reflected, it survives as a thin
    dark outline — the very ghost this is avoiding. The fill treats that ring
    as field.

  * along the bottom the film reel reaches the border, so the nearest inside
    pixel is reel rather than backdrop. The reflection is capped at the depth
    the rim takes to decay and walks inward past anything too bright to be
    backdrop, which keeps the reel inside the icon.

That reflection alone left the rounded square faintly visible as a glow where
the rim met its reflection, which read as an icon inside the icon once iOS
masked it (#331). `clean_rim` below now replaces that whole outer band with
the backdrop as it continues further in, so neither platform shows a frame.
"""
import math
import sys
from collections import deque
from pathlib import Path

from PIL import Image, ImageChops, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs/brand/app-icon-source.webp"
IOS = ROOT / "ios/WatchGuru/Resources/Assets.xcassets/AppIcon.appiconset/icon-1024.png"
ANDROID = ROOT / "android/app/src/main/res"

FIELD = 6        # at or below this luminance a pixel is the black field
CONTENT = 45     # above this a pixel is the artwork, not its backdrop
RIM_DEPTH = 26   # how far in the rim light reaches, in source pixels
EDGE = 3         # the antialiased ring at the artwork's edge
FALLBACK = (12, 5, 32)   # the backdrop at its darkest, for the rare dead end

# The adaptive icon safe zone: a launcher's mask can show no more than the
# middle 72 of the 108dp canvas, so artwork sized to exactly that fills every
# mask and is cropped by none of them.
DENSITIES = (("mdpi", 108), ("hdpi", 162), ("xhdpi", 216),
             ("xxhdpi", 324), ("xxxhdpi", 432))

# Clearing the painted rim (#331). The artwork's rounded square, its rim light
# and the reflection above all sit in the outer band of the 1024 cut, so iOS
# showed a frame just inside its own mask and Android a rounded square inside
# the launcher's shape. The band is replaced with the backdrop as it would
# have continued: a heavily blurred average of the backdrop further in, taken
# only from pixels well clear of the artwork so the reel's glow does not leak
# outward, and blended in over a wide ramp so no new edge appears. Anything
# brighter than backdrop past the rim keeps its own pixels.
RIM_BAND, SEAM, RIM_RADIUS = 40, 150, 240   # 1024 px; radius follows the rim
SAMPLE_FROM = 75     # the backdrop is sampled only this far in, past the rim
SMALL, SIGMA = 128, 10.0   # the blur runs on a 128 px copy; it is all low-frequency
BACKDROP = 24        # brighter than this is artwork or its glow
HALO = 5             # and so is anything this close to it, in small px
CONTENT_KEY = (18, 22)   # luminance where the artwork starts, and the fade
RIM_CLEAR = (55, 30)     # depth where brightness stops being the rim, and the fade
ANDROID_ART = 72     # dp of the 108 canvas the art fills, as before #331


def luminance(c):
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]


def field_mask(px, w, h):
    """The black field, flooded from the corners.

    Flooding rather than thresholding so that black *inside* the artwork — the
    film perforations, the guru's eyes — is never mistaken for the field.
    """
    field = bytearray(w * h)
    q = deque()
    for seed in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)):
        q.append(seed)
        field[seed[1] * w + seed[0]] = 1
    while q:
        x, y = q.popleft()
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h and not field[ny * w + nx] \
                    and luminance(px[nx, ny]) <= FIELD:
                field[ny * w + nx] = 1
                q.append((nx, ny))
    return field


def grow(mask, w, h, by):
    for _ in range(by):
        grown = bytearray(mask)
        for y in range(h):
            row = y * w
            for x in range(w):
                if mask[row + x]:
                    continue
                if ((x and mask[row + x - 1]) or (x + 1 < w and mask[row + x + 1])
                        or (y and mask[row - w + x]) or (y + 1 < h and mask[row + w + x])):
                    grown[row + x] = 1
        mask = grown
    return mask


def nearest_inside(mask, w, h):
    """For every masked pixel, the nearest unmasked one, by a sweep outward."""
    src = [None] * (w * h)
    q = deque()
    for y in range(h):
        row = y * w
        for x in range(w):
            if mask[row + x]:
                continue
            for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
                if 0 <= nx < w and 0 <= ny < h and mask[ny * w + nx]:
                    src[row + x] = (x, y)
                    q.append((x, y))
                    break
    while q:
        x, y = q.popleft()
        s = src[y * w + x]
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h and mask[ny * w + nx] and src[ny * w + nx] is None:
                src[ny * w + nx] = s
                q.append((nx, ny))
    return src


def backdrop_at(px, mask, w, h, s, dx, dy):
    """The backdrop a distance in from boundary point `s`, along (dx, dy).

    Walks rather than sampling one point: capped at the rim depth, and taking
    the first pixel dark enough to be backdrop rather than artwork.
    """
    n = max(abs(dx), abs(dy))
    if n == 0:
        return FALLBACK
    for i in range(min(n, RIM_DEPTH), -1, -1):
        rx, ry = s[0] + round(dx * i / n), s[1] + round(dy * i / n)
        if 0 <= rx < w and 0 <= ry < h and not mask[ry * w + rx]:
            c = px[rx, ry]
            if luminance(c) <= CONTENT:
                return c
    return FALLBACK


def inset(x, y, size, radius):
    """How far (x, y) lies inside a rounded square filling the canvas."""
    half = size / 2
    qx = abs(x + 0.5 - half) - (half - radius)
    qy = abs(y + 0.5 - half) - (half - radius)
    return -(math.hypot(max(qx, 0), max(qy, 0)) + min(max(qx, qy), 0) - radius)


def ramp(value, start, width):
    return max(0.0, min(1.0, (value - start) / width))


def blur_pass(values, n, horizontal, kernel):
    """One direction of a separable Gaussian over an n x n grid."""
    r = len(kernel) // 2
    out = [0.0] * (n * n)
    for a in range(n):
        for b in range(n):
            total = 0.0
            for k in range(-r, r + 1):
                c = b + k
                if 0 <= c < n:
                    total += kernel[k + r] * (values[a * n + c] if horizontal else values[c * n + a])
            out[a * n + b if horizontal else b * n + a] = total
    return out


def clean_rim(img):
    """The icon with its painted rim replaced by backdrop, and that backdrop."""
    size = img.width
    scale = size / SMALL
    small = img.resize((SMALL, SMALL), Image.BOX).load()

    near = [[False] * SMALL for _ in range(SMALL)]
    for y in range(SMALL):
        for x in range(SMALL):
            if luminance(small[x, y]) > BACKDROP:
                for yy in range(max(0, y - HALO), min(SMALL, y + HALO + 1)):
                    for xx in range(max(0, x - HALO), min(SMALL, x + HALO + 1)):
                        near[yy][xx] = True

    # Normalised convolution: blur the kept backdrop and its weight alike,
    # then divide, so the gaps left by the artwork and the rim fill in.
    channels = [[0.0] * (SMALL * SMALL) for _ in range(4)]
    for y in range(SMALL):
        for x in range(SMALL):
            if near[y][x] or inset(x * scale, y * scale, size, RIM_RADIUS) <= SAMPLE_FROM:
                continue
            c, i = small[x, y], y * SMALL + x
            channels[0][i], channels[1][i], channels[2][i], channels[3][i] = c[0], c[1], c[2], 1.0
    r = int(SIGMA * 3)
    kernel = [math.exp(-(k * k) / (2 * SIGMA * SIGMA)) for k in range(-r, r + 1)]
    channels = [blur_pass(blur_pass(ch, SMALL, True, kernel), SMALL, False, kernel)
                for ch in channels]
    backdrop = Image.new("RGB", (SMALL, SMALL))
    bp = backdrop.load()
    for y in range(SMALL):
        for x in range(SMALL):
            i = y * SMALL + x
            weight = channels[3][i]
            bp[x, y] = FALLBACK if weight <= 1e-6 else \
                tuple(round(channels[k][i] / weight) for k in range(3))
    backdrop = backdrop.resize((size, size), Image.BICUBIC)

    # Keep the artwork where it is past the band, and wherever it is brighter
    # than backdrop -- except inside the band itself, where "brighter" is the
    # rim. The content key fades in over CONTENT_KEY and is grown and softened
    # a little so the reel keeps its antialiased edge.
    src = img.load()
    keep = Image.new("L", (size, size))
    content = Image.new("L", (size, size))
    kp, cp = keep.load(), content.load()
    for y in range(size):
        for x in range(size):
            depth = inset(x, y, size, RIM_RADIUS)
            t = ramp(depth, RIM_BAND, SEAM)
            kp[x, y] = round(255 * t * t * (3 - 2 * t))
            cp[x, y] = round(255 * ramp(luminance(src[x, y]), *CONTENT_KEY)
                             * ramp(depth, *RIM_CLEAR))
    content = content.filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.GaussianBlur(3))
    return Image.composite(img, backdrop, ImageChops.lighter(keep, content)), backdrop

def render():
    im = Image.open(SOURCE).convert("RGB")
    w, h = im.size
    px = im.load()

    field = field_mask(px, w, h)
    fill = grow(field, w, h, EDGE)
    src = nearest_inside(fill, w, h)

    filled = Image.new("RGB", (w, h))
    fp = filled.load()
    for y in range(h):
        row = y * w
        for x in range(w):
            if not fill[row + x]:
                fp[x, y] = px[x, y]
                continue
            s = src[row + x]
            fp[x, y] = FALLBACK if s is None else \
                backdrop_at(px, fill, w, h, s, s[0] - x, s[1] - y)

    # A square box centred on the artwork, so neither platform inherits the
    # black margin and the scale stays uniform.
    xs = [x for x in range(w) if any(not field[y * w + x] for y in range(h))]
    ys = [y for y in range(h) if any(not field[y * w + x] for x in range(w))]
    side = max(xs[-1] - xs[0] + 1, ys[-1] - ys[0] + 1)
    cx, cy = (xs[0] + xs[-1]) // 2, (ys[0] + ys[-1]) // 2
    box = (cx - side // 2, cy - side // 2, cx - side // 2 + side, cy - side // 2 + side)

    # iOS wants one opaque 1024 square and no alpha channel at all: App Store
    # submission rejects an icon that has one, even a fully opaque one.
    ios, backdrop = clean_rim(filled.crop(box).resize((1024, 1024), Image.LANCZOS))

    # Android gets the same full-bleed square, not the rounded artwork: a
    # rounded square inside the launcher's own shape is the icon-in-an-icon
    # #331 removes. The square fills the visible 72 of the 108dp, at the
    # scale the artwork always had, and the margin that only parallax and
    # squeeze animations reveal is the smooth backdrop carried outward from
    # its edge, opaque to the canvas edge.
    pad = round(1024 * (108 - ANDROID_ART) / 2 / ANDROID_ART)
    full = 1024 + 2 * pad
    canvas = Image.new("RGB", (full, full))
    bp, cp = backdrop.load(), canvas.load()
    for y in range(full):
        sy = min(1023, max(0, y - pad))
        for x in range(full):
            if pad <= x < pad + 1024 and pad <= y < pad + 1024:
                continue
            cp[x, y] = bp[min(1023, max(0, x - pad)), sy]
    canvas.paste(ios, (pad, pad))
    android = {name: canvas.resize((dp, dp), Image.LANCZOS).convert("RGBA")
               for name, dp in DENSITIES}
    return ios, android


def main(argv):
    check = "--check" in argv
    ios, android = render()
    targets = [(IOS, ios)] + [
        (ANDROID / ("mipmap-%s" % name) / "ic_launcher_foreground.png", img)
        for name, img in android.items()
    ]
    stale = []
    for path, img in targets:
        if check:
            if not path.exists() or Image.open(path).convert("RGBA").tobytes() \
                    != img.convert("RGBA").tobytes():
                stale.append(path.relative_to(ROOT))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            img.save(path)
            print("wrote", path.relative_to(ROOT))
    if stale:
        print("stale, re-run without --check:", *stale, sep="\n  ")
        return 1
    if check:
        print("icons match the source artwork")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
