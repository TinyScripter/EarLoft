#!/usr/bin/env python3
"""Generates the holiday variants of the wide logo and the matching tap particles as Android vector drawables.

The base is `logo_wide.xml` (dark surfaces) and `logo_wide_light.xml` (light surfaces). Each variant drops the "o" of
"Loft" from the wordmark and adds its decoration on top:

- Christmas: fairy lights on the inner arc of the headphones, snow on the roof and chimney, a bauble instead of the "o".
- Easter: bunny ears on the roof, grass with two eggs in front of the house, a painted egg instead of the "o".
- Halloween: bats leaving the chimney, a spider on a thread, a ghost in the window, a jack-o'-lantern instead of the "o".
- New Year: fireworks above the wordmark, a party hat on the roof, a clock just before midnight instead of the "o".
- Space day: a starry sky, a glowing energy sword, two setting suns in the window, a ringed planet instead of the "o".
- Music day: colorful notes above the wordmark, a record instead of the "o".
- Valentine's Day: hearts rising from the chimney, a heart in the window and instead of the "o".
- Carnival: confetti and streamers, a clown's nose instead of the "o".
- Birthday: candles on the roof, bunting above the wordmark, a balloon instead of the "o".

Usage:
    python3 tools/holiday-logos/generate.py                # writes the drawables into app/src/main/res/drawable
    python3 tools/holiday-logos/generate.py --svg DIR      # additionally writes SVG copies to look at

All decoration coordinates are in the logo's viewport after the base group's translation (-85, -121), i.e. the same
units `PlayfulAppLogo` uses for its effects.
"""
import argparse
import math
import os
import re
import xml.etree.ElementTree as ET

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
DRAWABLE = os.path.join(ROOT, 'app', 'src', 'main', 'res', 'drawable')
A = '{http://schemas.android.com/apk/res/android}'

THEMES = {
    # suffix, base file, foreground (emblem and "Ear"), orange, shadow under the snow (none on dark surfaces)
    'dark': dict(suffix='', base='logo_wide', fg='#F2F2F1', orange='#FB9C1E', snow_shadow=None),
    'light': dict(suffix='_light', base='logo_wide_light', fg='#141420', orange='#D96C00', snow_shadow='#AFC3D6'),
}

# The "o" of "Loft" and the emblem, in viewport units after the base translation.
O_BOX = (1194, 1322, 195, 326)
OX, OY, OR = 1257.5, 262, 61
CX, CY = 318, 241.5
BASE_TX, BASE_TY = -85, -121


# ---------------------------------------------------------------- model

class P:
    """A path: fill and/or stroke."""

    def __init__(self, d, fill=None, stroke=None, width=None, cap=None, join=None, alpha=None, stroke_alpha=None):
        self.d, self.fill, self.stroke, self.width, self.cap, self.join, self.alpha = d, fill, stroke, width, cap, join, alpha
        self.stroke_alpha = stroke_alpha


class G:
    """A group; transforms are applied like Android's: scale, then rotate (both around the pivot), then translate."""

    def __init__(self, children, rotation=0, pivot=(0, 0), translate=(0, 0), scale=1, clip=None):
        self.children, self.rotation, self.pivot, self.translate, self.scale, self.clip = \
            children, rotation, pivot, translate, scale, clip


def f(v):
    return f'{v:.2f}'.rstrip('0').rstrip('.')


def circle(cx, cy, r):
    return ellipse(cx, cy, r, r)


def ellipse(cx, cy, rx, ry):
    return (f'M{f(cx - rx)},{f(cy)} A{f(rx)},{f(ry)} 0 1,0 {f(cx + rx)},{f(cy)} '
            f'A{f(rx)},{f(ry)} 0 1,0 {f(cx - rx)},{f(cy)} Z')


def rect(x, y, w, h, r=0):
    if r == 0:
        return f'M{f(x)},{f(y)} h{f(w)} v{f(h)} h{f(-w)} Z'
    return (f'M{f(x + r)},{f(y)} h{f(w - 2 * r)} a{f(r)},{f(r)} 0 0,1 {f(r)},{f(r)} v{f(h - 2 * r)} '
            f'a{f(r)},{f(r)} 0 0,1 {f(-r)},{f(r)} h{f(-(w - 2 * r))} a{f(r)},{f(r)} 0 0,1 {f(-r)},{f(-r)} '
            f'v{f(-(h - 2 * r))} a{f(r)},{f(r)} 0 0,1 {f(r)},{f(-r)} Z')


def polygon(points):
    return 'M' + ' L'.join(f'{f(x)},{f(y)}' for x, y in points) + ' Z'


def egg(cx, cy, w, h):
    """Egg, narrower at the top."""
    return (f'M{f(cx)},{f(cy - h / 2)} C{f(cx + w * 0.42)},{f(cy - h / 2)} {f(cx + w / 2)},{f(cy + h * 0.05)} '
            f'{f(cx + w / 2)},{f(cy + h * 0.12)} C{f(cx + w / 2)},{f(cy + h * 0.36)} {f(cx + w * 0.28)},{f(cy + h / 2)} '
            f'{f(cx)},{f(cy + h / 2)} C{f(cx - w * 0.28)},{f(cy + h / 2)} {f(cx - w / 2)},{f(cy + h * 0.36)} '
            f'{f(cx - w / 2)},{f(cy + h * 0.12)} C{f(cx - w / 2)},{f(cy + h * 0.05)} {f(cx - w * 0.42)},{f(cy - h / 2)} '
            f'{f(cx)},{f(cy - h / 2)} Z')


# Bat seen from the front, centered on its body, about 128 x 42 units.
BAT = ('M0,-14 L-6,-24 L-9,-12 C-14,-10 -16,-4 -16,0 C-26,-14 -44,-22 -64,-16 C-56,-10 -54,-2 -56,6 '
       'C-48,0 -40,2 -36,10 C-30,4 -22,6 -18,12 C-14,8 -8,12 0,18 C8,12 14,8 18,12 C22,6 30,4 36,10 '
       'C40,2 48,0 56,6 C54,-2 56,-10 64,-16 C44,-22 26,-14 16,0 C16,-4 14,-10 9,-12 L6,-24 Z')


def bat(x, y, scale, color, rotation):
    return G([P(BAT, fill=color)], rotation=rotation, translate=(x, y), scale=scale)


def arc(cx, cy, r, a0, a1):
    """Clockwise arc from angle a0 to a1 (degrees, 0 = right, 90 = down)."""
    x0, y0 = cx + r * math.cos(math.radians(a0)), cy + r * math.sin(math.radians(a0))
    x1, y1 = cx + r * math.cos(math.radians(a1)), cy + r * math.sin(math.radians(a1))
    large = 1 if (a1 - a0) % 360 > 180 else 0
    return f'M{f(x0)},{f(y0)} A{f(r)},{f(r)} 0 {large},1 {f(x1)},{f(y1)}'


def sparkle(cx, cy, r, color, alpha=None):
    """Four-pointed star."""
    k = r * 0.22
    return P(f'M{f(cx)},{f(cy - r)} Q{f(cx + k)},{f(cy - k)} {f(cx + r)},{f(cy)} Q{f(cx + k)},{f(cy + k)} {f(cx)},{f(cy + r)} '
             f'Q{f(cx - k)},{f(cy + k)} {f(cx - r)},{f(cy)} Q{f(cx - k)},{f(cy - k)} {f(cx)},{f(cy - r)} Z', fill=color, alpha=alpha)


def heart(cx, cy, s):
    """Heart about 2.1 s wide and 1.75 s high around (cx, cy)."""
    return (f'M{f(cx)},{f(cy + s * 0.9)} C{f(cx - s * 1.4)},{f(cy + s * 0.1)} {f(cx - s * 0.95)},{f(cy - s * 1.0)} '
            f'{f(cx)},{f(cy - s * 0.38)} C{f(cx + s * 0.95)},{f(cy - s * 1.0)} {f(cx + s * 1.4)},{f(cy + s * 0.1)} '
            f'{f(cx)},{f(cy + s * 0.9)} Z')


def burst(cx, cy, r, color, n=12, phase=0):
    """Firework: rays with a spark at each end."""
    rays, dots = [], []
    for k in range(n):
        a = math.radians(phase + k * 360 / n)
        c, s = math.cos(a), math.sin(a)
        rays.append(f'M{f(cx + c * r * 0.32)},{f(cy + s * r * 0.32)} L{f(cx + c * r * 0.78)},{f(cy + s * r * 0.78)}')
        dots.append(circle(cx + c * r, cy + s * r, r * 0.07))
    return [P(' '.join(rays), stroke=color, width=r * 0.09, cap='round'), P(' '.join(dots), fill=color)]


# Eighth note around its head at (0, 0), about 60 units high.
NOTE = [G([P(ellipse(0, 0, 12, 8.5))], rotation=-22), P(rect(8.5, -48, 4.5, 48)),
        P('M13,-48 c2,10 14,12 14,26 c0,6 -2,10 -5,13 c2,-8 0,-16 -9,-19 Z')]


def note(x, y, scale, color, rotation=0):
    def paint(nodes):
        out = []
        for n in nodes:
            if isinstance(n, G):
                out.append(G(paint(n.children), rotation=n.rotation))
            else:
                out.append(P(n.d, fill=color))
        return out
    return G(paint(NOTE), rotation=rotation, translate=(x, y), scale=scale)


def balloon(cx, cy, rx, ry, color, string_color):
    """Balloon around (cx, cy) with its knot and a wavy string below."""
    bottom = cy + ry
    return [P(f'M{f(cx)},{f(bottom + 6)} q-10,16 0,30 q10,14 -2,30', stroke=string_color, width=3, cap='round'),
            P(polygon([(cx - 6, bottom + 8), (cx, bottom - 2), (cx + 6, bottom + 8)]), fill=color),
            P(ellipse(cx, cy, rx, ry), fill=color),
            G([P(ellipse(cx - rx * 0.4, cy - ry * 0.4, rx * 0.18, ry * 0.28), fill='#FFFFFF', alpha=0.5)],
              rotation=30, pivot=(cx - rx * 0.4, cy - ry * 0.4))]


PARTY = ['#FF5FA2', '#FFD23F', '#3EC6FF', '#6CBF45', '#B58CFF']


# ---------------------------------------------------------------- decorations

# The roof's upper edge runs at 45 degrees: y = ROOF_TOP + |x - CX|, from x = 196 to 440. The chimney stands on the left
# slope between x = 221 and 263.
ROOF_TOP = 133
SNOW_DEPTH = 25


def snow_shapes():
    def top(x):
        return ROOF_TOP - SNOW_DEPTH + abs(x - CX)

    def under(x):
        return ROOF_TOP + abs(x - CX)

    left, right = 206, 432
    shapes = [
        polygon([(255, top(255)), (CX, top(CX)), (right, top(right)), (right, under(right)), (CX, under(CX)),
                 (255, under(255))]),
        polygon([(left, top(left)), (231, top(231)), (231, under(231)), (left, under(left))]),
        circle(right, (top(right) + under(right)) / 2, SNOW_DEPTH / 2),
        circle(left, (top(left) + under(left)) / 2, SNOW_DEPTH / 2),
        # cap on the chimney
        'M216,161 q2,-18 26,-17 q22,-1 24,17 q-6,6 -12,1 q-6,7 -12,0 q-6,7 -12,0 q-8,6 -14,-1 Z',
    ]
    # drops hanging over the roof's edge
    shapes += [circle(x, under(x) - 2, r) for x, r in ((278, 6), (298, 7.5), (344, 7), (372, 6), (402, 7.5), (218, 6.5))]
    return shapes

def christmas(t):
    out = []
    # Fairy lights hanging from the inner arc of the headphones.
    colors = ['#E63946', '#2BB673', '#FFD23F', '#3A86FF']
    for i, a in enumerate([-152, -137, -122, -107, -90, -73, -58, -43, -28]):
        rad = math.radians(a)
        bx, by = CX + 140 * math.cos(rad), CY + 140 * math.sin(rad)
        out.append(G([P(rect(bx - 5, by - 14, 10, 7), fill='#555555'),
                      P(ellipse(bx, by + 1, 8.5, 12), fill=colors[i % 4])],
                     rotation=a + 90, pivot=(bx, by)))
    # Snow resting on the roof's upper edge, interrupted by the chimney, and a cap on the chimney. On light surfaces
    # a shadow below gives the white an edge.
    # Separate paths: overlapping shapes of opposite direction in one path would cut holes.
    if t['snow_shadow']:
        out.append(G([P(s, fill=t['snow_shadow']) for s in snow_shapes()], translate=(0, 4)))
    out += [P(s, fill='#FFFFFF') for s in snow_shapes()]
    # Bauble instead of the "o".
    out.append(P(f'M{f(OX - 6)},{f(OY - OR - 26)} q6,-14 12,0', stroke='#C9A227', width=5, cap='round'))
    out.append(P(rect(OX - 17, OY - OR - 14, 34, 18, 3), fill='#E0B33A'))
    out.append(P(circle(OX, OY + 2, OR), fill='#D62839'))
    out.append(P(f'M{f(OX - OR + 6)},{f(OY + 2)} q{f(OR - 6)},26 {f(2 * OR - 12)},0',
                 stroke='#F2D06B', width=9, cap='round'))
    out.append(G([P(ellipse(OX - 24, OY - 24, 13, 20), fill='#FFFFFF', alpha=0.55)],
                 rotation=35, pivot=(OX - 24, OY - 24)))
    return out


def easter(t):
    out = []
    # Bunny ears on the roof.
    for rotation, dx in ((-14, -20), (14, 20)):
        x0, y0 = CX + dx, 108
        out.append(G([P(ellipse(x0, y0, 19, 52), fill=t['fg']),
                      P(ellipse(x0, y0 + 4, 9, 38), fill='#F4A7B9')],
                     rotation=rotation, pivot=(x0, y0 + 40)))
    # Grass with two eggs in front of the house.
    blades = []
    for i in range(30):
        x, h, lean = 212 + i * 7, 18 + (i * 7 % 13), -6 if i % 2 else 6
        blades.append(f'M{x},432 q{f(lean / 2)},{f(-h / 2)} {lean},{-h} q{f(-lean / 3)},{f(h / 2)} 7,{h} Z')
    out.append(P(' '.join(blades), fill='#6CBF45'))
    out.append(P(rect(210, 428, 216, 10, 5), fill='#6CBF45'))
    out.append(P(egg(250, 418, 30, 38), fill='#F06292'))
    out.append(P(egg(382, 418, 30, 38), fill='#FFD23F'))
    # Painted egg instead of the "o".
    ex, ey, ew, eh = OX, OY - 6, 112, 138
    outline = egg(ex, ey, ew, eh)
    out.append(P(outline, fill='#4FB3E8'))
    zig_top = ' '.join(f'l14,{-16 if i % 2 == 0 else 16}' for i in range(10))
    zig_bottom = ' '.join(f'l-14,{16 if i % 2 == 0 else -16}' for i in range(10))
    out.append(G([P(f'M{f(ex - 70)},{f(ey + 4)} {zig_top} l0,22 {zig_bottom} Z', fill='#FFD23F'),
                  P(circle(ex - 20, ey - 36, 9), fill='#F06292'),
                  P(circle(ex + 18, ey - 30, 9), fill='#F06292'),
                  P(circle(ex, ey - 58, 7), fill='#F06292'),
                  P(rect(ex - 70, ey + 40, 140, 13), fill='#8BC34A')],
                 clip=outline))
    return out


def halloween(t):
    dark = t is THEMES['dark']
    out = []
    # Bats leaving the chimney; one more between the emblem and the wordmark.
    bat_color = '#B58CFF' if dark else '#141420'
    out.append(bat(214, 122, 0.55, bat_color, -14))
    out.append(bat(190, 72, 0.42, bat_color, 12))
    out.append(bat(655, 70, 0.6, bat_color, -10))
    # Spider on a thread from the inner arc.
    sx, sy = 404, 190
    out.append(P(f'M{sx},96 L{sx},{sy - 12}', stroke=t['fg'], width=3))
    legs = []
    for side in (-1, 1):
        for i, dy in enumerate((-8, -2, 4, 10)):
            legs.append(f'M{sx},{f(sy + dy / 2)} q{side * 14},{-10 + i * 4} {side * 22},{dy + 6}')
    out.append(P(' '.join(legs), stroke=t['fg'], width=3.5, cap='round'))
    out.append(P(ellipse(sx, sy + 4, 11, 13), fill=t['fg']))
    out.append(P(circle(sx, sy - 10, 7), fill=t['fg']))
    # Ghost in the window, which glows green instead of orange.
    out.append(P(circle(318, 256, 24.5), fill='#B8E04A'))
    out.append(P('M318,240 c-12,0 -15,10 -15,18 l0,14 l5,-4 l5,4 l5,-4 l5,4 l5,-4 l5,4 l0,-14 c0,-8 -3,-18 -15,-18 Z',
                 fill='#FFFFFF'))
    out.append(P(circle(313, 254, 2.6) + ' ' + circle(323, 254, 2.6), fill='#222222'))
    # Jack-o'-lantern instead of the "o".
    px, py = OX, OY + 4
    rib = '#B85A00' if dark else '#9C4A00'
    glow = '#FFE066' if dark else '#3B1A00'
    out.append(P(f'M{f(px - 4)},{f(py - 58)} q-2,-18 10,-26 l8,6 q-8,6 -6,20 Z', fill='#4E7A2A'))
    out.append(P(ellipse(px - 24, py, 36, 57), fill=t['orange']))
    out.append(P(ellipse(px + 24, py, 36, 57), fill=t['orange']))
    out.append(P(ellipse(px, py, 34, 60), fill=t['orange'], stroke=rib, width=4))
    out.append(P(polygon([(px - 38, py - 6), (px - 24, py - 32), (px - 10, py - 6)]), fill=glow))
    out.append(P(polygon([(px + 10, py - 6), (px + 24, py - 32), (px + 38, py - 6)]), fill=glow))
    out.append(P(f'M{f(px - 44)},{f(py + 10)} q44,44 88,0 l-12,4 l-6,-8 l-10,10 l-10,-8 l-10,10 l-10,-8 l-10,10 '
                 f'l-10,-8 l-6,8 Z', fill=glow))
    return out


def new_year(t):
    dark = t is THEMES['dark']
    out = []
    # Fireworks in the sky above the wordmark.
    out += burst(655, 64, 54, '#FFD23F')
    out += burst(1000, 62, 60, '#FF5FA2', phase=15)
    out += burst(1440, 62, 46, '#3EC6FF', n=10)
    for x, y, r in ((815, 30, 9), (1190, 40, 11), (1320, 108, 7), (560, 22, 7)):
        out.append(sparkle(x, y, r, '#FFD23F' if dark else '#E0A800'))
    # Party hat on the roof's peak.
    hx, hy = CX + 6, 140
    cone = polygon([(hx - 28, hy), (hx, hy - 84), (hx + 28, hy)])
    stripes = ' '.join(polygon([(hx - 40, hy - 14 - 22 * i), (hx + 40, hy - 30 - 22 * i), (hx + 40, hy - 20 - 22 * i),
                                (hx - 40, hy - 4 - 22 * i)]) for i in range(4))
    out.append(G([P(cone, fill='#3A86FF'), G([P(stripes, fill='#FFD23F')], clip=cone),
                  P(circle(hx, hy - 86, 9), fill='#FF5FA2')], rotation=-10, pivot=(hx, hy)))
    # A clock just before midnight instead of the "o".
    ink = '#141420'
    out.append(P(circle(OX, OY, 52), fill='#FFFFFF' if dark else '#FFF8EE', stroke=t['orange'], width=17))
    ticks = []
    for k in range(12):
        a = math.radians(k * 30 - 90)
        r0 = 30 if k % 3 == 0 else 35
        ticks.append(f'M{f(OX + r0 * math.cos(a))},{f(OY + r0 * math.sin(a))} '
                     f'L{f(OX + 40 * math.cos(a))},{f(OY + 40 * math.sin(a))}')
    out.append(P(' '.join(ticks), stroke=ink, width=4, cap='round'))
    for a, length, width in ((-92, 22, 7), (-102, 34, 4.5)):
        r = math.radians(a)
        out.append(P(f'M{f(OX)},{f(OY)} L{f(OX + length * math.cos(r))},{f(OY + length * math.sin(r))}',
                     stroke=ink, width=width, cap='round'))
    out.append(P(circle(OX, OY, 5), fill=t['orange']))
    return out


STARS = [(612, 20, 3), (700, 52, 4), (760, 18, 2.5), (845, 70, 3), (930, 28, 4.5), (985, 96, 2.5), (1060, 44, 3),
         (1130, 88, 4), (1175, 22, 2.5), (1240, 60, 3), (1310, 30, 4), (1380, 84, 2.5), (1470, 40, 3.5), (1500, 110, 2.5),
         (30, 30, 3), (70, 75, 2.5), (110, 20, 3.5), (40, 420, 3), (90, 455, 2.5), (560, 440, 3), (600, 400, 2.5),
         (520, 470, 3.5), (25, 140, 2.5), (605, 150, 3)]


def space_day(t):
    dark = t is THEMES['dark']
    star = t['fg']
    out = [P(' '.join(circle(x, y, r) for x, y, r in STARS), fill=star, alpha=0.8)]
    for x, y, r in ((660, 95, 12), (1100, 30, 10), (1490, 75, 9)):
        out.append(sparkle(x, y, r, star))
    # Shooting star above "Loft".
    out.append(P(polygon([(1330, 34), (1235, 84), (1231, 79)]), fill=star, alpha=0.45))
    out.append(sparkle(1330, 34, 11, star))
    # An energy sword floating above "Ear": grey hilt, glowing blade.
    hx, hy = 712, 104
    blade = f'M{hx + 52},{hy} L{hx + 300},{hy}'
    out.append(G([P(blade, stroke='#3EC6FF' if dark else '#2AA8E0', width=26, cap='round', stroke_alpha=0.45),
                  P(blade, stroke='#E8FBFF' if dark else '#BDEFFF', width=11, cap='round'),
                  P(rect(hx, hy - 8, 56, 16, 3), fill='#9AA0A6'),
                  P(' '.join(rect(hx + 8 + 9 * i, hy - 8, 4, 16) for i in range(3)), fill='#3C4043'),
                  P(rect(hx + 46, hy - 11, 8, 22, 2), fill='#5F6368')],
                 rotation=-16, pivot=(hx, hy)))
    # Two suns setting in the window.
    window = circle(318, 256, 24.5)
    out.append(G([P(window, fill='#F08A4B'), P(circle(310, 253, 7), fill='#FFE9A8'), P(circle(327, 259, 5), fill='#FFF6D0'),
                  P(rect(290, 263, 60, 20), fill='#C46A2E')], clip=window))
    # Ringed planet instead of the "o": the ring's back half behind the planet, its front half in front.
    ring = dict(stroke=t['orange'], width=9, cap='round')
    out.append(G([P('M-68,0 A68,17 0 0,1 68,0', **ring)], rotation=-18, translate=(OX, OY + 4)))
    planet = circle(OX, OY + 4, 44)
    out.append(G([P(planet, fill='#8E7CFF'), P(rect(OX - 50, OY - 22, 100, 10), fill='#7563E8'),
                  P(rect(OX - 50, OY + 14, 100, 8), fill='#A99BFF'), P(rect(OX - 50, OY + 30, 100, 7), fill='#7563E8')],
                 clip=planet))
    out.append(G([P('M-68,0 A68,17 0 0,0 68,0', **ring)], rotation=-18, translate=(OX, OY + 4)))
    return out


def music_day(t):
    out = []
    for i, (x, y, s, r) in enumerate(((640, 118, 1.1, -12), (730, 62, 0.95, 10), (1040, 80, 1.15, -8),
                                      (1190, 58, 0.9, 14), (1470, 92, 1.0, -6), (880, 62, 0.85, 8))):
        out.append(note(x, y, s, PARTY[i % len(PARTY)], r))
    # Record instead of the "o".
    out.append(P(circle(OX, OY + 2, 60), fill='#18181C', stroke='#4A4A55', width=3))
    out.append(P(' '.join(circle(OX, OY + 2, r) for r in (50, 42, 34)), stroke='#3A3A44', width=2))
    out.append(P(arc(OX, OY + 2, 46, 200, 250), stroke='#FFFFFF', width=4, cap='round', stroke_alpha=0.8))
    out.append(P(circle(OX, OY + 2, 22), fill=t['orange']))
    out.append(P(circle(OX, OY + 2, 4), fill='#18181C'))
    return out


def valentine(t):
    pink = '#FF5F8F'
    out = [G([P(heart(0, 0, s), fill=pink)], rotation=r, translate=(x, y))
           for x, y, s, r in ((244, 130, 12, -12), (274, 104, 9, 10), (650, 80, 16, -10))]
    out.append(P(heart(318, 257, 13), fill='#E63956'))
    # Heart instead of the "o".
    out.append(P(heart(OX, OY - 4, 58), fill='#E63956'))
    out.append(G([P(ellipse(OX - 28, OY - 28, 10, 16), fill='#FFFFFF', alpha=0.5)], rotation=40,
                 pivot=(OX - 28, OY - 28)))
    return out


CONFETTI = [(625, 40, 20), (690, 112, -30), (760, 30, 50), (820, 90, 10), (905, 46, -45), (975, 110, 30),
            (1040, 28, -15), (1110, 72, 60), (1185, 24, 15), (1250, 100, -40), (1330, 48, 35), (1400, 108, -20),
            (1460, 30, 45), (1500, 84, -10), (40, 40, 25), (100, 90, -35), (30, 400, 40), (580, 420, -25),
            (540, 468, 20), (70, 460, -50), (600, 330, 30), (20, 250, -15)]


def carnival(t):
    out = []
    for i, (x, y, r) in enumerate(CONFETTI):
        out.append(G([P(rect(x - 7, y - 4, 14, 8, 1.5), fill=PARTY[i % len(PARTY)])], rotation=r, pivot=(x, y)))
    # Streamers curling through the sky.
    for (x0, y0, color, waves) in ((630, 86, '#FFD23F', 6), (1120, 50, '#3EC6FF', 5)):
        d = f'M{x0},{y0} ' + ' '.join(f'q15,{-22 if k % 2 == 0 else 22} 30,0' for k in range(waves))
        out.append(P(d, stroke=color, width=7, cap='round'))
    out.append(P('M420,96 q14,-10 10,14 q-4,22 16,22', stroke='#FF5FA2', width=6, cap='round'))
    # Clown's nose instead of the "o".
    out.append(P(circle(OX, OY + 2, 58), fill='#E63946'))
    out.append(G([P(ellipse(OX - 22, OY - 22, 12, 19), fill='#FFFFFF', alpha=0.55)], rotation=35,
                 pivot=(OX - 22, OY - 22)))
    return out


def birthday(t):
    out = []
    # Bunting above the wordmark.
    x0, x1, y0, sag = 625, 1500, 36, 34
    line = f'M{x0},{y0} Q{(x0 + x1) / 2},{y0 + 2 * sag} {x1},{y0}'
    out.append(P(line, stroke=t['fg'], width=3))
    flags = 11
    for i in range(flags):
        u = (i + 0.5) / flags
        x = x0 + (x1 - x0) * u
        y = y0 + 2 * sag * 2 * u * (1 - u)
        out.append(P(polygon([(x - 18, y), (x + 18, y), (x, y + 34)]), fill=PARTY[i % len(PARTY)]))
    # Candles on the roof, standing on its upper edge.
    for i, (x, h) in enumerate(((282, 40), (CX, 48), (354, 40))):
        base = 133 + abs(x - CX) + 2
        out.append(P(rect(x - 6, base - h, 12, h, 2), fill=PARTY[(i * 2) % len(PARTY)]))
        out.append(P(f'M{x - 6},{base - h + 12} l12,-6 M{x - 6},{base - h + 26} l12,-6', stroke='#FFFFFF', width=3,
                     stroke_alpha=0.7))
        fy = base - h - 4
        out.append(P(f'M{x},{fy - 20} C{x + 9},{fy - 8} {x + 7},{fy} {x},{fy} C{x - 7},{fy} {x - 9},{fy - 8} {x},{fy - 20} Z',
                     fill='#FFB703'))
        out.append(P(ellipse(x, fy - 5, 3, 5), fill='#FFF3B0'))
    # Balloon instead of the "o".
    out += balloon(OX, OY - 6, 52, 62, '#E63946', t['fg'])
    return out


HOLIDAYS = {'christmas': christmas, 'easter': easter, 'halloween': halloween, 'new_year': new_year,
            'space_day': space_day, 'music_day': music_day, 'valentine': valentine, 'carnival': carnival,
            'birthday': birthday}


# ---------------------------------------------------------------- tap particles (24 x 24, tinted at runtime)

def snowflake():
    arms = []
    for k in range(6):
        a = math.radians(k * 60 - 90)
        ex, ey = 12 + 9.5 * math.cos(a), 12 + 9.5 * math.sin(a)
        arms.append(f'M12,12 L{f(ex)},{f(ey)}')
        mx, my = 12 + 6 * math.cos(a), 12 + 6 * math.sin(a)
        for side in (-1, 1):
            b = a + side * math.radians(40)
            arms.append(f'M{f(mx)},{f(my)} L{f(mx + 3 * math.cos(b))},{f(my + 3 * math.sin(b))}')
    return [P(' '.join(arms), stroke='#FFFFFF', width=2, cap='round')]


def confetti():
    return [P('M5,17 q3,-6 7,-3 q4,3 7,-3 q2,-4 0,-8', stroke='#FFFFFF', width=2.6, cap='round'),
            P(rect(3, 4, 5, 3, 0.8), fill='#FFFFFF'), P(circle(18, 19, 1.8), fill='#FFFFFF')]


def balloon_particle():
    return [P('M12,17.5 q-2.5,2.5 0,4.5', stroke='#FFFFFF', width=1.4, cap='round'),
            P(polygon([(10.6, 18), (12, 15.5), (13.4, 18)]), fill='#FFFFFF'),
            P(ellipse(12, 9.5, 6.5, 8), fill='#FFFFFF')]


PARTICLES = {
    'ic_logo_snowflake': ('Snowflake rising from the logo\'s chimney at Christmas.', snowflake),
    'ic_logo_egg': ('Egg rising from the logo\'s chimney at Easter.', lambda: [P(egg(12, 12.5, 15, 20), fill='#FFFFFF')]),
    'ic_logo_bat': ('Bat rising from the logo\'s chimney at Halloween.',
                    lambda: [G([P(BAT, fill='#FFFFFF')], translate=(12, 13), scale=0.17)]),
    'ic_logo_star': ('Star rising from the logo\'s chimney on the space day.',
                     lambda: [sparkle(12, 12, 10, '#FFFFFF')]),
    'ic_logo_heart': ('Heart rising from the logo\'s chimney on Valentine\'s Day.',
                      lambda: [P(heart(12, 12.8, 8.2), fill='#FFFFFF')]),
    'ic_logo_confetti': ('Streamer and confetti rising from the logo\'s chimney at carnival.', confetti),
    'ic_logo_balloon': ('Balloon rising from the logo\'s chimney on the app\'s birthday.', balloon_particle),
}


# ---------------------------------------------------------------- base logo

def base_logo(name):
    root = ET.parse(os.path.join(DRAWABLE, name + '.xml')).getroot()
    group = root.find('group')
    assert float(group.get(A + 'translateX')) == BASE_TX and float(group.get(A + 'translateY')) == BASE_TY
    paths = []
    for p in group.findall('path'):
        d = p.get(A + 'pathData')
        assert not re.search(r'[a-zA-BD-LN-Y]', d), 'only absolute M, C and Z are expected in the traced logo'
        kept = [s for s in re.split(r'(?=M)', d) if s and not in_o(s)]
        paths.append(dict(d=''.join(kept), fill=p.get(A + 'fillColor'), even_odd=p.get(A + 'fillType') == 'evenOdd'))
    return root, paths


def in_o(subpath):
    nums = [float(n) for n in re.findall(r'-?\d+\.?\d*', subpath)]
    xs, ys = [x + BASE_TX for x in nums[0::2]], [y + BASE_TY for y in nums[1::2]]
    x0, x1, y0, y1 = O_BOX
    return min(xs) >= x0 and max(xs) <= x1 and min(ys) >= y0 and max(ys) <= y1


# ---------------------------------------------------------------- writers

def android(nodes, indent):
    out = []
    pad = ' ' * indent
    for n in nodes:
        if isinstance(n, G):
            attrs = []
            if n.rotation:
                attrs.append(f'android:rotation="{f(n.rotation)}"')
            if n.pivot != (0, 0):
                attrs += [f'android:pivotX="{f(n.pivot[0])}"', f'android:pivotY="{f(n.pivot[1])}"']
            if n.scale != 1:
                attrs += [f'android:scaleX="{f(n.scale)}"', f'android:scaleY="{f(n.scale)}"']
            if n.translate != (0, 0):
                attrs += [f'android:translateX="{f(n.translate[0])}"', f'android:translateY="{f(n.translate[1])}"']
            out.append(f'{pad}<group' + ''.join(f'\n{pad}    {a}' for a in attrs) + '>')
            if n.clip:
                out.append(f'{pad}    <clip-path android:pathData="{n.clip}" />')
            out += android(n.children, indent + 4)
            out.append(f'{pad}</group>')
        else:
            attrs = []
            if n.fill:
                attrs.append(f'android:fillColor="{n.fill}"')
            if n.alpha is not None:
                attrs.append(f'android:fillAlpha="{f(n.alpha)}"')
            if n.stroke:
                attrs += [f'android:strokeColor="{n.stroke}"', f'android:strokeWidth="{f(n.width)}"']
            if n.stroke_alpha is not None:
                attrs.append(f'android:strokeAlpha="{f(n.stroke_alpha)}"')
            if n.cap:
                attrs.append(f'android:strokeLineCap="{n.cap}"')
            if n.join:
                attrs.append(f'android:strokeLineJoin="{n.join}"')
            attrs.append(f'android:pathData="{n.d}"')
            out.append(f'{pad}<path' + ''.join(f'\n{pad}    {a}' for a in attrs) + ' />')
    return out


def svg(nodes, defs):
    out = []
    for n in nodes:
        if isinstance(n, G):
            (tx, ty), (px, py) = n.translate, n.pivot
            transform = f'translate({f(tx + px)},{f(ty + py)}) rotate({f(n.rotation)}) scale({f(n.scale)}) translate({f(-px)},{f(-py)})'
            clip = ''
            if n.clip:
                cid = f'clip{len(defs)}'
                defs.append(f'<clipPath id="{cid}"><path d="{n.clip}"/></clipPath>')
                clip = f' clip-path="url(#{cid})"'
            out.append(f'<g transform="{transform}"><g{clip}>' + ''.join(svg(n.children, defs)) + '</g></g>')
        else:
            attrs = [f'fill="{n.fill or "none"}"']
            if n.alpha is not None:
                attrs.append(f'fill-opacity="{n.alpha}"')
            if n.stroke:
                attrs += [f'stroke="{n.stroke}"', f'stroke-width="{n.width}"']
            if n.stroke_alpha is not None:
                attrs.append(f'stroke-opacity="{n.stroke_alpha}"')
            if n.cap:
                attrs.append(f'stroke-linecap="{n.cap}"')
            if n.join:
                attrs.append(f'stroke-linejoin="{n.join}"')
            out.append(f'<path {" ".join(attrs)} d="{n.d}"/>')
    return out


def write_logo(holiday, theme, svg_dir):
    t = THEMES[theme]
    root, paths = base_logo(t['base'])
    name = f'logo_wide_{holiday}{t["suffix"]}'
    vw, vh = root.get(A + 'viewportWidth'), root.get(A + 'viewportHeight')
    decoration = HOLIDAYS[holiday](t)
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        f'<!-- Generated by tools/holiday-logos/generate.py from {t["base"]}.xml ({holiday}); do not edit by hand. -->',
        '<!-- Long paths are fine here: traced artwork, rendered once per size and cached. -->',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        '    xmlns:tools="http://schemas.android.com/tools"',
        '    tools:ignore="VectorPath"',
        f'    android:width="{root.get(A + "width")}"',
        f'    android:height="{root.get(A + "height")}"',
        f'    android:viewportWidth="{vw}"',
        f'    android:viewportHeight="{vh}">',
        '    <group',
        f'        android:translateX="{BASE_TX}"',
        f'        android:translateY="{BASE_TY}">',
    ]
    for p in paths:
        lines.append('        <path')
        lines.append(f'            android:fillColor="{p["fill"]}"')
        if p['even_odd']:
            lines.append('            android:fillType="evenOdd"')
        lines.append(f'            android:pathData="{p["d"]}" />')
    lines.append('    </group>')
    lines += android(decoration, 4)
    lines.append('</vector>')
    with open(os.path.join(DRAWABLE, name + '.xml'), 'w') as out:
        out.write('\n'.join(lines) + '\n')
    if svg_dir:
        defs = []
        body = svg(decoration, defs)
        base = ''.join(f'<path fill="{p["fill"]}" fill-rule="{"evenodd" if p["even_odd"] else "nonzero"}" d="{p["d"]}"/>'
                       for p in paths)
        with open(os.path.join(svg_dir, name + '.svg'), 'w') as out:
            out.write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}" width="{vw}" height="{vh}">'
                      f'<defs>{"".join(defs)}</defs><g transform="translate({BASE_TX},{BASE_TY})">{base}</g>'
                      f'{"".join(body)}</svg>\n')


def write_particle(name, description, nodes):
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        f'<!-- {description} Generated by tools/holiday-logos/generate.py; tinted at runtime. -->',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        '    android:width="24dp"',
        '    android:height="24dp"',
        '    android:viewportWidth="24"',
        '    android:viewportHeight="24">',
    ] + android(nodes, 4) + ['</vector>']
    with open(os.path.join(DRAWABLE, name + '.xml'), 'w') as out:
        out.write('\n'.join(lines) + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--svg', metavar='DIR', help='also write SVG copies of the logos into DIR')
    args = parser.parse_args()
    if args.svg:
        os.makedirs(args.svg, exist_ok=True)
    for holiday in HOLIDAYS:
        for theme in THEMES:
            write_logo(holiday, theme, args.svg)
    for name, (description, build) in PARTICLES.items():
        write_particle(name, description, build())


if __name__ == '__main__':
    main()
