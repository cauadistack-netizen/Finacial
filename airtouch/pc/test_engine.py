"""Testes rápidos do cérebro dos gestos (rode: python test_engine.py)."""
import math
import random
import unittest

from engine import Config, DockItem, Engine, pc_dock


class Fake:
    def __init__(self):
        self.log, self.last, self.tap_at = [], (0.5, 0.5), None
    def move(self, x, y): self.last = (x, y)
    def tap(self, x, y): self.log.append("tap"); self.tap_at = (x, y)
    def long_press(self, x, y): self.log.append("long")
    def drag_start(self, x, y): self.log.append("dragStart")
    def drag_move(self, x, y):
        if not self.log or self.log[-1] != "dragMove": self.log.append("dragMove")
    def drag_end(self, x, y): self.log.append("dragEnd")
    def scroll_step(self, d): self.log.append(f"step{d}")
    def nav(self, n): self.log.append("nav:" + n)
    def switch_app(self, d): self.log.append(f"switch{d}")


def hand(tx, ty, scale=1.0, pinch=False):
    """Mão apontando; ponta do indicador em (tx, ty); scale > 1 = mais perto da câmera."""
    u = 0.1
    wx, wy = tx + 0.3 * u, ty - 0.12 + 1.81 * u  # testes escritos para a "tela no ar" em y=0.45 (agora 0.33)
    p = [(0.0, 0.0)] * 21
    def s(i, x, y): p[i] = (0.5 + (wx + x * u - 0.5) * scale, 0.5 + (wy + (y - 0.8) * u - 0.5) * scale)
    s(0, 0, 0.8)
    for f, (mx, my) in enumerate([(-0.3, -0.2), (-0.1, -0.25), (0.1, -0.2), (0.3, -0.1)]):
        b = 5 + f * 4
        s(b, mx, my)
        if f == 0:
            s(b + 1, mx, my - 0.4); s(b + 2, mx, my - 0.65); s(b + 3, mx, my - 0.85)
        else:
            s(b + 1, mx, my - 0.3); s(b + 2, mx, my - 0.15); s(b + 3, mx, my + 0.1)
    s(1, -0.35, 0.5); s(2, -0.55, 0.3); s(3, -0.5, 0.05)
    if pinch:
        s(7, -0.4, -0.8); s(8, -0.42, -0.95); s(4, -0.44, -0.93)
    else:
        s(4, -0.42, -0.1)
    return p


class T(unittest.TestCase):
    def setUp(self):
        self.t = 1000

    def feed(self, e, ms, tx=0.5, ty=0.45, to_x=None, to_y=None, scale=1.0, to_scale=None, pinch=False):
        to_x = tx if to_x is None else to_x
        to_y = ty if to_y is None else to_y
        to_scale = scale if to_scale is None else to_scale
        start = self.t
        while self.t - start < ms:
            k = (self.t - start) / ms
            e.on_hand(hand(tx + (to_x - tx) * k, ty + (to_y - ty) * k, scale + (to_scale - scale) * k, pinch), 1.0, self.t)
            self.t += 33

    def push(self, e, tx=0.5, ty=0.45, hold=150):
        self.feed(e, 150, tx, ty, scale=1.0, to_scale=1.2)
        self.feed(e, hold, tx, ty, scale=1.2)
        self.feed(e, 150, tx, ty, scale=1.2, to_scale=1.0)
        self.feed(e, 400, tx, ty)

    def eng(self, o, dock=(), pinch=False):
        return Engine(o, Config(screen_hw=0.56, dock=list(dock), pinch_mode=pinch))

    def test_absolute(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600)
        self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.03)
        self.feed(e, 800, to_x=0.68); self.feed(e, 400, tx=0.68)
        self.assertLess(abs(o.last[0] - 0.8), 0.04)

    def test_push_tap(self):
        for tx, ty in ((0.6, 0.35), (0.75, 0.2)):
            o = Fake(); e = self.eng(o)
            self.feed(e, 800, tx, ty)
            x, y = o.last
            self.push(e, tx, ty)
            self.assertEqual(o.log, ["tap"])
            self.assertLess(math.hypot(o.tap_at[0] - x, o.tap_at[1] - y), 0.03)

    def test_slow_approach(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 5000, scale=1.0, to_scale=1.3); self.feed(e, 5000, scale=1.3, to_scale=1.0)
        self.assertEqual(o.log, [])

    def test_long_drag(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.push(e, hold=900)
        self.assertEqual(o.log, ["long"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 150, scale=1.0, to_scale=1.2)
        self.feed(e, 600, to_y=0.3, scale=1.2); self.feed(e, 200, ty=0.3, scale=1.2, to_scale=1.0)
        self.assertEqual(o.log, ["dragStart", "dragMove", "dragEnd"])

    def test_dock_and_pinch_mode(self):
        o = Fake(); e = self.eng(o, [DockItem(0.45, 0.45, 0.55, 0.55, "home", "⌂", "AREA")])
        self.feed(e, 600); self.push(e)
        self.assertEqual(o.log, ["nav:home"])
        o = Fake(); e = self.eng(o, pinch=True)
        self.feed(e, 600); self.push(e)
        self.assertEqual(o.log, [])
        self.feed(e, 200, pinch=True); self.feed(e, 400)
        self.assertEqual(o.log, ["tap"])
        self.assertEqual(len(pc_dock()), 2)

    def edge_swipe(self, e, fx, fy, tx, ty, hold=0):
        self.feed(e, 600, fx, fy)
        self.feed(e, 150, fx, fy, scale=1.0, to_scale=1.2)
        self.feed(e, 100, fx, fy, scale=1.2)
        self.feed(e, 250, fx, fy, to_x=tx, to_y=ty, scale=1.2)
        if hold:
            self.feed(e, hold, tx, ty, scale=1.2)
        self.feed(e, 150, tx, ty, scale=1.2, to_scale=1.0)
        self.feed(e, 300, tx, ty)

    def test_edges(self):
        cases = [((0.5, 0.74, 0.5, 0.55, 0), ["nav:home"]),
                 ((0.5, 0.74, 0.5, 0.55, 700), ["nav:recents"]),
                 ((0.35, 0.74, 0.6, 0.73, 0), ["switch1"]),
                 ((0.21, 0.45, 0.4, 0.45, 0), ["nav:back"]),
                 ((0.3, 0.16, 0.3, 0.35, 0), ["nav:notifications"]),
                 ((0.7, 0.16, 0.7, 0.35, 0), ["nav:quick_settings"]),
                 ((0.5, 0.45, 0.5, 0.3, 0), ["dragStart", "dragMove", "dragEnd"])]
        for (fx, fy, tx, ty, hold), want in cases:
            o = Fake(); e = self.eng(o)
            self.edge_swipe(e, fx, fy, tx, ty, hold)
            self.assertEqual(o.log, want, (fx, fy, tx, ty, hold))
        o = Fake(); e = self.eng(o)
        self.feed(e, 800, 0.21, 0.16); self.push(e, 0.21, 0.16)
        self.assertEqual(o.log, ["tap"])

    def test_noise(self):
        rnd = random.Random(7)
        o = Fake(); e = self.eng(o)
        for _ in range(400):
            p = [(x + rnd.gauss(0, 0.002), y + rnd.gauss(0, 0.002)) for x, y in hand(0.5, 0.45)]
            e.on_hand(p, 1.0, self.t); self.t += 33
        self.assertEqual(o.log, [])
        self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.03)


if __name__ == "__main__":
    unittest.main()
