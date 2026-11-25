"""Testes rápidos do cérebro dos gestos (rode: python test_engine.py)."""
import math
import random
import unittest

from engine import Config, DockItem, Engine, layout_menu, pc_dock, pc_menu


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
    def fling(self, d): self.log.append(f"fling{d}")
    def zoom_start(self, x, y): self.log.append("zoomStart")
    def zoom_update(self, s): self.zoom = s
    def zoom_end(self): self.log.append("zoomEnd")
    def menu_action(self, i, x, y): self.log.append("menu:" + i)
    def menu_shown(self, o): pass


def world(bend, index_up=True):
    """A mão em 3D: o que importa é o ângulo do indicador (bend 0..1 = 0°..80°; punho = 135°)."""
    ang = math.radians(80 * bend if index_up else 135)
    w = [(0.0, 0.0, 0.0)] * 21
    w[5] = (-0.02, -0.08, 0.0)
    for k, j in ((6, 0.03), (7, 0.05), (8, 0.07)):
        w[k] = (-0.02, -0.08 - math.cos(ang) * j, -math.sin(ang) * j)
    return w


def hand(tx, ty, closed=False, index_up=True, palm=False, bend=None, thumb_out=False, near=1.0):
    """Mão apontando; ponta do indicador esticado em (tx, ty); closed = dedo dobrado "tocando"."""
    bend = (1.0 if closed else 0.0) if bend is None else bend
    u = 0.1
    wx, wy = tx + 0.3 * u, ty - 0.12 + 1.81 * u
    p = [(0.0, 0.0)] * 21
    def s(i, x, y): p[i] = (wx + x * u, wy + (y - 0.8) * u)
    s(0, 0, 0.8)
    for f, (mx, my) in enumerate([(-0.3, -0.2), (-0.1, -0.25), (0.1, -0.2), (0.3, -0.1)]):
        b = 5 + f * 4
        s(b, mx, my)
        if (f == 0 and index_up) or palm:
            k = 1 - 0.45 * bend if (f == 0 and not palm) else 1
            s(b + 1, mx, my - 0.4 * k); s(b + 2, mx, my - 0.65 * k); s(b + 3, mx, my - 0.85 * k)
        else:
            s(b + 1, mx, my - 0.3); s(b + 2, mx, my - 0.15); s(b + 3, mx, my + 0.1)
    s(1, -0.35, 0.5); s(2, -0.6, 0.35)
    if palm or thumb_out:
        s(3, -0.8, 0.15); s(4, -1.0, 0.0)
    else:
        s(3, -0.55, 0.1); s(4, -0.5, -0.1)
    # perspectiva: mais perto da câmera (k > 1) tudo se afasta do meio da imagem
    if near == 1.0:
        return p
    return [(0.5 + (x - 0.5) * near, 0.5 + (y - 0.5) * near) for (x, y) in p]


class T(unittest.TestCase):
    def setUp(self):
        self.t = 1000

    def feed(self, e, ms, tx=0.5, ty=0.45, to_x=None, to_y=None, closed=False, index_up=True, palm=False,
             bend=None, to_bend=None):
        to_x = tx if to_x is None else to_x
        to_y = ty if to_y is None else to_y
        bend = (1.0 if closed else 0.0) if bend is None else bend
        to_bend = bend if to_bend is None else to_bend
        start = self.t
        while self.t - start < ms:
            k = (self.t - start) / ms
            b = bend + (to_bend - bend) * k
            e.on_hand(hand(tx + (to_x - tx) * k, ty + (to_y - ty) * k, closed, index_up, palm, b), 1.0, self.t,
                      world(b, index_up))
            self.t += 33

    def feed_ll(self, e, ms):
        start = self.t
        while self.t - start < ms:
            e.on_hands([hand(0.5, 0.45, thumb_out=True), hand(0.75, 0.45, thumb_out=True)], 1.0, self.t,
                       [world(0, True), world(0, True)])
            self.t += 33

    def close(self, e, tx=0.5, ty=0.45, hold=150):
        self.feed(e, hold, tx, ty, closed=True)
        self.feed(e, 400, tx, ty)

    def eng(self, o, dock=()):
        return Engine(o, Config(reach=2 / 3, screen_hw=0.56, dock=list(dock)))

    def test_absolute(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600)
        self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.03)
        self.feed(e, 800, to_x=0.68); self.feed(e, 400, tx=0.68)
        self.assertLess(abs(o.last[0] - 0.8), 0.04)

    def test_touch(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 800, 0.6, 0.35); x, y = o.last
        self.close(e, 0.6, 0.35)
        self.assertEqual(o.log, ["tap"])
        self.assertLess(math.hypot(o.tap_at[0] - x, o.tap_at[1] - y), 0.02)
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.close(e, hold=900)
        self.assertEqual(o.log, ["long"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 150, closed=True); self.feed(e, 600, to_y=0.3, closed=True); self.feed(e, 300, ty=0.3)
        self.assertEqual(o.log, ["dragStart", "dragMove", "dragEnd"])

    def test_not_armed_and_fist(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 1500, closed=True)
        self.assertEqual(o.log, [])
        self.feed(e, 400); self.close(e)
        self.assertEqual(o.log, ["tap"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 1500, closed=True, index_up=False); self.feed(e, 300)
        self.assertEqual(o.log, [])

    def test_fling(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600, ty=0.5); self.feed(e, 200, ty=0.5, to_y=0.2); self.feed(e, 250, ty=0.2, to_y=0.5); self.feed(e, 600, ty=0.5)
        self.assertEqual(o.log, ["fling1"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 600, ty=0.2); self.feed(e, 200, ty=0.2, to_y=0.5); self.feed(e, 600, ty=0.5)
        self.assertEqual(o.log, ["fling-1"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 600, ty=0.55); self.feed(e, 900, ty=0.55, to_y=0.15); self.feed(e, 200, tx=0.3, ty=0.15, to_x=0.7)
        self.assertEqual(o.log, [])

    def edge_swipe(self, e, fx, fy, tx, ty, hold=0):
        self.feed(e, 600, fx, fy)
        self.feed(e, 200, fx, fy, closed=True)
        self.feed(e, 300, fx, fy, to_x=tx, to_y=ty, closed=True)
        if hold:
            self.feed(e, hold, tx, ty, closed=True)
        self.feed(e, 300, tx, ty)

    def test_edges(self):
        cases = [((0.5, 0.74, 0.5, 0.55, 0), ["nav:home"]),
                 ((0.5, 0.74, 0.5, 0.55, 700), ["nav:recents"]),
                 ((0.35, 0.74, 0.6, 0.73, 0), ["switch1"]),
                 ((0.21, 0.45, 0.4, 0.45, 0), ["nav:back"]),
                 ((0.3, 0.16, 0.3, 0.35, 0), ["nav:notifications"]),
                 ((0.7, 0.16, 0.7, 0.35, 0), ["nav:quick_settings"])]
        for (fx, fy, tx, ty, hold), want in cases:
            o = Fake(); e = self.eng(o)
            self.edge_swipe(e, fx, fy, tx, ty, hold)
            self.assertEqual(o.log, want, (fx, fy, tx, ty, hold))
        o = Fake(); e = self.eng(o, [DockItem(0.45, 0.45, 0.55, 0.55, "scroll_down", "▼", "ROLAR")])
        self.feed(e, 600); self.close(e)
        self.assertEqual(o.log, ["step1"])
        self.assertEqual(len(pc_dock()), 3)

    def feed2(self, e, ms, ax, bx, ca, cb, to_ax=None, to_bx=None):
        to_ax = ax if to_ax is None else to_ax
        to_bx = bx if to_bx is None else to_bx
        start = self.t
        while self.t - start < ms:
            k = (self.t - start) / ms
            e.on_hands([hand(ax + (to_ax - ax) * k, 0.4, ca), hand(bx + (to_bx - bx) * k, 0.4, cb)], 1.0, self.t,
                       [world(1.0 if ca else 0.0), world(1.0 if cb else 0.0)])
            self.t += 33

    def test_zoom(self):
        o = Fake(); e = self.eng(o)
        self.feed2(e, 600, 0.4, 0.6, False, False); self.feed2(e, 200, 0.4, 0.6, True, True)
        self.feed2(e, 600, 0.4, 0.6, True, True, 0.3, 0.7); self.feed2(e, 300, 0.3, 0.7, False, False)
        self.assertEqual(o.log, ["zoomStart", "zoomEnd"])
        self.assertGreater(o.zoom, 1.7)
        o = Fake(); e = self.eng(o)
        self.feed2(e, 600, 0.4, 0.65, False, False); self.feed2(e, 150, 0.4, 0.65, True, False)
        self.feed2(e, 400, 0.4, 0.65, False, False)
        self.assertEqual(o.log, ["tap"])

    def test_menu(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed_ll(e, 900)
        slot = next(s for s in e.layout_menu() if s.item.id == "browser")
        fx, fy = slot.cx * 0.6 + 0.2, slot.cy * 0.6 + 0.15
        self.feed(e, 500, 0.5, 0.45, to_x=fx, to_y=fy); self.feed(e, 400, fx, fy); self.close(e, fx, fy)
        self.assertEqual(o.log, ["menu:browser"])
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed_ll(e, 900); self.feed(e, 600); self.close(e)
        self.assertEqual(o.log, [])
        self.close(e)
        self.assertEqual(o.log, ["tap"])
        slots = layout_menu(pc_menu(), 0.5625)
        self.assertTrue(all(0 < s.cx - s.rx and s.cx + s.rx < 1 and 0 < s.cy - s.ry and s.cy + s.ry < 1 for s in slots))

    def test_drag_is_firm(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 150, closed=True); self.feed(e, 300, to_y=0.38, closed=True)
        for _ in range(4):
            e.on_hands([], 1.0, self.t); self.t += 33          # câmera perdeu a mão um instante
        self.feed(e, 33, ty=0.38)                                # 1 quadro de polegar "aberto"
        self.feed(e, 300, ty=0.38, to_y=0.3, closed=True); self.feed(e, 300, ty=0.3)
        self.assertEqual(o.log, ["dragStart", "dragMove", "dragEnd"])

    def test_finger_tap_rules(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 1500, bend=0.0, to_bend=1.0); self.feed(e, 1500, bend=1.0, to_bend=0.0)
        self.assertEqual(o.log, [])                 # dobrar devagar (girar a mão) não toca
        o = Fake(); e = self.eng(o)
        self.feed(e, 600); self.feed(e, 600, closed=True, index_up=False); self.feed(e, 600)
        self.assertEqual(o.log, [])                 # fechar em punho não toca
        o = Fake(); e = self.eng(o)
        self.feed(e, 800, 0.62, 0.3); x, y = o.last
        self.feed(e, 300, 0.62, 0.3, closed=True)
        self.assertLess(math.hypot(o.last[0] - x, o.last[1] - y), 0.015)  # dobrar não mexe o mouse

    def test_shaky_hold_is_right_click_not_drag(self):
        rnd = random.Random(3)
        o = Fake(); e = self.eng(o)
        self.feed(e, 600)
        for _ in range(40):
            p = [(x + rnd.gauss(0, 0.002), y + rnd.gauss(0, 0.002)) for x, y in hand(0.5, 0.45, closed=True)]
            e.on_hand(p, 1.0, self.t, world(1.0)); self.t += 33
        self.feed(e, 400)
        self.assertEqual(o.log, ["long"])

    def test_lowering_hand_is_not_a_touch(self):
        o = Fake(); e = self.eng(o)
        for i in range(90):
            squash = abs(((i % 30) / 15.0) - 1)
            e.on_hand(hand(0.5, 0.45, bend=1 - squash), 1.0, self.t, world(0.05)); self.t += 33
        self.assertEqual(o.log, [])

    def test_tremor_stabilizer(self):
        def run(tremor):
            o = Fake(); e = Engine(o, Config(reach=2 / 3, screen_hw=0.56, tremor=tremor))
            xs = []
            for i in range(120):
                ph = 2 * math.pi * 6 * self.t / 1000
                p = hand(0.5 + 0.008 * math.sin(ph), 0.45 + 0.0056 * math.cos(ph * 1.07))
                e.on_hand(p, 1.0, self.t, world(max(0.0, (8 + 12 * math.sin(ph * 0.93)) / 80)))
                self.t += 33
                if i > 30:
                    xs.append(o.last[0])
            return max(xs) - min(xs), o.log
        s_on, log_on = run(True)
        s_off, _ = run(False)
        self.assertEqual(log_on, [])               # dedo vibrando não toca sozinho
        self.assertLess(s_on * 4, s_off)           # cursor bem mais parado com o estabilizador

    def test_pinch_real_photos_all_angles(self):
        import json, os
        from engine import is_pinch
        path = os.path.join(os.path.dirname(__file__), "..", "android", "app", "src", "test", "resources", "real", "poses_reais.json")
        poses = json.load(open(path))
        def classify(o):
            p, a = o["p"], o["aspect"]
            d = lambda i, j: math.hypot((p[2*i] - p[2*j]) * a, p[2*i+1] - p[2*j+1])
            s = d(0, 9)
            return is_pinch(d(4, 8) / s, d(4, 5) / s, d(8, 0) / s)
        misses = [o["variacao"] for o in poses if o["tipo"] == "pinca" and not classify(o)]
        falses = [o["foto"] + " " + o["variacao"] for o in poses if o["tipo"] != "pinca" and classify(o)]
        self.assertEqual(misses, [])
        self.assertEqual(falses, [])

    def test_pinch_squeeze(self):
        def w(pc):
            ww = list(world(0.4 * pc))
            d = 0.08 - 0.072 * pc
            ww[4] = (ww[8][0] - d, ww[8][1], ww[8][2])
            return ww
        o = Fake(); e = Engine(o, Config(reach=2 / 3, screen_hw=0.56, pinch_mode=True))
        def feed(ms, pc):
            start = self.t
            while self.t - start < ms:
                p = list(hand(0.5, 0.45))
                tip = p[8]
                p[4] = (p[4][0] + (tip[0] - p[4][0]) * pc, p[4][1] + (tip[1] - p[4][1]) * pc)  # polegar vai até a ponta
                e.on_hand(p, 1.0, self.t, w(pc)); self.t += 33
        feed(900, 0); x = o.last[0]
        feed(150, 1); feed(500, 0)
        self.assertEqual(o.log, ["tap"])                # apertadinha = clique
        self.assertLess(abs(o.tap_at[0] - x), 0.02)
        feed(3000, 0.55)                                 # dedos perto sem encostar
        self.assertEqual(o.log, ["tap"])

    def test_noise(self):
        rnd = random.Random(7)
        o = Fake(); e = self.eng(o)
        for _ in range(400):
            p = [(x + rnd.gauss(0, 0.002), y + rnd.gauss(0, 0.002)) for x, y in hand(0.5, 0.45)]
            e.on_hand(p, 1.0, self.t); self.t += 33
        self.assertEqual(o.log, [])
        self.assertLess(math.hypot(o.last[0] - 0.5, o.last[1] - 0.5), 0.03)



class HeightTest(unittest.TestCase):
    def test_lower_height_moves_air_screen_down(self):
        hi = Engine(None, Config(height=0.0)).box()
        lo = Engine(None, Config(height=1.0)).box()
        self.assertGreater(lo[1], hi[1] + 0.3)       # desceu bastante
        self.assertLessEqual(lo[3], 0.98)             # sem sair da câmera
        self.assertAlmostEqual(lo[3] - lo[1], hi[3] - hi[1], places=5)  # mesmo tamanho


class CurledPinchTest(unittest.TestCase):
    def test_curled_pinch_is_not_a_fist(self):
        from engine import is_pinch
        self.assertTrue(is_pinch(0.20, 0.15, 0.90, 4.5))
        self.assertTrue(is_pinch(0.17, 0.67, 1.26, 6.9))
        self.assertFalse(is_pinch(0.18, 0.13, 0.95, 1.7))
        self.assertFalse(is_pinch(0.22, 0.12, 0.91, 2.0))


class PushTest(unittest.TestCase):
    """Aproximar a mão = clicar; afastar = soltar."""

    def setUp(self):
        self.t = 1000

    def feed(self, e, ms, k=1.0, to_k=None, y=0.35, to_y=None):
        to_k = k if to_k is None else to_k
        to_y = y if to_y is None else to_y
        start = self.t
        while self.t - start < ms:
            a = (self.t - start) / ms
            e.on_hand(hand(0.6, y + (to_y - y) * a, near=k + (to_k - k) * a), 1.0, self.t)
            self.t += 33

    def eng(self, o, tremor=False):
        return Engine(o, Config(reach=2 / 3, screen_hw=0.56, push_mode=True, tremor=tremor))

    def test_quick_push_clicks(self):
        for tremor in (False, True):
            o = Fake(); e = self.eng(o, tremor)
            self.feed(e, 1200)
            self.feed(e, 130, 1.0, 1.2); self.feed(e, 100, 1.2); self.feed(e, 130, 1.2, 1.0); self.feed(e, 700)
            self.assertEqual(o.log, ["tap"], f"tremor={tremor}")

    def test_slow_approach_does_nothing(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 1200); self.feed(e, 4000, 1.0, 1.35); self.feed(e, 4000, 1.35, 1.0)
        self.assertEqual(o.log, [])

    def test_push_and_move_drags(self):
        o = Fake(); e = self.eng(o)
        self.feed(e, 1200)
        self.feed(e, 130, 1.0, 1.2); self.feed(e, 300, 1.2)
        self.feed(e, 600, 1.2, y=0.35, to_y=0.2); self.feed(e, 130, 1.2, 1.0, y=0.2); self.feed(e, 600, y=0.2)
        self.assertEqual(o.log[0], "dragStart", o.log)
        self.assertEqual(o.log[-1], "dragEnd", o.log)

if __name__ == "__main__":
    unittest.main()
