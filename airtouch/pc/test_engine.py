"""Testes rápidos do cérebro dos gestos (rode: python test_engine.py)."""
import math
import unittest

from engine import BOTH, EYES, HAND, Config, Engine


class Fake:
    def __init__(self):
        self.log, self.last = [], (0, 0)
    def move(self, x, y): self.last = (x, y)
    def tap(self, x, y): self.log.append("tap")
    def long_press(self, x, y): self.log.append("long")
    def drag_start(self, x, y): self.log.append("dragStart")
    def drag_move(self, x, y):
        if not self.log or self.log[-1] != "dragMove": self.log.append("dragMove")
    def drag_end(self, x, y): self.log.append("dragEnd")
    def auto_scroll(self, v):
        e = "auto-" if v < 0 else ("auto+" if v > 0 else "auto0")
        if not self.log or self.log[-1] != e: self.log.append(e)
    def auto_scroll_end(self): self.log.append("autoEnd")
    def scroll_step(self, d): self.log.append(f"step{d}")
    def nav(self, n): self.log.append("nav:" + n)


def hand(cx, cy, h):
    u = 0.1
    p = [(0.0, 0.0)] * 21
    def s(i, x, y): p[i] = (cx + x * u, cy + y * u)
    s(0, 0, 0.8)
    mcp = [(-0.3, -0.2), (-0.1, -0.25), (0.1, -0.2), (0.3, -0.1)]
    ext = {"open": [1, 1, 1, 1], "pinch": [0, 1, 1, 1], "mid": [1, 0, 1, 1], "fist": [0, 0, 0, 0], "peace": [1, 1, 0, 0]}[h]
    for f in range(4):
        b = 5 + f * 4
        mx, my = mcp[f]
        s(b, mx, my)
        if ext[f]:
            s(b + 1, mx, my - 0.4); s(b + 2, mx, my - 0.65); s(b + 3, mx, my - 0.85)
        else:
            s(b + 1, mx, my - 0.3); s(b + 2, mx, my - 0.15); s(b + 3, mx, my + 0.1)
    s(1, -0.35, 0.5); s(2, -0.5, 0.3); s(3, -0.6, 0.1); s(4, -0.7, -0.05)
    if h == "pinch":
        s(7, -0.42, -0.5); s(8, -0.45, -0.55); s(4, -0.47, -0.53)
    elif h == "mid":
        s(11, -0.18, -0.55); s(12, -0.2, -0.6); s(4, -0.22, -0.58)
    elif h == "fist":
        s(4, -0.25, 0.0)
    return p


def face(tx, ty):
    p = [(0.5, 0.5)] * 478
    h, v = 0.3 + 0.4 * tx, 0.35 + 0.3 * ty
    pts = {33: (0.40, 0.46), 133: (0.46, 0.46), 468: (0.40 + 0.06 * h, 0.45 + 0.02 * v),
           159: (0.43, 0.45), 145: (0.43, 0.47), 362: (0.54, 0.46), 263: (0.60, 0.46),
           473: (0.54 + 0.06 * h, 0.45 + 0.02 * v), 386: (0.57, 0.45), 374: (0.57, 0.47), 1: (0.5, 0.55),
           234: (0.35, 0.5), 454: (0.65, 0.5), 10: (0.5, 0.35), 152: (0.5, 0.75)}
    for i, xy in pts.items():
        p[i] = xy
    return p


class T(unittest.TestCase):
    def setUp(self):
        self.t = 1000

    def feed(self, e, ms, cx=0.5, cy=0.5, h="open", tx=None, ty=None):
        tx = cx if tx is None else tx
        ty = cy if ty is None else ty
        start = self.t
        while self.t - start < ms:
            k = (self.t - start) / ms
            e.on_hand(hand(cx + (tx - cx) * k, cy + (ty - cy) * k, h), 1.0, self.t)
            self.t += 33

    def eng(self, o):
        return Engine(o, Config(mode=HAND, screen_hw=2.0))

    def test_tap(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 200, h="pinch"); self.feed(e, 300)
        self.assertEqual(o.log, ["tap"])

    def test_drag(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 500, h="pinch", tx=0.6, ty=0.6); self.feed(e, 300, cx=0.6, cy=0.6)
        self.assertEqual(o.log, ["dragStart", "dragMove", "dragEnd"])

    def test_long(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 1000, h="pinch"); self.feed(e, 300)
        self.assertEqual(o.log, ["long"])

    def test_scroll(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 400, h="mid", ty=0.3); self.feed(e, 300, cy=0.3)
        self.assertEqual(o.log, ["auto0", "auto-", "autoEnd"])

    def test_fist_back(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 2500, h="fist"); self.feed(e, 300)
        self.assertEqual(o.log, ["nav:back"])

    def test_moving_fist(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 1200, h="fist", cx=0.3, tx=0.7)
        self.assertEqual(o.log, [])

    def test_corner_hand_not_pinned(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 1500, cx=0.85, cy=0.85)
        self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.07)
        self.feed(e, 600, cx=0.85, cy=0.85, tx=0.75, ty=0.75)
        self.assertTrue(o.last[0] < 0.4 and o.last[1] < 0.4, o.last)

    def _calibrate(self, e):
        order = [(0.5, 0.5), (0.12, 0.12), (0.88, 0.12), (0.88, 0.88), (0.12, 0.88)]
        start = self.t
        while self.t - start < 1600 * 5 + 100:
            e.on_face(face(*order[min((self.t - start) // 1600, 4)]), 0, 0, self.t); self.t += 33

    def test_both_complement(self):
        o = Fake()
        e = Engine(o, Config(mode=BOTH, screen_hw=0.56))
        self._calibrate(e)

        def both(ms, gaze, h=None, blink=0.0):
            start = self.t
            while self.t - start < ms:
                e.on_hand(None if h is None else hand(0.5, 0.5, h), 1.0, self.t)
                e.on_face(face(*gaze), blink, blink, self.t)
                self.t += 33
        both(1500, (0.8, 0.3))
        self.assertLess(abs(o.last[0] - 0.8), 0.07)
        both(700, (0.8, 0.3), blink=0.9); both(300, (0.8, 0.3))
        self.assertEqual(o.log, [])                       # piscar não clica com a mão junto
        both(600, (0.8, 0.3), "open"); both(200, (0.8, 0.3), "pinch"); both(300, (0.8, 0.3), "open")
        self.assertEqual(o.log, ["tap"])
        both(1200, (0.15, 0.8), "open")                   # olhou longe: o cursor vai
        self.assertTrue(o.last[0] < 0.25 and o.last[1] > 0.7, o.last)

    def test_eyes(self):
        o = Fake()
        e = Engine(o, Config(mode=EYES))
        order = [(0.5, 0.5), (0.12, 0.12), (0.88, 0.12), (0.88, 0.88), (0.12, 0.88)]
        start = self.t
        while self.t - start < 1600 * 5 + 100:
            e.on_face(face(*order[min((self.t - start) // 1600, 4)]), 0, 0, self.t); self.t += 33
        for _ in range(60):
            e.on_face(face(0.8, 0.3), 0, 0, self.t); self.t += 33
        self.assertLess(math.hypot(o.last[0] - 0.8, o.last[1] - 0.3), 0.07)
        # preso embaixo: recentraliza e um olhar um pouco para cima já tira do fundo
        for _ in range(330):
            e.on_face(face(0.5, 1.6), 0, 0, self.t); self.t += 33
        for _ in range(60):
            e.on_face(face(0.5, 1.3), 0, 0, self.t); self.t += 33
        self.assertLess(o.last[1], 0.85)
        self.assertFalse(any(x.startswith("step") for x in o.log))
        # recalibrar funciona de novo
        e.recalibrate()
        e.on_face(face(0.5, 0.5), 0, 0, self.t); self.t += 33
        self.assertTrue(e.calibrating)


if __name__ == "__main__":
    unittest.main()
