#!/usr/bin/env python3
"""Génère les animations Lottie de l'appli (res/raw/lt_*.json).

Usage : python3 tools/make_lottie.py [dossier de sortie]
Tout est dessiné ici (formes vectorielles simples, aucune ressource externe) : pas de question de licence.
Les boucles sont calculées pour être sans couture (périodes qui divisent la durée totale).
"""
import json
import math
import os
import random
import sys

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "raw")
FR = 30


# ───────────── briques Lottie ─────────────

def hexc(h, a=1.0):
    h = h.lstrip("#")
    return [int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)] + [a]


def P(v):
    return {"a": 0, "k": v}


def A(kfs):
    return {"a": 1, "k": kfs}


def kf(t, v, hold=False, ease=None):
    d = {"t": t, "s": v if isinstance(v, list) else [v]}
    if hold:
        d["h"] = 1
    if not hold:
        ease = ease or (0.0, 0.0, 1.0, 1.0)  # interpolation linéaire explicite (tous les moteurs ne la déduisent pas)
        d["i"] = {"x": [ease[2]], "y": [ease[3]]}
        d["o"] = {"x": [ease[0]], "y": [ease[1]]}
    return d


EASE = (0.45, 0.0, 0.55, 1.0)
EASE_OUT = (0.2, 0.0, 0.2, 1.0)


def _p(v):
    return v if isinstance(v, dict) else P(list(v) if isinstance(v, (tuple, list)) else v)


def tr_item(p=(0, 0), a=(0, 0), s=(100, 100), r=0, o=100):
    return {"ty": "tr", "p": _p(p), "a": _p(a), "s": _p(s), "r": _p(r), "o": _p(o), "sk": P(0), "sa": P(0), "nm": "t"}


def grp(items, p=(0, 0), a=(0, 0), s=(100, 100), r=0, o=100, nm="g"):
    return {"ty": "gr", "nm": nm, "it": list(items) + [tr_item(p, a, s, r, o)], "np": len(items), "bm": 0}


def ell(x, y, w, h=None):
    return {"ty": "el", "d": 1, "s": P([w, h if h is not None else w]), "p": P([x, y]), "nm": "e"}


def rect(x, y, w, h, r=0):
    return {"ty": "rc", "d": 1, "s": P([w, h]), "p": P([x, y]), "r": P(r), "nm": "r"}


def path(pts, closed=False, i=None, o=None):
    n = len(pts)
    return {"ty": "sh", "nm": "p", "ks": P({"i": i or [[0, 0]] * n, "o": o or [[0, 0]] * n, "v": [list(p) for p in pts], "c": closed})}


def fill(col, op=100):
    return {"ty": "fl", "c": P(col), "o": _p(op), "r": 1, "bm": 0, "nm": "f"}


def stroke(col, w, op=100):
    return {"ty": "st", "c": P(col), "o": _p(op), "w": P(w), "lc": 2, "lj": 2, "bm": 0, "nm": "s"}


def radial(col, a0, a1, radius):
    """Remplissage en dégradé radial : opacité a0 % au centre, a1 % au bord."""
    r, g, b = col[:3]
    return {"ty": "gf", "o": P(100), "r": 1, "bm": 0, "nm": "gf", "t": 2, "s": P([0, 0]), "e": P([radius, 0]),
            "g": {"p": 2, "k": P([0, r, g, b, 1, r, g, b, 0, a0 / 100, 1, a1 / 100])}}


def trim(s, e, o=0):
    return {"ty": "tm", "s": _p(s), "e": _p(e), "o": P(o), "m": 1, "nm": "tm"}


def layer(name, shapes, ind=1, op=300, st=0, ks=None):
    return {
        "ddd": 0, "ind": ind, "ty": 4, "nm": name, "sr": 1,
        "ks": ks or {"o": P(100), "r": P(0), "p": P([0, 0, 0]), "a": P([0, 0, 0]), "s": P([100, 100, 100])},
        "ao": 0, "shapes": shapes, "ip": 0, "op": op, "st": st, "bm": 0,
    }


def _add_end_values(node):
    """Ajoute la valeur de fin « e » à chaque image clé (ancien format, lu par tous les moteurs ; Lottie Android accepte les deux)."""
    if isinstance(node, dict):
        if node.get("a") == 1 and isinstance(node.get("k"), list):
            ks = node["k"]
            for a, b in zip(ks, ks[1:]):
                if not a.get("h"):
                    a["e"] = b["s"]
        for v in node.values():
            _add_end_values(v)
    elif isinstance(node, list):
        for v in node:
            _add_end_values(v)


def comp(name, w, h, op, layers):
    for i, l in enumerate(layers):
        l["ind"] = i + 1
    pass  # format récent : pas de valeur de fin, Lottie Android la déduit de l image clé suivante
    return {"v": "5.7.0", "fr": FR, "ip": 0, "op": op, "w": w, "h": h, "nm": name, "ddd": 0, "assets": [], "layers": layers}


def save(name, c):
    os.makedirs(OUT, exist_ok=True)
    p = os.path.join(OUT, name + ".json")
    with open(p, "w") as f:
        json.dump(c, f, separators=(",", ":"))
    print(f"{name}.json  {os.path.getsize(p) / 1024:.1f} Ko")


# ───────────── mouvements ─────────────

def lerp(a, b, u):
    if isinstance(a, (list, tuple)):
        return [x + (y - x) * u for x, y in zip(a, b)]
    return a + (b - a) * u


def travel(a, b, T, phase, total):
    """Va de a à b en T images, en boucle ; `phase` décale le départ. Aux retours, la valeur saute (hors écran)."""
    def val(t):
        return lerp(a, b, ((t + phase) % T) / T)

    out = [kf(0, val(0))]
    k = 1
    while True:
        w = k * T - phase
        k += 1
        if w <= 0:
            continue
        if w >= total:
            break
        out.append(kf(w, b if isinstance(b, list) else list(b) if isinstance(b, tuple) else b, hold=True))
        if w + 1 < total:
            out.append(kf(w + 1, val(w + 1)))
    out.append(kf(total, val(total)))
    # les valeurs vectorielles doivent être des listes
    for k_ in out:
        k_["s"] = list(k_["s"])
    return A(out)


def sine(mid, amp, T, phase, total, dim=1):
    """Oscillation sinusoïdale (échantillonnée 8 fois par période)."""
    step = T / 8
    ts = []
    t = 0.0
    while t < total - 1e-6:
        ts.append(t)
        t += step
    ts.append(total)

    def val(t):
        s = math.sin(2 * math.pi * (t + phase) / T)
        if dim == 1:
            return mid + amp * s
        return [m + a * s for m, a in zip(mid, amp)]

    return A([kf(round(t, 3), val(t)) for t in ts])


def steps(pairs, total):
    """Valeurs par paliers : [(t, valeur), ...]."""
    ks = [kf(t, v, hold=True) for t, v in pairs]
    if pairs[-1][0] < total:
        ks.append(kf(total, pairs[-1][1], hold=True))
    return A(ks)


# ───────────── formes ─────────────

def cloud_shapes():
    """Nuage centré sur (0,0), environ 90 × 50."""
    return [rect(0, 12, 84, 18, 9), ell(-24, 4, 30), ell(-2, -8, 40), ell(24, 1, 32)]


def star_pts(r, n=4, k=0.38):
    pts = []
    for i in range(n * 2):
        ang = math.pi * i / n - math.pi / 2
        rad = r if i % 2 == 0 else r * k
        pts.append([rad * math.cos(ang), rad * math.sin(ang)])
    return pts


def crescent(R=22.0, r=19.0, dx=10.0, dy=-7.0, n=40):
    d = math.hypot(dx, dy)
    phi = math.atan2(dy, dx)
    a = (R * R - r * r + d * d) / (2 * d)
    h = math.sqrt(max(R * R - a * a, 0))
    bx, by = a * dx / d, a * dy / d
    p1 = (bx - h * dy / d, by + h * dx / d)
    p2 = (bx + h * dy / d, by - h * dx / d)

    def arc(cx, cy, rad, p_from, p_to, via):
        a0 = math.atan2(p_from[1] - cy, p_from[0] - cx)
        a1 = math.atan2(p_to[1] - cy, p_to[0] - cx)
        sweep = (a1 - a0 + math.pi) % (2 * math.pi) - math.pi
        v = (via - a0 + math.pi) % (2 * math.pi) - math.pi
        if not (min(0, sweep) <= v <= max(0, sweep)):
            sweep = sweep - 2 * math.pi if sweep > 0 else sweep + 2 * math.pi
        return [[cx + rad * math.cos(a0 + sweep * i / n), cy + rad * math.sin(a0 + sweep * i / n)] for i in range(n + 1)]

    outer = arc(0, 0, R, p1, p2, phi + math.pi)
    inner = arc(dx, dy, r, p2, p1, phi + math.pi)
    return outer + inner[1:-1]


# ───────────── scènes (360 × 180, recadrées par l'appli) ─────────────

W, H = 360, 180
SUN = hexc("#FFC857")
ICE = hexc("#8EC9FF")
GREY = hexc("#CBD5E1")


def sun():
    total = 600
    rays = [grp([rect(0, -48, 4.5, 15, 2.25), fill(SUN, 85)], r=i * 30, nm="ray") for i in range(12)]
    turn = grp(rays, p=(285, 64), r=A([kf(0, 0), kf(total, 360)]), nm="rays")
    glow = grp([ell(0, 0, 130), radial(SUN, 42, 0, 65)], p=(285, 64), s=sine([109, 109], [9, 9], 100, 0, total, 2), nm="glow")
    disc = grp([ell(0, 0, 50), fill(SUN, 100)], p=(285, 64), nm="disc")
    return comp("sun", W, H, total, [layer("sun", [disc, turn, glow], op=total)])


def night():
    total = 240
    rnd = random.Random(7)
    stars = []
    for _ in range(15):
        x, y = rnd.uniform(14, 250), rnd.uniform(12, 150)
        r = rnd.uniform(3, 6)
        T = rnd.choice([60, 80, 120, 240])
        ph = rnd.uniform(0, T)
        stars.append(grp([path(star_pts(r), True), fill(hexc("#E8EEF7"))], p=(x, y), nm="star",
                         o=sine(62, 38, T, ph, total), s=sine([100, 100], [22, 22], T, ph, total, 2)))
    moon = grp([path(crescent(), True), fill(hexc("#E8EEF7"))], p=A([kf(0, [288, 62]), kf(120, [288, 57], ease=EASE), kf(240, [288, 62])]), r=-18, nm="moon")
    halo = grp([ell(0, 0, 120), radial(hexc("#E8EEF7"), 22, 0, 60)], p=(288, 60), nm="halo")
    return comp("night", W, H, total, [layer("night", [moon, halo] + stars, op=total)])


def clouds(color, name, alpha=100):
    total = 900
    spec = [  # (y, échelle, période, phase, opacité)
        (46, 1.15, 900, 120, 100),
        (96, 0.8, 450, 260, 80),
        (140, 0.6, 300, 40, 60),
        (70, 0.7, 900, 610, 70),
    ]
    items = []
    for y, sc, T, ph, op in spec:
        x0, x1 = -70, W + 70
        fade = A([kf(0, 100)])  # opacité constante ; la sortie se fait hors cadre
        items.append(grp([grp(cloud_shapes() + [fill(color, op * alpha / 100)], s=(sc * 100, sc * 100), nm="c")],
                         p=travel([x0, y], [x1, y], T, ph, total), nm="cloud"))
    return comp(name, W, H, total, [layer(name, items, op=total)])


def rain():
    total = 120
    rnd = random.Random(11)
    drops = []
    for _ in range(40):
        x = rnd.uniform(-10, W)
        T = rnd.choice([20, 24, 30, 40])
        ph = rnd.uniform(0, T)
        ln = 15 if T <= 24 else 10
        wd = 1.9 if T <= 24 else 1.4
        op = 70 if T <= 24 else 45
        drops.append(grp([path([[0, -ln / 2], [0, ln / 2]]), stroke(ICE, wd, op)], r=12,
                         p=travel([x, -20], [x + 26, H + 20], T, ph, total), nm="drop"))
    return comp("rain", W, H, total, [layer("rain", drops, op=total)])


def snow():
    total = 360
    rnd = random.Random(5)
    flakes = []
    for _ in range(26):
        x = rnd.uniform(0, W)
        r = rnd.uniform(1.4, 3.4)
        T = rnd.choice([120, 180, 360])
        ph = rnd.uniform(0, T)
        sway = sine(0, rnd.uniform(5, 11), rnd.choice([90, 120, 180]), rnd.uniform(0, 90), total, 1)
        sway_p = A([kf(k["t"], [k["s"][0], 0]) for k in sway["k"]])
        inner = grp([ell(0, 0, r * 2), fill(hexc("#FFFFFF"), 55 + r * 12)], p=sway_p, nm="sway")
        flakes.append(grp([inner], p=travel([x, -10], [x + 10, H + 10], T, ph, total), nm="flake"))
    return comp("snow", W, H, total, [layer("snow", flakes, op=total)])


def storm():
    total = 240
    bolt_pts = [[4, 0], [-14, 28], [-3, 28], [-13, 56], [15, 20], [3, 20], [11, 0]]
    seq = [(0, 0), (60, 100), (62, 0), (64, 100), (66, 0), (68, 60), (74, 0), (170, 100), (172, 0), (175, 80), (181, 0)]
    flash = steps(seq, total)
    flash2 = steps([(t, v * 0.14) for t, v in seq], total)
    bolt = grp([path(bolt_pts, True), fill(hexc("#FDE68A"))], p=(268, 52), o=flash, nm="bolt")
    bolt2 = grp([path(bolt_pts, True), fill(hexc("#FDE68A"))], p=(120, 40), s=(70, 70), o=steps([(0, 0), (170, 100), (172, 0), (175, 80), (181, 0)], total), nm="bolt2")
    veil = grp([rect(W / 2, H / 2, W, H), fill(hexc("#FFFFFF"))], o=flash2, nm="veil")
    return comp("storm", W, H, total, [layer("storm", [bolt, bolt2, veil], op=total)])


def fog():
    total = 300
    bands = []
    rows = [58, 84, 110, 134, 158]
    for i, y in enumerate(rows):
        T = 300 if i % 2 == 0 else 150
        for j, x in enumerate((20, 180, 340)):
            bands.append(grp([ell(0, 0, 320), radial(GREY, 30 + (i % 3) * 6, 0, 160)], s=(100, 20),
                             p=sine([x, y], [26, 0], T, i * 47 + j * 31, total, 2), nm="band"))
    return comp("fog", W, H, total, [layer("fog", bands, op=total)])


def wind():
    total = 180
    rnd = random.Random(3)
    streaks = []
    for i in range(8):
        y = 22 + i * 19 + rnd.uniform(-4, 4)
        T = [45, 60, 90][i % 3]
        ph = rnd.uniform(0, T)
        ln = rnd.uniform(55, 130)
        op = rnd.choice([40, 55, 70])
        streaks.append(grp([path([[-ln / 2, 0], [ln / 2, 0]]), stroke(hexc("#FFFFFF"), 2.4, op)],
                           p=travel([-ln, y], [W + ln, y], T, ph, total), nm="streak"))
    return comp("wind", W, H, total, [layer("wind", streaks, op=total)])


# ───────────── icônes (120 × 120 / 100 × 100) ─────────────

def umbrella():
    total = 120
    blue, dark = hexc("#38BDF8"), hexc("#0EA5E9")
    arc = [[60 + 40 * math.cos(math.pi + math.pi * i / 24), 58 + 36 * math.sin(math.pi + math.pi * i / 24)] for i in range(25)]
    canopy_pts = arc + [[82, 62], [60, 56], [38, 62]]
    ribs = [grp([path([[60, 22], [60 + dx * 0.55, 40], [60 + dx, 58]]), stroke(dark, 2.2, 90)], nm="rib") for dx in (-34, -17, 0, 17, 34)]
    open_x = A([kf(0, 14, ease=EASE_OUT), kf(18, 106, ease=EASE), kf(26, 100), kf(98, 100, ease=EASE), kf(110, 14), kf(120, 14)])
    canopy = grp([grp([path(canopy_pts, True), fill(blue)], nm="c")] + ribs, p=(60, 58), a=(60, 58), s=A([kf(0, [14, 100], ease=EASE_OUT), kf(18, [106, 100], ease=EASE), kf(26, [100, 100]), kf(98, [100, 100], ease=EASE), kf(110, [14, 100]), kf(120, [14, 100])]), nm="canopy")
    handle = grp([path([[60, 58], [60, 92]], i=[[0, 0], [0, 0]], o=[[0, 0], [0, 0]]), stroke(hexc("#E2E8F0"), 4.5)], nm="handle")
    hook = grp([path([[60, 90], [54, 99], [47, 92]], i=[[0, 0], [3, 3], [0, 4]], o=[[0, 4], [-4, 3], [0, 0]]), stroke(hexc("#E2E8F0"), 4.5)], nm="hook")
    sway = A([kf(0, 0), kf(30, 0), kf(50, -4, ease=EASE), kf(74, 4, ease=EASE), kf(98, 0, ease=EASE), kf(120, 0)])
    body = grp([canopy, handle, hook], p=(60, 96), a=(60, 96), r=sway, nm="body")
    drops = []
    for x, T, ph in ((16, 24, 0), (103, 30, 12), (112, 40, 25)):
        drops.append(grp([path([[0, -5], [0, 5]]), stroke(ICE, 2, 80)], r=10, p=travel([x, 8], [x + 8, 118], T, ph, total), nm="drop"))
    return comp("umbrella", 120, 120, total, [layer("umbrella", [body] + drops, op=total)])


def refresh():
    total = 45
    col = hexc("#38BDF8")
    arc = grp([ell(0, 0, 60), stroke(col, 7), trim(0, 72)], p=(50, 50), r=A([kf(0, 0), kf(total, 360)]), nm="arc")
    ring = grp([ell(0, 0, 60), stroke(col, 7, 18)], p=(50, 50), nm="ring")
    dot = grp([ell(0, 0, 11), fill(col)], p=(50, 50), s=sine([100, 100], [14, 14], 45, 0, total, 2), nm="dot")
    return comp("refresh", 100, 100, total, [layer("refresh", [dot, arc, ring], op=total)])


def check():
    total = 48
    col = hexc("#34D399")
    ring = grp([ell(0, 0, 76), stroke(col, 6), trim(0, A([kf(0, 0, ease=EASE), kf(18, 100)]))], p=(50, 50), r=-90, nm="ring")
    tick = grp([path([[30, 52], [44, 66], [70, 36]]), stroke(col, 7), trim(0, A([kf(14, 0, ease=EASE), kf(30, 100)]))], nm="tick")
    pop = grp([ring, tick], p=(50, 50), a=(50, 50), s=A([kf(0, [100, 100]), kf(28, [100, 100], ease=EASE), kf(34, [110, 110], ease=EASE), kf(42, [100, 100])]), nm="pop")
    return comp("check", 100, 100, total, [layer("check", [pop], op=total)])


def cross():
    total = 48
    col = hexc("#F87171")
    ring = grp([ell(0, 0, 76), stroke(col, 6), trim(0, A([kf(0, 0, ease=EASE), kf(18, 100)]))], p=(50, 50), r=-90, nm="ring")
    l1 = grp([path([[34, 34], [66, 66]]), stroke(col, 7), trim(0, A([kf(14, 0, ease=EASE), kf(24, 100)]))], nm="l1")
    l2 = grp([path([[66, 34], [34, 66]]), stroke(col, 7), trim(0, A([kf(20, 0, ease=EASE), kf(30, 100)]))], nm="l2")
    shake = A([kf(0, 0), kf(30, 0), kf(34, -7, ease=EASE), kf(38, 7, ease=EASE), kf(42, -3, ease=EASE), kf(46, 0)])
    return comp("cross", 100, 100, total, [layer("cross", [grp([ring, l1, l2], p=(50, 50), a=(50, 50), r=shake, nm="all")], op=total)])


if __name__ == "__main__":
    save("lt_sun", sun())
    save("lt_night", night())
    save("lt_clouds", clouds(GREY, "clouds"))
    save("lt_clouds_dark", clouds(hexc("#7E8DA0"), "clouds_dark"))
    save("lt_rain", rain())
    save("lt_snow", snow())
    save("lt_storm", storm())
    save("lt_fog", fog())
    save("lt_wind", wind())
    save("lt_umbrella", umbrella())
    save("lt_refresh", refresh())
    save("lt_check", check())
    save("lt_cross", cross())
