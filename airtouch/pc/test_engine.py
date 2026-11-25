"""Testes rápidos do cérebro dos gestos (rode: python test_engine.py)."""
import math
import random
import unittest

from engine import Config, Engine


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
    def scroll_begin(self, x, y): self.log.append("scrollBegin")
    def scroll_move(self, x, y):
        if not self.log or self.log[-1] != "scrollMove": self.log.append("scrollMove")
    def scroll_end(self, x, y): self.log.append("scrollEnd")
    def nav(self, n): self.log.append("nav:" + n)


def hand(cx, cy, h):
    """point = indicador + polegar aberto; rest = polegar encostado no lado; pinch = polegar na ponta."""
    u = 0.1
    p = [(0.0, 0.0)] * 21
    def s(i, x, y): p[i] = (cx + x * u, cy + y * u)
    s(0, 0, 0.8)
    mcp = [(-0.3, -0.2), (-0.1, -0.25), (0.1, -0.2), (0.3, -0.1)]
    ext = {"point": [1, 0, 0, 0], "rest": [1, 0, 0, 0], "pinch": [1, 0, 0, 0], "scroll": [1, 1, 0, 0],
           "fist": [0, 0, 0, 0], "palm": [1, 1, 1, 1]}[h]
    for f in range(4):
        b = 5 + f * 4
        mx, my = mcp[f]
        s(b, mx, my)
        if ext[f]:
            s(b + 1, mx, my - 0.4); s(b + 2, mx, my - 0.65); s(b + 3, mx, my - 0.85)
        else:
            s(b + 1, mx, my - 0.3); s(b + 2, mx, my - 0.15); s(b + 3, mx, my + 0.1)
    s(1, -0.35, 0.5); s(2, -0.6, 0.4); s(3, -0.8, 0.3)
    if h == "rest":
        s(4, -0.42, -0.35)
    elif h == "fist":
        s(4, -0.3, 0.05)
    elif h == "pinch":
        s(7, -0.42, -0.8); s(8, -0.45, -0.95); s(4, -0.47, -0.93)
    else:
        s(4, -1.0, 0.2)
    return p


class T(unittest.TestCase):
    def setUp(self):
        self.t = 1000

    def feed(self, e, ms, h="point", cx=0.5, cy=0.5, tx=None, ty=None):
        tx = cx if tx is None else tx
        ty = cy if ty is None else ty
        start = self.t
        while self.t - start < ms:
            k = (self.t - start) / ms
            e.on_hand(hand(cx + (tx - cx) * k, cy + (ty - cy) * k, h), 1.0, self.t)
            self.t += 33

    def eng(self, o):
        return Engine(o, Config(screen_hw=0.56))

    def test_move_fast_and_slow(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 600, tx=0.6)
        self.assertGreater(o.last[0], 0.6)
        x = o.last[0]
        self.feed(e, 3000, cx=0.6, tx=0.63)
        self.assertGreater(o.last[0], x + 0.01)

    def test_click_in_place(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500, "rest"); self.feed(e, 400, "rest", tx=0.55); self.feed(e, 300, "rest", cx=0.55)
        x, y = o.last
        self.feed(e, 200, "point", cx=0.55); self.feed(e, 400, "rest", cx=0.55)
        self.assertEqual(o.log, ["tap"])
        self.assertLess(math.hypot(o.tap_at[0] - x, o.tap_at[1] - y), 0.01)

    def test_resting_never_clicks(self):
        for shape in ("rest", "point"):
            o = Fake(); e = self.eng(o)
            self.feed(e, 3000, shape, tx=0.6)
            self.assertEqual(o.log, [], shape)

    def test_long_and_drag(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500, "rest"); self.feed(e, 900, "pinch"); self.feed(e, 600, "rest")
        self.assertEqual(o.log, ["long"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 500, "rest"); self.feed(e, 250, "pinch"); self.feed(e, 600, "pinch", tx=0.6); self.feed(e, 600, "rest", cx=0.6)
        self.assertEqual(o.log, ["dragStart", "dragMove", "dragEnd"])

    def test_fist_not_click(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 300, "fist", tx=0.6); self.feed(e, 300, cx=0.6)
        self.assertNotIn("tap", o.log)

    def test_scroll(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 600, "scroll", ty=0.4); self.feed(e, 300, cy=0.4)
        self.assertEqual(o.log, ["scrollBegin", "scrollMove", "scrollEnd"])

    def test_fist(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); x = o.last[0]
        self.feed(e, 600, "fist", tx=0.7)
        self.assertEqual(o.log, [])
        self.assertLess(abs(o.last[0] - x), 0.005)
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 2500, "fist"); self.feed(e, 300)
        self.assertEqual(o.log, ["nav:back"])

    def test_palm_home(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 500); self.feed(e, 1500, "palm")
        self.assertEqual(o.log, ["nav:home"])

    def test_noise(self):
        rnd = random.Random(7)
        for shape in ("point", "rest", "scroll"):
            o = Fake(); e = self.eng(o)
            for _ in range(300):
                p = [(x + rnd.gauss(0, 0.002), y + rnd.gauss(0, 0.002)) for x, y in hand(0.5, 0.5, shape)]
                e.on_hand(p, 1.0, self.t); self.t += 33
            acts = [a for a in o.log if not a.startswith("scroll")]
            self.assertEqual(acts, [], shape)
            self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.04, shape)


if __name__ == "__main__":
    unittest.main()
