"""
O "cérebro" dos gestos do AirTouch PC. Mesma lógica do app Android (GestureEngine.kt).

É como uma tela de toque invisível no ar:
  • A ponta do indicador é o mouse: onde o dedo está, o mouse está.
  • Empurrar o dedo para frente (como quem aperta a tela) = tocar:
        empurrar e voltar   → clique
        empurrar e segurar  → clique direito
        empurrar e mover    → arrastar
    (opcional: em vez de empurrar, juntar polegar e indicador)
Navegação pelas bordas (igual ao celular com gestos): empurre o dedo NA BORDA e deslize:
    de baixo para cima → área de trabalho (subir e segurar → todas as janelas)
    na borda de baixo, de lado → trocar de janela (Alt+Tab)
    da esquerda para dentro → voltar
    de cima para baixo → notificações (esquerda) / central de ações (direita)
Rolar: botões ▲ ▼ na lateral direita (segure).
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
    ])


EDGE_LABELS = {"home": "ÁREA DE TRABALHO", "recents": "TODAS AS JANELAS", "back": "← VOLTAR",
               "switch_left": "◀ TROCAR JANELA", "switch_right": "TROCAR JANELA ▶",
               "notifications": "NOTIFICAÇÕES", "quick_settings": "CENTRAL DE AÇÕES"}
EDGE_HINTS = {"bottom": "↑ SUBA = ÁREA DE TRABALHO", "left": "DESLIZE PARA DENTRO = VOLTAR",
              "right": "DESLIZE PARA DENTRO = VOLTAR", "top": "↓ DESÇA"}


class Config:
    def __init__(self, reach=1.0, pinch_mode=False, screen_hw=9 / 16, dock=None, right_edge_back=False):
        self.reach, self.pinch_mode, self.screen_hw = reach, pinch_mode, screen_hw
        self.right_edge_back = right_edge_back  # no PC a borda direita tem os botões de rolar
        self.dock = pc_dock() if dock is None else dock


class Hud:
    def __init__(self, visible=False, x=0.5, y=0.5, progress=0.0, label=None, status="", hand=None, hover=None, edge=None):
        self.visible, self.x, self.y, self.edge = visible, x, y, edge
        self.progress, self.label, self.status, self.hand, self.hover = progress, label, status, hand, hover


class Engine:
    def __init__(self, out, cfg, hud=lambda h: None):
        self.out, self.cfg, self.hud = out, cfg, hud
        self.lock = threading.Lock()
        self.paused = False
        self.cur = [0.5, 0.5]
        self.hist = []
        self.fx, self.fy = OneEuro(1.0, 3.0), OneEuro(1.0, 3.0)
        self.last_t = 0
        self.hand_since = 0
        self.base = None
        self.over_n = 0
        self.touching = False
        self.touch_start = 0
        self.anchor = [0.5, 0.5]
        self.dragging = False
        self.long_fired = False
        self.dock_hit = None
        self.last_repeat = 0
        self.frozen_until = 0
        self.edge = None
        self.edge_active = False
        self.edge_action = None
        self.edge_moved_at = 0
        self.edge_last = (0, 0)
        self.flash_label, self.flash_until = None, 0

    def shutdown(self):
        with self.lock:
            self._end_touch(cancel=True)

    def on_hand(self, p, aspect, now):
        with self.lock:
            self._frame(p, aspect, now)

    def _flash(self, text):
        self.flash_label, self.flash_until = text, self.last_t + 700

    def _dist(self, dx, dy):
        return math.hypot(dx, dy * self.cfg.screen_hw)

    def _dock_at(self, x, y):
        return next((d for d in self.cfg.dock if d.contains(x, y)), None)

    def box(self):
        """Área da câmera que vira a tela inteira (a "tela no ar")."""
        # mais para cima na câmera: com o dedo na borda de baixo, a mão inteira continua aparecendo
        w = min(max(0.6 / self.cfg.reach, 0.25), 0.95)
        cy = max(0.33, w / 2 + 0.02)
        return (0.5 - w / 2, cy - w / 2, 0.5 + w / 2, cy + w / 2)

    def edge_at(self, x, y):
        if y > 0.90:
            return "bottom"
        if x < 0.08:
            return "left"
        if x > 0.92 and self.cfg.right_edge_back:
            return "right"
        if y < 0.06:
            return "top"
        return None

    def _hud(self, visible, progress=0.0, label=None, hand=None, status=""):
        hover = self._dock_at(*self.cur) if visible else None
        if not visible:
            edge = None
        elif self.touching:
            edge = self.edge if self.edge_active else None
        else:
            edge = None if hover else self.edge_at(*self.cur)
        self.hud(Hud(visible, self.cur[0], self.cur[1], progress, label, status, hand, hover, edge))

    def _frame(self, p, aspect, now):
        dt = 0.033 if self.last_t == 0 else min(max((now - self.last_t) / 1000, 0.001), 0.2)
        self.last_t = now
        if self.paused:
            self._end_touch(cancel=True)
            self._hud(False, status="⏸ PAUSADO")
            return
        if p is None:
            self._end_touch(cancel=True)
            self.hand_since = 0
            self.base = None
            self.over_n = 0
            self.fx.reset(); self.fy.reset()
            self._hud(False, status="MOSTRE O INDICADOR PARA A CÂMERA")
            return
        if self.hand_since == 0:
            self.hand_since = now

        def X(i): return p[i][0] * aspect
        def Y(i): return p[i][1]
        def d(a, b): return math.hypot(X(a) - X(b), Y(a) - Y(b))

        # quanto a mão está mais perto que o normal (empurrando)
        s = d(0, 5) + d(0, 17) + d(5, 17)
        if self.base is None:
            self.base = s
        ratio = s / self.base

        # mouse = ponta do indicador dentro da "tela no ar"
        tx = 0.8 * p[8][0] + 0.2 * p[7][0]
        ty = 0.8 * p[8][1] + 0.2 * p[7][1]
        if not self.cfg.pinch_mode:  # desfaz o "abrir" da imagem quando a mão chega perto
            tx = 0.5 + (tx - 0.5) / ratio
            ty = 0.5 + (ty - 0.5) / ratio
        b = self.box()
        rx = min(max((tx - b[0]) / (b[2] - b[0]), -0.05), 1.05)
        ry = min(max((ty - b[1]) / (b[3] - b[1]), -0.05), 1.05)
        fx = min(max(self.fx.filter(rx, now), 0), 1)
        fy = min(max(self.fy.filter(ry, now), 0), 1)
        if now >= self.frozen_until:
            self.cur = [fx, fy]
        self.hist.append((now, self.cur[0], self.cur[1]))
        del self.hist[:-20]

        # tocar
        if self.cfg.pinch_mode:
            size = max(d(0, 9), 0.02)
            tip_ratio, tip_out = d(4, 8) / size, d(8, 0) / size
            want = tip_ratio < 0.45 if self.touching else (tip_ratio < 0.30 and tip_out > 1.05)
            push_progress = 0.0 if self.touching else min(max((0.6 - tip_ratio) / 0.3, 0), 1)
        elif not self.touching:
            self.base += (s - self.base) * min(1.0, dt / 1.0)  # o "normal" acompanha devagar
            self.over_n = self.over_n + 1 if ratio > 1.10 else 0
            want = self.over_n >= 2 and now - self.hand_since > 300
            push_progress = min(max((ratio - 1) / 0.10, 0), 1)
        else:
            want = ratio > 1.05
            push_progress = 0.0

        label = None
        progress = 0.0 if self.touching else push_progress
        if want and not self.touching:
            self.touching = True
            best = min(self.hist, key=lambda h: abs(h[0] - (now - 120)), default=None)
            self.anchor = [best[1], best[2]] if best else list(self.cur)
            self.cur = list(self.anchor)
            self.frozen_until = now + 180
            self.touch_start = now
            self.dragging = self.long_fired = False
            self.dock_hit = self._dock_at(*self.anchor)
            self.last_repeat = 0
            self.edge = None if self.dock_hit else self.edge_at(*self.anchor)
            self.edge_active, self.edge_action = False, None
        elif not want and self.touching:
            self._end_touch(cancel=False)

        if self.touching:
            dk = self.dock_hit
            if dk:
                label = dk.name
                if dk.action in ("scroll_up", "scroll_down") and now - self.last_repeat > 220:
                    self.last_repeat = now
                    self.out.scroll_step(-1 if dk.action == "scroll_up" else 1)
                self.cur = list(self.anchor)
            elif self.edge_active:
                self._update_edge(now)
                label = EDGE_LABELS.get(self.edge_action) or EDGE_HINTS.get(self.edge)
                if self.edge_action == "home":
                    progress = min((now - self.edge_moved_at) / 450, 1.0)
            elif not self.dragging and not self.long_fired:
                if self._dist(self.cur[0] - self.anchor[0], self.cur[1] - self.anchor[1]) > 0.04:
                    if self.edge:  # começou na borda e deslizou: gesto de navegação
                        self.edge_active = True
                        self.edge_moved_at, self.edge_last = now, tuple(self.cur)
                        self._update_edge(now)
                        label = EDGE_LABELS.get(self.edge_action) or EDGE_HINTS.get(self.edge)
                    else:
                        self.dragging = True
                        self.out.drag_start(*self.anchor)
                else:
                    progress = min((now - self.touch_start) / 700, 1.0)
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
        self._hud(True, progress, label, p, "● TOCANDO" if self.touching else "● APONTANDO")

    def _update_edge(self, now):
        if math.hypot(self.cur[0] - self.edge_last[0], (self.cur[1] - self.edge_last[1]) * self.cfg.screen_hw) > 0.012:
            self.edge_moved_at, self.edge_last = now, tuple(self.cur)
        dx, dy = self.cur[0] - self.anchor[0], self.cur[1] - self.anchor[1]
        a = None
        if self.edge == "bottom":
            if abs(dx) > 0.15 and abs(dx) > -dy * self.cfg.screen_hw:
                a = "switch_right" if dx > 0 else "switch_left"
            elif -dy > 0.10:
                a = "recents" if now - self.edge_moved_at > 450 else "home"
        elif self.edge == "left":
            a = "back" if dx > 0.12 else None
        elif self.edge == "right":
            a = "back" if -dx > 0.12 else None
        elif self.edge == "top" and dy > 0.08:
            a = "notifications" if self.anchor[0] < 0.5 else "quick_settings"
        self.edge_action = a

    def _end_touch(self, cancel):
        if not self.touching:
            return
        dk = self.dock_hit
        if self.dragging:
            self.out.drag_end(*self.cur)
        elif cancel or self.long_fired:
            pass
        elif self.edge_active:
            a = self.edge_action
            if a in ("switch_left", "switch_right"):
                self.out.switch_app(-1 if a == "switch_left" else 1)
            elif a:
                self.out.nav(a)
            if a:
                self._flash(EDGE_LABELS[a])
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
        self.touching = self.dragging = self.long_fired = False
        self.dock_hit = None
        self.over_n = 0
        self.edge, self.edge_active, self.edge_action = None, False, None
