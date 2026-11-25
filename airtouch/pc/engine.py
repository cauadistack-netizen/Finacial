"""
O "cérebro" dos gestos do AirTouch PC. Mesma lógica do app Android (GestureEngine.kt).

Mão em "L" (indicador para cima, polegar aberto para o lado):
  • A ponta do indicador é o mouse.
  • Fechar o polegar no indicador = apertar o botão do mouse; abrir = soltar:
        fechar e abrir   → clique
        fechar e manter  → clique direito
        fechar e mover   → arrastar
  • Dedo RÁPIDO para cima/baixo (polegar aberto) → rolar a página (feed)
Bordas (feche o polegar na borda e deslize):
    de baixo para cima → área de trabalho (segurar → todas as janelas)
    na borda de baixo, de lado → trocar de janela (Alt+Tab)
    da esquerda para dentro → voltar
    de cima para baixo → notificações (esquerda) / central de ações (direita)
Rolar devagar: botões ▲ ▼ na lateral direita (segure). ⌨ abre o teclado virtual.
Mão ABERTA parada (meio segundo) → menu de comandos prontos.
DUAS mãos em L, feche os dois polegares e afaste/aproxime → zoom.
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
        ("keyboard", "⌨", "TECLADO"),
    ])


class MenuItem:
    def __init__(self, id, icon, label):
        self.id, self.icon, self.label = id, icon, label


class MenuSlot:
    def __init__(self, item, cx, cy, rx, ry):
        self.item, self.cx, self.cy, self.rx, self.ry = item, cx, cy, rx, ry

    def contains(self, x, y):
        dx, dy = (x - self.cx) / self.rx, (y - self.cy) / self.ry
        return dx * dx + dy * dy <= 1.3


def pc_menu():
    """Comandos prontos do PC (iguais aos do app Android quando ele controla o PC)."""
    return [MenuItem(*m) for m in [
        ("keyboard", "⌨", "TECLADO"), ("browser", "🌐", "NAVEGADOR"), ("youtube", "▶", "YOUTUBE"),
        ("files", "📁", "ARQUIVOS"), ("screenshot", "✂", "PRINT"), ("play_pause", "⏯", "TOCAR/PAUSAR"),
        ("vol_up", "🔊", "VOLUME +"), ("vol_down", "🔉", "VOLUME −")]]


def layout_menu(items, screen_hw):
    """Menu em roda no meio da tela (redondo de verdade). Igual ao do app Android."""
    ux = 1.0 if screen_hw >= 1 else screen_hw
    uy = 1.0 / screen_hw if screen_hw >= 1 else 1.0
    r = 0.34
    out = []
    for i, it in enumerate(items):
        a = -math.pi / 2 + 2 * math.pi * i / len(items)
        out.append(MenuSlot(it, 0.5 + r * math.cos(a) * ux, 0.5 + r * math.sin(a) * uy, 0.095 * ux, 0.095 * uy))
    return out


EDGE_LABELS = {"home": "ÁREA DE TRABALHO", "recents": "TODAS AS JANELAS", "back": "← VOLTAR",
               "switch_left": "◀ TROCAR JANELA", "switch_right": "TROCAR JANELA ▶",
               "notifications": "NOTIFICAÇÕES", "quick_settings": "CENTRAL DE AÇÕES"}
EDGE_HINTS = {"bottom": "↑ SUBA = ÁREA DE TRABALHO", "left": "DESLIZE PARA DENTRO = VOLTAR",
              "right": "DESLIZE PARA DENTRO = VOLTAR", "top": "↓ DESÇA"}


class Config:
    def __init__(self, reach=1.0, screen_hw=9 / 16, dock=None, right_edge_back=False, menu=None):
        self.reach, self.screen_hw = reach, screen_hw
        self.right_edge_back = right_edge_back  # no PC a borda direita tem os botões
        self.dock = pc_dock() if dock is None else dock
        self.menu = pc_menu() if menu is None else menu


class Hud:
    def __init__(self, visible=False, x=0.5, y=0.5, progress=0.0, label=None, status="", hand=None,
                 hover=None, edge=None, hand2=None, menu=None, menu_hover=None, zoom=0.0, touching=False):
        self.visible, self.x, self.y, self.edge = visible, x, y, edge
        self.progress, self.label, self.status, self.hand, self.hover = progress, label, status, hand, hover
        self.hand2, self.menu, self.menu_hover, self.zoom, self.touching = hand2, menu, menu_hover, zoom, touching


class HandInfo:
    def __init__(self, p, aspect):
        def X(i): return p[i][0] * aspect
        def Y(i): return p[i][1]
        def d(a, b): return math.hypot(X(a) - X(b), Y(a) - Y(b))
        def ext(tip, pip): return d(tip, 0) > d(pip, 0) * 1.08
        self.p = p
        self.size = max(d(0, 9), 0.02)
        self.thumb = min(d(4, 5), d(4, 6), d(4, 7), d(4, 8)) / self.size
        self.pointing = ext(8, 6)
        self.palm_open = self.pointing and ext(12, 10) and ext(16, 14) and ext(20, 18) and self.thumb > 0.55
        self.tip_x = 0.8 * p[8][0] + 0.2 * p[7][0]
        self.tip_y = 0.8 * p[8][1] + 0.2 * p[7][1]
        self.cx = (X(0) + X(5) + X(17)) / 3
        self.cy = (Y(0) + Y(5) + Y(17)) / 3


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
        self.last_tip = None
        self.thumb_armed = False   # só toca depois de ver o polegar ABERTO (o "L")
        self.close_n = 0
        self.armed2 = False
        self.close_n2 = 0
        self.zooming = False
        self.zoom_d0 = 1.0
        self.zoom_scale = 1.0
        self.raw_hist = []
        self.last_fling = -10_000
        self.last_fling_dir = 0
        self.menu = None
        self.menu_opened_at = 0
        self.palm_since = 0
        self.palm_fired = False
        self.palm_at = (0, 0)
        self.menu_touch = False
        self.last_hand_at = 0
        self.open_n = 0
        self.drag_raw = (0.0, 0.0)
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

    # ------------------------------------------------------------ entradas
    def shutdown(self):
        with self.lock:
            self._stop_zoom()
            self._end_touch(cancel=True)
            self._close_menu()

    def on_hand(self, p, aspect, now):
        self.on_hands([] if p is None else [p], aspect, now)

    def on_hands(self, hands, aspect, now):
        with self.lock:
            self._frame([h for h in hands if h and len(h) >= 21], aspect, now)

    # ------------------------------------------------------------ ajudas
    def _flash(self, text):
        self.flash_label, self.flash_until = text, self.last_t + 700

    def _dist(self, dx, dy):
        return math.hypot(dx, dy * self.cfg.screen_hw)

    def _dock_at(self, x, y):
        if self.menu:
            return None
        return next((d for d in self.cfg.dock if d.contains(x, y)), None)

    def _slot_at(self, x, y):
        return next((s for s in self.menu if s.contains(x, y)), None) if self.menu else None

    def box(self):
        """Área da câmera que vira a tela inteira (a "tela no ar")."""
        w = min(max(0.40 / self.cfg.reach, 0.2), 0.95)  # 40% da câmera = tela inteira (mexe pouco a mão)
        cy = max(0.33, w / 2 + 0.02)
        return (0.5 - w / 2, cy - w / 2, 0.5 + w / 2, cy + w / 2)

    def to_screen(self, ix, iy):
        b = self.box()
        return (min(max((ix - b[0]) / (b[2] - b[0]), 0), 1), min(max((iy - b[1]) / (b[3] - b[1]), 0), 1))

    def edge_at(self, x, y):
        if self.menu:
            return None
        if y > 0.90:
            return "bottom"
        if x < 0.08:
            return "left"
        if x > 0.92 and self.cfg.right_edge_back:
            return "right"
        if y < 0.06:
            return "top"
        return None

    def layout_menu(self):
        return layout_menu(self.cfg.menu, self.cfg.screen_hw)

    def _hud(self, visible, progress=0.0, label=None, hand=None, status="", hand2=None):
        hover = self._dock_at(*self.cur) if visible else None
        if not visible:
            edge = None
        elif self.touching:
            edge = self.edge if self.edge_active else None
        else:
            edge = None if hover else self.edge_at(*self.cur)
        self.hud(Hud(visible, self.cur[0], self.cur[1], progress, label, status, hand, hover, edge,
                     hand2, self.menu, self._slot_at(*self.cur) if visible else None,
                     self.zoom_scale if self.zooming else 0.0, self.touching or self.zooming))

    # ------------------------------------------------------------ cada quadro
    def _frame(self, hands, aspect, now):
        self.last_t = now
        if self.paused:
            self._stop_zoom()
            self._end_touch(cancel=True)
            self._hud(False, status="⏸ PAUSADO")
            return
        if not hands and (self.touching or self.zooming) and now - self.last_hand_at < 250:
            return  # a câmera perdeu a mão por um instante: não solta o toque/arrasto
        if not hands:
            self._stop_zoom()
            self._end_touch(cancel=True)
            self.hand_since = 0
            self.thumb_armed, self.close_n = False, 0
            self.armed2, self.close_n2 = False, 0
            self.raw_hist = []
            self.palm_since = 0
            self.last_tip = None
            self.fx.reset(); self.fy.reset()
            self._hud(False, status="MOSTRE O INDICADOR PARA A CÂMERA")
            return
        if self.hand_since == 0:
            self.hand_since = now
        self.last_hand_at = now

        infos = [HandInfo(h, aspect) for h in hands]
        if len(infos) == 1 or self.last_tip is None:
            prim = next((i for i in infos if i.pointing), infos[0])
        else:
            prim = min(infos, key=lambda i: math.hypot(i.tip_x - self.last_tip[0], i.tip_y - self.last_tip[1]))
        sec = next((i for i in infos if i is not prim), None)
        self.last_tip = (prim.tip_x, prim.tip_y)

        # mouse = ponta do indicador dentro da "tela no ar"
        b = self.box()
        rx = min(max((prim.tip_x - b[0]) / (b[2] - b[0]), -0.05), 1.05)
        ry = min(max((prim.tip_y - b[1]) / (b[3] - b[1]), -0.05), 1.05)
        fx = min(max(self.fx.filter(rx, now), 0), 1)
        fy = min(max(self.fy.filter(ry, now), 0), 1)
        if now >= self.frozen_until and not self.zooming:
            self.cur = [fx, fy]
        self.hist.append((now, self.cur[0], self.cur[1]))
        del self.hist[:-20]
        self.raw_hist.append((now, rx, ry))
        del self.raw_hist[:-12]

        # polegar da mão do mouse
        if prim.thumb > 0.60 and prim.pointing:
            self.thumb_armed = True
        self.close_n = self.close_n + 1 if prim.thumb < 0.40 else 0
        # soltar: polegar aberto 2 quadros seguidos (uma tremida da leitura não solta)
        rel = 0.62 if self.dragging else 0.52
        self.open_n = self.open_n + 1 if prim.thumb > rel else 0
        if self.touching or self.zooming:
            want = self.open_n < 2
        else:
            want = self.thumb_armed and prim.pointing and self.close_n >= 2 and now - self.hand_since > 250
        thumb_progress = min(max((0.62 - prim.thumb) / 0.22, 0), 1) if self.thumb_armed else 0.0

        # segunda mão (zoom)
        sec_closed = False
        if sec:
            if sec.thumb > 0.60 and sec.pointing:
                self.armed2 = True
            self.close_n2 = self.close_n2 + 1 if sec.thumb < 0.40 else 0
            sec_closed = sec.thumb < 0.52 if self.zooming else (self.armed2 and sec.pointing and self.close_n2 >= 2)
        else:
            self.armed2, self.close_n2 = False, 0

        label = None
        progress = 0.0 if self.touching else thumb_progress

        # ZOOM com as duas mãos
        if self.zooming:
            if not want or not sec_closed or sec is None:
                self._stop_zoom()
                self.out.move(*self.cur)
                self._hud(True, 0.0, self.flash_label, prim.p, "● ZOOM", sec.p if sec else None)
                return
            else:
                d = math.hypot((prim.tip_x - sec.tip_x) * aspect, prim.tip_y - sec.tip_y)
                self.zoom_scale = min(max(d / self.zoom_d0, 0.2), 5.0)
                self.out.zoom_update(self.zoom_scale)
                self.out.move(*self.cur)
                self._hud(True, 0.0, f"ZOOM {self.zoom_scale:.1f}×", prim.p, "● ZOOM", sec.p)
                return
        elif (self.touching and sec_closed and sec and not self.dragging and not self.long_fired
              and not self.dock_hit and not self.edge_active and not self.menu_touch):
            self.touching = self.dragging = False
            self.zooming = True
            self.zoom_d0 = max(math.hypot((prim.tip_x - sec.tip_x) * aspect, prim.tip_y - sec.tip_y), 0.02)
            self.zoom_scale = 1.0
            self.out.zoom_start(*self.to_screen((prim.tip_x + sec.tip_x) / 2, (prim.tip_y + sec.tip_y) / 2))
            self._hud(True, 0.0, "ZOOM", prim.p, "● ZOOM", sec.p)
            return

        # menu: mão aberta parada abre/fecha
        if not self.touching and prim.palm_open:
            if self.palm_since == 0 or math.hypot(prim.cx - self.palm_at[0], prim.cy - self.palm_at[1]) > prim.size * 0.35:
                self.palm_since, self.palm_at = now, (prim.cx, prim.cy)
            if not self.palm_fired:
                progress = min((now - self.palm_since) / 650, 1.0)
                label = "MENU" if self.menu is None else "FECHAR MENU"
                if progress >= 1 and self.cfg.menu:
                    self.palm_fired = True
                    if self.menu is None:
                        self.menu = self.layout_menu()
                        self.menu_opened_at = now
                        self.out.menu_shown(True)
                    else:
                        self._close_menu()
                    progress = 0.0
        else:
            self.palm_since = 0
            self.palm_fired = False
        if self.menu and not self.touching and now - self.menu_opened_at > 10_000:
            self._close_menu()

        if not self.touching and self.thumb_armed and not self.menu and not prim.palm_open:
            self._check_fling(now)

        if want and not self.touching:
            self.touching = True
            best = min(self.hist, key=lambda h: abs(h[0] - (now - 120)), default=None)
            self.anchor = [best[1], best[2]] if best else list(self.cur)
            self.cur = list(self.anchor)
            self.frozen_until = now + 180
            self.touch_start = now
            self.dragging = self.long_fired = False
            self.menu_touch = self.menu is not None
            self.dock_hit = self._dock_at(*self.anchor)
            self.last_repeat = 0
            self.edge = None if self.dock_hit else self.edge_at(*self.anchor)
            self.edge_active, self.edge_action = False, None
        elif not want and self.touching:
            self._end_touch(cancel=False)

        if self.touching:
            dk = self.dock_hit
            if self.menu_touch:
                s = self._slot_at(*self.anchor)
                label = s.item.label if s else "FECHAR MENU"
            elif dk:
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
                    if self.edge:
                        self.edge_active = True
                        self.edge_moved_at, self.edge_last = now, tuple(self.cur)
                        self._update_edge(now)
                        label = EDGE_LABELS.get(self.edge_action) or EDGE_HINTS.get(self.edge)
                    elif now - self.touch_start > 250 or sec is None:
                        self.dragging = True
                        self.drag_raw = tuple(self.cur)
                        self.out.drag_start(*self.anchor)
                else:
                    progress = min((now - self.touch_start) / 700, 1.0)
                    if progress >= 1:
                        self.long_fired = True
                        self.out.long_press(*self.anchor)
                        self._flash("CLIQUE DIREITO")
                        progress = 0.0
            if self.dragging:
                g = 1.3  # arrastar rende um pouco mais que o movimento da mão
                self.cur = [min(max(self.drag_raw[0] + (self.cur[0] - self.drag_raw[0]) * g, 0), 1),
                            min(max(self.drag_raw[1] + (self.cur[1] - self.drag_raw[1]) * g, 0), 1)]
                self.out.drag_move(*self.cur)
                label = "ARRASTANDO"

        self.out.move(*self.cur)
        if self.flash_label and now < self.flash_until:
            label = self.flash_label
        if self.touching:
            status = "● TOCANDO"
        elif self.menu:
            status = "● MENU: TOQUE NUM ITEM"
        elif prim.palm_open:
            status = "● MÃO ABERTA"
        elif not prim.pointing:
            status = "● FAÇA UM L COM A MÃO"
        elif not self.thumb_armed:
            status = "● ABRA O POLEGAR (L)"
        elif sec:
            status = "● DUAS MÃOS"
        else:
            status = "● APONTANDO"
        self._hud(True, progress, label, prim.p, status, sec.p if sec else None)

    # ------------------------------------------------------------ partes
    def _close_menu(self):
        if self.menu is None:
            return
        self.menu = None
        self.out.menu_shown(False)

    def _stop_zoom(self):
        if not self.zooming:
            return
        self.zooming = False
        self.out.zoom_end()
        self.thumb_armed = self.armed2 = False
        self.close_n = self.close_n2 = 0
        self._flash(f"ZOOM {self.zoom_scale:.1f}×")

    def _check_fling(self, now):
        """Dedo passou rápido para cima ou para baixo: rola (feed, reels)."""
        if len(self.raw_hist) < 4 or now - self.last_fling < 600:
            return
        last = self.raw_hist[-1]
        old = next((h for h in self.raw_hist if now - h[0] <= 180), self.raw_hist[0])
        dt = (last[0] - old[0]) / 1000
        if dt < 0.08:
            return
        dx, dy = last[1] - old[1], last[2] - old[2]
        if abs(dy) < 0.30 or abs(dy) / dt < 1.8 or abs(dx) > abs(dy) * 0.6:
            return
        direction = 1 if dy < 0 else -1
        if direction == -self.last_fling_dir and now - self.last_fling < 1100:
            return
        self.last_fling, self.last_fling_dir = now, direction
        self.out.fling(direction)
        self._flash("↑ PRÓXIMO" if direction > 0 else "↓ ANTERIOR")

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
        if self.menu_touch:
            if not cancel:
                s = self._slot_at(*self.anchor)
                self._close_menu()
                if s:
                    self.out.menu_action(s.item.id, *self.anchor)
                    self._flash(s.item.label)
        elif self.dragging:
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
            elif dk.action == "keyboard":
                self.out.menu_action("keyboard", *self.anchor)
            else:
                self.out.nav(dk.action)
            self._flash(dk.name)
        else:
            self.out.tap(*self.anchor)
            self._flash("CLIQUE")
        self.touching = self.dragging = self.long_fired = self.menu_touch = False
        self.open_n = 0
        self.dock_hit = None
        self.thumb_armed = False
        self.close_n = 0
        self.edge, self.edge_active, self.edge_action = None, False, None
