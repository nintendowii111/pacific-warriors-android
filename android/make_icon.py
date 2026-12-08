# The app icon, drawn from scratch: a plain propeller plane against an evening sky.
# usage: python3 make_icon.py <android res dir>      (needs Pillow)
import os, sys
from PIL import Image, ImageDraw

S = 1728                                   # 4x the 432 px adaptive-icon canvas
sky = [(0.0, (28, 44, 84)), (0.55, (190, 96, 78)), (0.72, (244, 166, 74)), (0.73, (34, 62, 92)), (1.0, (16, 30, 52))]

def blend(t):
    for (a, ca), (b, cb) in zip(sky, sky[1:]):
        if t <= b:
            f = (t - a) / (b - a)
            return tuple(int(x + (y - x) * f) for x, y in zip(ca, cb))
    return sky[-1][1]

back = Image.new('RGB', (S, S))
d = ImageDraw.Draw(back)
for y in range(S):
    d.line([(0, y), (S, y)], fill=blend(y / (S - 1)))

def plane(colour):
    im = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    c = S / 2
    p = lambda x, y: (c + x, c + y)
    d.rounded_rectangle([p(-70, -400), p(70, 300)], radius=70, fill=colour)                  # body
    d.polygon([p(-60, -190), p(-500, -90), p(-500, 0), p(-60, 30), p(60, 30), p(500, 0),
               p(500, -90), p(60, -190)], fill=colour)                                      # wings
    d.polygon([p(-45, 180), p(-210, 270), p(-210, 340), p(0, 320), p(210, 340), p(210, 270),
               p(45, 180)], fill=colour)                                                    # tail
    d.rounded_rectangle([p(-230, -432), p(230, -396)], radius=18, fill=colour)               # propeller
    return im

front = plane((238, 240, 244, 255))
res = sys.argv[1]
out = os.path.join(res, 'mipmap-xxxhdpi')
os.makedirs(out, exist_ok=True)
small = lambda im, n: im.resize((n, n), Image.LANCZOS)
small(back, 432).save(os.path.join(out, 'ic_background.png'))
small(front, 432).save(os.path.join(out, 'ic_foreground.png'))
small(plane((255, 255, 255, 255)), 432).save(os.path.join(out, 'ic_monochrome.png'))
full = back.convert('RGBA')
full.alpha_composite(front)
small(full.crop((S // 6, S // 6, S - S // 6, S - S // 6)), 192).save(os.path.join(out, 'ic_launcher.png'))
