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


def hand(cx, cy, h):
    u = 0.1
    p = [(0.0, 0.0)] * 21
    def s(i, x, y): p[i] = (cx + x * u, cy + y * u)
    s(0, 0, 0.8)
    for f, (mx, my) in enumerate([(-0.3, -0.2), (-0.1, -0.25), (0.1, -0.2), (0.3, -0.1)]):
        b = 5 + f * 4
        s(b, mx, my)
        if h == "fist":
            s(b + 1, mx, my - 0.3); s(b + 2, mx, my - 0.15); s(b + 3, mx, my + 0.1)
        else:
            s(b + 1, mx, my - 0.4); s(b + 2, mx, my - 0.65); s(b + 3, mx, my - 0.85)
    s(1, -0.35, 0.5); s(2, -0.6, 0.4); s(3, -0.8, 0.3)
    if h == "pinch":
        s(7, -0.42, -0.8); s(8, -0.45, -0.95); s(4, -0.47, -0.93)
    elif h == "fist":
        s(4, -0.3, 0.05)
    else:
        s(4, -1.0, 0.2)
    return p


class T(unittest.TestCase):
    def setUp(self):
        self.t = 1000

    def feed(self, e, ms, h="open", cx=0.5, cy=0.5, tx=None, ty=None):
        tx = cx if tx is None else tx
        ty = cy if ty is None else ty
        start = self.t
        while self.t - start < ms:
            k = (self.t - start) / ms
            e.on_hand(hand(cx + (tx - cx) * k, cy + (ty - cy) * k, h), 1.0, self.t)
            self.t += 33

    def eng(self, o, dock=()):
        return Engine(o, Config(screen_hw=0.56, dock=list(dock)))

    def test_move(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 600, tx=0.6)
        self.assertGreater(o.last[0], 0.65)
        x = o.last[0]
        self.feed(e, 3000, cx=0.6, tx=0.57)
        self.assertLess(o.last[0], x - 0.01)

    def test_tap_in_place(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 400, tx=0.55); self.feed(e, 300, cx=0.55)
        x, y = o.last
        self.feed(e, 200, "pinch", cx=0.55); self.feed(e, 300, cx=0.55)
        self.assertEqual(o.log, ["tap"])
        self.assertLess(math.hypot(o.tap_at[0] - x, o.tap_at[1] - y), 0.01)

    def test_long_drag_fist(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 1000, "pinch"); self.feed(e, 300)
        self.assertEqual(o.log, ["long"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 600, "pinch", ty=0.4); self.feed(e, 300, cy=0.4)
        self.assertEqual(o.log, ["dragStart", "dragMove", "dragEnd"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 1500, "fist"); self.feed(e, 300)
        self.assertEqual(o.log, [])

    def test_dock(self):
        o = Fake(); e = self.eng(o, [DockItem(0.45, 0.45, 0.55, 0.55, "back", "◀", "VOLTAR")])
        self.feed(e, 500); self.feed(e, 200, "pinch"); self.feed(e, 300)
        self.assertEqual(o.log, ["nav:back"])
        o = Fake(); e = self.eng(o, [DockItem(0.45, 0.45, 0.55, 0.55, "scroll_down", "▼", "ROLAR")])
        self.feed(e, 500); self.feed(e, 1000, "pinch"); self.feed(e, 300)
        self.assertTrue(len(o.log) >= 3 and all(a == "step1" for a in o.log), o.log)
        self.assertEqual(len(pc_dock()), 5)

    def test_noise(self):
        rnd = random.Random(7)
        for shape in ("open", "fist"):
            o = Fake(); e = self.eng(o)
            for _ in range(300):
                p = [(x + rnd.gauss(0, 0.002), y + rnd.gauss(0, 0.002)) for x, y in hand(0.5, 0.5, shape)]
                e.on_hand(p, 1.0, self.t); self.t += 33
            self.assertEqual(o.log, [], shape)
            self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.05, shape)


if __name__ == "__main__":
    unittest.main()
