"""
O "cérebro" dos gestos do AirTouch PC. Mesma lógica do app Android (GestureEngine.kt).

Só dois movimentos:
  • Mexer a mão  → mexe o mouse (como um mouse; a mão pode estar em qualquer parte da câmera)
  • Pinça (juntar polegar e indicador):
        juntar e soltar  → clique
        segurar parado   → clique direito
        segurar e mover  → arrastar
Rolar, voltar, área de trabalho e janelas: botões na lateral direita da tela
(leve o mouse até lá e faça a pinça; nos botões de rolar, segure).
"""
import math
import threading


class OneEuro:
    """Filtro que deixa o cursor suave quando parado e rápido quando se mexe."""

    def __init__(self, min_cutoff, beta, d_cutoff=1.0):
        self.min_cutoff, self.beta, self.d_cutoff = min_cutoff, beta, d_cutoff
        self.reset()

    def reset(self):
        self.started = False

    @staticmethod
    def _alpha(cutoff, dt):
        tau = 1.0 / (2 * math.pi * cutoff)
        return 1.0 / (1.0 + tau / dt)

    def filter(self, x, t_ms):
        if not self.started:
            self.started, self.x, self.dx, self.t = True, x, 0.0, t_ms
            return x
        dt = max((t_ms - self.t) / 1000.0, 0.001)
        self.t = t_ms
        dx = (x - self.x) / dt
        a_d = self._alpha(self.d_cutoff, dt)
        self.dx = a_d * dx + (1 - a_d) * self.dx
        a = self._alpha(self.min_cutoff + self.beta * abs(self.dx), dt)
        self.x = a * x + (1 - a) * self.x
        return self.x


class DockItem:
    def __init__(self, x0, y0, x1, y1, action, icon, name):
        self.x0, self.y0, self.x1, self.y1 = x0, y0, x1, y1
        self.action, self.icon, self.name = action, icon, name

    def contains(self, x, y):
        return self.x0 <= x <= self.x1 and self.y0 <= y <= self.y1


def _stack(x0, x1, h, items):
    top = 0.5 - h * len(items) / 2
    return [DockItem(x0, top + i * h, x1, top + (i + 1) * h, a, ic, n) for i, (a, ic, n) in enumerate(items)]


def pc_dock():
    """Barra lateral do PC (igual à do app Android quando ele controla o PC)."""
    return _stack(0.962, 0.998, 0.075, [
        ("scroll_up", "▲", "ROLAR ↑"),
        ("scroll_down", "▼", "ROLAR ↓"),
        ("back", "◀", "VOLTAR"),
        ("home", "⌂", "ÁREA DE TRABALHO"),
        ("recents", "▢", "JANELAS"),
    ])


class Config:
    def __init__(self, speed=1.0, screen_hw=9 / 16, dock=None):
        self.speed, self.screen_hw = speed, screen_hw
        self.dock = pc_dock() if dock is None else dock


class Hud:
    def __init__(self, visible=False, x=0.5, y=0.5, progress=0.0, label=None, status="", hand=None, hover=None):
        self.visible, self.x, self.y = visible, x, y
        self.progress, self.label, self.status, self.hand, self.hover = progress, label, status, hand, hover


class Engine:
    def __init__(self, out, cfg, hud=lambda h: None):
        self.out, self.cfg, self.hud = out, cfg, hud
        self.lock = threading.Lock()
        self.paused = False
        self.cur = [0.5, 0.5]
        self.hist = []
        self.fx, self.fy = OneEuro(1.2, 6.0), OneEuro(1.2, 6.0)
        self.ref = None
        self.last_t = 0
        self.hand_since = 0
        self.pinch_on = False
        self.press_start = 0
        self.anchor = [0.5, 0.5]
        self.dragging = False
        self.long_fired = False
        self.dock_hit = None
        self.last_repeat = 0
        self.frozen_until = 0
        self.flash_label, self.flash_until = None, 0

    def shutdown(self):
        with self.lock:
            self._end_pinch(cancel=True)

    def on_hand(self, p, aspect, now):
        with self.lock:
            self._frame(p, aspect, now)

    def _flash(self, text):
        self.flash_label, self.flash_until = text, self.last_t + 700

    def _dist(self, dx, dy):
        return math.hypot(dx, dy * self.cfg.screen_hw)

    def _dock_at(self, x, y):
        return next((d for d in self.cfg.dock if d.contains(x, y)), None)

    def _hud(self, visible, progress=0.0, label=None, hand=None, status=""):
        self.hud(Hud(visible, self.cur[0], self.cur[1], progress, label, status, hand,
                     self._dock_at(*self.cur) if visible else None))

    def _frame(self, p, aspect, now):
        self.last_t = now
        if self.paused:
            self._end_pinch(cancel=True)
            self._hud(False, status="⏸ PAUSADO")
            return
        if p is None:
            self._end_pinch(cancel=True)
            self.hand_since = 0
            self.ref = None
            self.fx.reset(); self.fy.reset()
            self._hud(False, status="MOSTRE A MÃO PARA A CÂMERA")
            return
        if self.hand_since == 0:
            self.hand_since = now

        def X(i): return p[i][0] * aspect
        def Y(i): return p[i][1]
        def d(a, b): return math.hypot(X(a) - X(b), Y(a) - Y(b))
        size = max(d(0, 9), 0.02)

        # cursor: segue o centro da palma (quase não mexe quando você junta os dedos)
        cx = sum(X(i) for i in (0, 5, 9, 13, 17)) / 5
        cy = sum(Y(i) for i in (0, 5, 9, 13, 17)) / 5
        fx, fy = self.fx.filter(cx, now), self.fy.filter(cy, now)
        if self.ref is None:
            self.ref = [fx, fy]
        else:
            vx, vy = fx - self.ref[0], fy - self.ref[1]
            dd = math.hypot(vx, vy)
            dz = 0.015 * size  # tremidinha não mexe, movimento lento SIM
            if dd > dz:
                k = (dd - dz) / dd
                mx, my = vx * k, vy * k
                self.ref[0] += mx
                self.ref[1] += my
                dt = max((now - self.hist[-1][0]) / 1000, 0.001) if self.hist else 0.033
                speed = math.hypot(mx, my) / size / dt
                accel = min(max(0.45 + 0.35 * speed, 0.45), 2.6)
                g = 0.9 * self.cfg.speed * accel
                if now >= self.frozen_until:
                    self.cur[0] = min(max(self.cur[0] + mx / size * g, 0), 1)
                    self.cur[1] = min(max(self.cur[1] + my / size * g / math.sqrt(max(self.cfg.screen_hw, 0.3)), 0), 1)
        self.hist.append((now, self.cur[0], self.cur[1]))
        del self.hist[:-20]

        # pinça: polegar na ponta do indicador (no punho o indicador fica perto do pulso: não conta)
        tip_ratio, tip_out = d(4, 8) / size, d(8, 0) / size
        was = self.pinch_on
        if not self.pinch_on and tip_ratio < 0.30 and tip_out > 1.05 and now - self.hand_since > 200:
            self.pinch_on = True
        elif self.pinch_on and tip_ratio > 0.45:
            self.pinch_on = False

        label, progress = None, 0.0
        if self.pinch_on and not was:
            best = min(self.hist, key=lambda h: abs(h[0] - (now - 120)), default=None)
            self.anchor = [best[1], best[2]] if best else list(self.cur)
            self.cur = list(self.anchor)
            self.frozen_until = now + 200
            self.press_start = now
            self.dragging = self.long_fired = False
            self.dock_hit = self._dock_at(*self.anchor)
            self.last_repeat = 0
        elif not self.pinch_on and was:
            self.pinch_on = True
            self._end_pinch(cancel=False)

        if self.pinch_on:
            dk = self.dock_hit
            if dk:
                label = dk.name
                if dk.action in ("scroll_up", "scroll_down") and now - self.last_repeat > 220:
                    self.last_repeat = now
                    self.out.scroll_step(-1 if dk.action == "scroll_up" else 1)
                self.cur = list(self.anchor)
            elif not self.dragging and not self.long_fired:
                if self._dist(self.cur[0] - self.anchor[0], self.cur[1] - self.anchor[1]) > 0.035:
                    self.dragging = True
                    self.out.drag_start(*self.anchor)
                else:
                    progress = min((now - self.press_start) / 700, 1.0)
                    if progress >= 1:
                        self.long_fired = True
                        self.out.long_press(*self.anchor)
                        self._flash("CLIQUE DIREITO")
                        progress = 0.0
            if self.dragging:
                self.out.drag_move(*self.cur)
                label = "ARRASTANDO"

        self.out.move(*self.cur)
        if self.flash_label and now < self.flash_until:
            label = self.flash_label
        self._hud(True, progress, label, p, "● PINÇA" if self.pinch_on else "● MÃO")

    def _end_pinch(self, cancel):
        if not self.pinch_on:
            return
        dk = self.dock_hit
        if self.dragging:
            self.out.drag_end(*self.cur)
        elif cancel or self.long_fired:
            pass
        elif dk:
            if dk.action in ("scroll_up", "scroll_down"):
                if self.last_repeat == 0:
                    self.out.scroll_step(-1 if dk.action == "scroll_up" else 1)
            else:
                self.out.nav(dk.action)
            self._flash(dk.name)
        else:
            self.out.tap(*self.anchor)
            self._flash("CLIQUE")
        self.pinch_on = self.dragging = self.long_fired = False
        self.dock_hit = None
