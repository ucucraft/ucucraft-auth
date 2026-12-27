"""Draws the map of the starting places' menu and prints each place's slots for config.yml.

    python3 tools/start_map.py world-map.png map-pins.json [preview.png]

world-map.png is stitched from Dynmap's flat map at 2 blocks a pixel; map-pins.json has the block
coordinates of its corner (bx, bz). The map fills the top five rows of a six-row chest, one pixel of
the picture to a pixel of the interface; the bottom row holds the buttons. Needs Pillow.
"""
import json, os, sys
from PIL import Image, ImageDraw, ImageEnhance
Image.MAX_IMAGE_PIXELS = None
LEFT, RIGHT, BOTTOM = 176, 7068, 4270                    # the rendered part of the picture
COLS, ROWS, CELL = 9, 5, 18
REACH = 1.6                                              # slots from a place that still count as its region
PLACES = {                                               # x, z, colour as in Countries' server-land
    "heartland": (389, -478, "#ffd34d"), "snowpine": (-922, -2642, "#9be8ff"), "emberleaf": (-3349, 3254, "#ff9f43"),
    "kharadun": (3920, -827, "#ff6b5e"), "westwood": (6487, -877, "#7ed67e")}

pins = json.load(open(sys.argv[2]))
picture = Image.open(sys.argv[1]).convert("RGB")
top = BOTTOM - (RIGHT - LEFT) * ROWS // COLS             # what is cut off is ice in the far north
small = picture.crop((LEFT, top, RIGHT, BOTTOM)).resize((COLS * CELL, ROWS * CELL), Image.BOX)
small = ImageEnhance.Color(ImageEnhance.Brightness(small).enhance(1.12)).enhance(1.2)
small = small.quantize(40, dither=Image.Dither.NONE).convert("RGB")

per_slot = (RIGHT - LEFT) * 2 / COLS                     # blocks
at = {k: ((x - pins["bx"] - LEFT * 2) / per_slot, (z - pins["bz"] - top * 2) / per_slot) for k, (x, z, _) in PLACES.items()}
owner = {}
for r in range(ROWS):
    for c in range(COLS):
        d, k = min((((c + .5 - x) ** 2 + (r + .5 - y) ** 2) ** .5, k) for k, (x, y) in at.items())
        if d <= REACH:
            owner[c, r] = k
owner = {s: k for s, k in owner.items() if s not in {(2, 1), (3, 3)}} | {(8, 3): "westwood"}  # by eye: whole lands, no tails of sea
for k, (x, y) in at.items():
    assert owner.get((int(x), int(y))) == k, k

out = Image.new("RGBA", (COLS * CELL, (ROWS + 1) * CELL), "#1b2733")
dim = ImageEnhance.Brightness(small).enhance(.62)
for r in range(ROWS):
    for c in range(COLS):
        box = (c * CELL, r * CELL, (c + 1) * CELL, (r + 1) * CELL)
        out.paste((small if (c, r) in owner else dim).crop(box), box)
draw = ImageDraw.Draw(out)
for (c, r), k in owner.items():
    x0, y0, x1, y1 = c * CELL, r * CELL, (c + 1) * CELL - 1, (r + 1) * CELL - 1
    for (dc, dr), line in {(-1, 0): (x0, y0, x0, y1), (1, 0): (x1, y0, x1, y1), (0, -1): (x0, y0, x1, y0), (0, 1): (x0, y1, x1, y1)}.items():
        if owner.get((c + dc, r + dr)) != k:
            draw.line(line, fill=PLACES[k][2])
for k, (x, y) in at.items():                              # a plate under each place's icon
    x0, y0 = int(x) * CELL, int(y) * CELL
    draw.rectangle((x0, y0, x0 + 17, y0 + 17), fill="#16202c", outline=PLACES[k][2])
draw.line((0, ROWS * CELL, COLS * CELL, ROWS * CELL), fill="#d585ee")
here = os.path.dirname(os.path.abspath(__file__))
out.save(os.path.join(here, "../src/main/resources/start-map/assets/ucucraft/textures/font/start_map.png"), optimize=True)
for k, (x, y) in at.items():
    first = int(y) * COLS + int(x)
    print(k, [first] + sorted(r * COLS + c for (c, r), o in owner.items() if o == k and r * COLS + c != first))
if len(sys.argv) > 3:
    for k, (x, y) in at.items():
        cx, cy = int(x) * CELL + 9, int(y) * CELL + 9
        draw.rectangle((cx - 6, cy - 6, cx + 5, cy + 5), fill=PLACES[k][2], outline="black")
    out.resize((out.width * 6, out.height * 6), Image.NEAREST).save(sys.argv[3])
