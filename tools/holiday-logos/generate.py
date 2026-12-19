#!/usr/bin/env python3
"""Generates the holiday variants of the wide logo and the matching tap particles as Android vector drawables.

The base is `logo_wide.xml` (dark surfaces) and `logo_wide_light.xml` (light surfaces). Each variant drops the "o" of
"Loft" from the wordmark and adds its decoration on top:

- Christmas: fairy lights on the inner arc of the headphones, snow on the roof and chimney, a bauble instead of the "o".
- Easter: bunny ears on the roof, grass with two eggs in front of the house, a painted egg instead of the "o".
- Halloween: bats leaving the chimney, a spider on a thread, a ghost in the window, a jack-o'-lantern instead of the "o".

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

    def __init__(self, d, fill=None, stroke=None, width=None, cap=None, join=None, alpha=None):
        self.d, self.fill, self.stroke, self.width, self.cap, self.join, self.alpha = d, fill, stroke, width, cap, join, alpha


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


HOLIDAYS = {'christmas': christmas, 'easter': easter, 'halloween': halloween}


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


PARTICLES = {
    'ic_logo_snowflake': ('Snowflake rising from the logo\'s chimney at Christmas.', snowflake),
    'ic_logo_egg': ('Egg rising from the logo\'s chimney at Easter.', lambda: [P(egg(12, 12.5, 15, 20), fill='#FFFFFF')]),
    'ic_logo_bat': ('Bat rising from the logo\'s chimney at Halloween.',
                    lambda: [G([P(BAT, fill='#FFFFFF')], translate=(12, 13), scale=0.17)]),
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
