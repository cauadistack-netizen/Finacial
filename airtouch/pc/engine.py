"""
O "cérebro" dos gestos do AirTouch PC. Mesma lógica do app Android (GestureEngine.kt).

É como uma tela de toque no ar:
  • Aponte com o indicador: o mouse fica na ponta do dedo.
  • Dobre o dedo rapidinho, como quem toca numa tela = apertar o botão do mouse; esticar = soltar:
        dobrar e esticar  → clique
        dobrar e manter   → clique direito
        dobrar e mover    → arrastar
    (opcional: pinça, polegar na ponta do indicador)
  • Dedo RÁPIDO para cima/baixo → rolar a página (feed)
Bordas (dobre o dedo na borda e deslize):
    de baixo para cima → área de trabalho (segurar → todas as janelas)
    na borda de baixo, de lado → trocar de janela (Alt+Tab)
    da esquerda para dentro → voltar
    de cima para baixo → notificações (esquerda) / central de ações (direita)
Rolar devagar: botões ▲ ▼ na lateral direita (segure). ⌨ abre o teclado virtual.
Mão ABERTA parada (meio segundo) → menu de comandos prontos.
DUAS mãos apontando: dobre os dois dedos e afaste/aproxime → zoom.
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


class TremorStabilizer:
    """Estabilizador para tremor (ex.: tremor essencial). Igual ao do app Android:
    mede o tremor (o "vai e volta" rápido de cada ponto em relação aos vizinhos), tira a média de ~100 ms,
    filtra de forma adaptativa e usa uma zona MACIA (nunca gruda e pula)."""

    def __init__(self):
        self.amp = 0.0
        self.fx, self.fy = OneEuro(0.8, 6.0, 1.0), OneEuro(0.8, 6.0, 1.0)
        self.reset()

    def reset(self):
        self.win = []
        self.s = None
        self.fx.reset(); self.fy.reset()

    def filter(self, x, y, t):
        self.win.append((t, x, y))
        while len(self.win) > 2 and t - self.win[0][0] > 400:
            self.win.pop(0)
        w = self.win
        if len(w) >= 5:
            ss = 0.0
            for i in range(1, len(w) - 1):
                ex = w[i][1] - (w[i - 1][1] + w[i + 1][1]) / 2
                ey = w[i][2] - (w[i - 1][2] + w[i + 1][2]) / 2
                ss += ex * ex + ey * ey
            rms = math.sqrt(ss / (len(w) - 2))
            self.amp += (rms - self.amp) * 0.08
        avg = [p for p in w if t - p[0] <= 100]
        ax = sum(p[1] for p in avg) / len(avg)
        ay = sum(p[2] for p in avg) / len(avg)
        ox, oy = self.fx.filter(ax, t), self.fy.filter(ay, t)
        if self.s is None:
            self.s = [ox, oy]
        dz = min(max(1.5 * self.amp, 0.001), 0.015)
        d = math.hypot(ox - self.s[0], oy - self.s[1])
        k = min((d / dz) ** 2, 1.0)
        self.s[0] += (ox - self.s[0]) * k
        self.s[1] += (oy - self.s[1]) * k
        return self.s[0], self.s[1]


class JumpGuard:
    """Ignora uma leitura errada da IA que aparece por um quadro só, longe da mão
    (aceita se o quadro seguinte confirmar)."""

    def __init__(self, max_jump=0.2):
        self.max_jump = max_jump
        self.reset()

    def reset(self):
        self.last = None
        self.pend = None

    def filter(self, x, y):
        if self.last is None or math.hypot(x - self.last[0], y - self.last[1]) <= self.max_jump:
            self.last, self.pend = (x, y), None
            return x, y
        if self.pend is not None and math.hypot(x - self.pend[0], y - self.pend[1]) <= self.max_jump:
            self.last, self.pend = (x, y), None
            return x, y
        self.pend = (x, y)
        return self.last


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
    def __init__(self, reach=1.0, screen_hw=9 / 16, dock=None, right_edge_back=False, menu=None, pinch_mode=False,
                 tremor=False, height=0.0, push_mode=False):
        self.reach, self.screen_hw = reach, screen_hw
        self.height = height  # altura da "tela no ar": 0 = mão alta, 1 = mão bem baixa (sentado)
        self.tremor = tremor  # estabilizar tremor (tremor essencial); no programa vem ligado
        self.pinch_mode = pinch_mode  # tocar com a pinça em vez de dobrar o dedo
        self.push_mode = push_mode    # tocar APROXIMANDO a mão da câmera (afastar solta); vence a pinça
        self.right_edge_back = right_edge_back  # no PC a borda direita tem os botões
        self.dock = pc_dock() if dock is None else dock
        self.menu = pc_menu() if menu is None else menu


class Hud:
    def __init__(self, visible=False, x=0.5, y=0.5, progress=0.0, label=None, status="", hand=None,
                 hover=None, edge=None, hand2=None, menu=None, menu_hover=None, zoom=0.0, touching=False):
        self.visible, self.x, self.y, self.edge = visible, x, y, edge
        self.progress, self.label, self.status, self.hand, self.hover = progress, label, status, hand, hover
        self.hand2, self.menu, self.menu_hover, self.zoom, self.touching = hand2, menu, menu_hover, zoom, touching


def bend_of(w):
    """Ângulo (graus) entre a palma (pulso→base do indicador) e o indicador (base→ponta), em 3D.
    Não muda quando a mão abaixa, inclina ou gira — só quando o dedo dobra de verdade."""
    if not w or len(w) < 21:
        return None
    a = [w[5][k] - w[0][k] for k in range(3)]
    b = [w[8][k] - w[5][k] for k in range(3)]
    na, nb = math.sqrt(sum(x * x for x in a)), math.sqrt(sum(x * x for x in b))
    if na < 1e-6 or nb < 1e-6:
        return None
    c = max(-1.0, min(1.0, sum(x * y for x, y in zip(a, b)) / (na * nb)))
    return math.degrees(math.acos(c))


def pinch_cm_of(w):
    """Distância real entre a ponta do polegar e a ponta do indicador, em cm (3D)."""
    if not w or len(w) < 21:
        return None
    return math.sqrt(sum((w[4][k] - w[8][k]) ** 2 for k in range(3))) * 100


def idx_cm_of(w):
    """Ponta do indicador até a base dele, em cm (3D). Punho: 1,7–2,0; pinça: 6–7 (medido em fotos reais)."""
    if not w or len(w) < 21:
        return None
    cm = math.sqrt(sum((w[8][k] - w[5][k]) ** 2 for k in range(3))) * 100
    return cm if cm > 0.1 else None


PINCH_CLOSE, PINCH_OPEN = 0.32, 0.40
PUSH_IN, PUSH_OUT = 1.12, 1.05  # palma 12% maior que um instante antes = encostou; volta a 5% = soltou


def is_pinch(tip_ratio, thumb_base, tip_out, idx_cm=None):
    """Pinça: polegar na ponta do indicador. Com 3D, punho = ponta do indicador encostada na palma
    (1,7–2,0 cm da base) e pinça = 6–7 cm, mesmo com os outros dedos fechados. Só 2D: polegar longe da
    BASE do indicador (punho ≤ 0,19) e ponta para fora (punho ≤ 0,95)."""
    if tip_ratio >= PINCH_CLOSE:
        return False
    if idx_cm is not None:
        return idx_cm > 3.5
    return thumb_base > 0.24 and tip_out > 0.98


class HandInfo:
    def __init__(self, p, aspect, world=None):
        self.bend = bend_of(world)
        self.pinch_cm = pinch_cm_of(world)
        self.idx_cm = idx_cm_of(world)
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
        self.aspect = aspect
        self.len = max(d(5, 8), 1e-4)                    # tamanho visível do indicador (encolhe ao dobrar)
        self.mcp = (X(5), Y(5))                           # junta da base do indicador
        self.dir = ((X(8) - X(5)) / self.len, (Y(8) - Y(5)) / self.len)
        self.tip_out = d(8, 0) / self.size                # ponta longe do pulso (no punho fica perto)
        self.tip_ratio = d(4, 8) / self.size              # pinça
        self.thumb_base = d(4, 5) / self.size  # polegar→base do indicador (longe na pinça)
        self.palm = (d(0, 5) + d(0, 17) + d(5, 17)) / 3   # tamanho da palma (cresce quando a mão chega perto)
        # "L": indicador para cima, polegar para o lado, outros dedos fechados
        self.l_shape = self.pointing and not ext(12, 10) and not ext(16, 14) and not ext(20, 18) and self.thumb > 0.55


class Presser:
    """Reconhece o "toque" de uma mão: dobrar o indicador rápido (ou pinça, se escolhida).
    Também dá o ponto do mouse que NÃO pula quando o dedo dobra."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.reset()

    def reset(self):
        self.base_ratio = None
        self.base_len = None
        self.last_straight = -10_000
        self.down_n = self.up_n = 0
        self.flex = 1.0
        self.bend = None
        self.bend_hist = []
        self.pinch = None
        self.pinch_hist = []
        self.last_pressed = False
        self.off = None  # ponta do indicador − junta da base, medido com a pinça ABERTA
        self.last_bent = -10_000  # o deslize rápido não vale logo depois do dedo dobrar
        self.size_hist = []       # (t, tamanho da palma) para o modo aproximar
        self.push_hist = []
        self.push = 1.0
        self.press_base = None
        self.scale = 1.0

    def _base_size(self, now):
        """Tamanho da palma de um instante antes (0,5 a 1,2 s atrás): aproximar devagar não conta."""
        w = [sz for (tt, sz) in self.size_hist if 500 <= now - tt <= 1200]
        if w:
            return sum(w) / len(w)
        if self.size_hist and now - self.size_hist[0][0] >= 250:
            return self.size_hist[0][1]
        return None

    def _push_val(self, r):
        if not self.cfg.tremor:
            return r
        self.push_hist = (self.push_hist + [r])[-3:]
        return sorted(self.push_hist)[len(self.push_hist) // 2]

    def _push_update(self, h, now, pressed):
        self.size_hist.append((now, h.palm))
        while len(self.size_hist) > 2 and now - self.size_hist[0][0] > 1300:
            self.size_hist.pop(0)
        if not pressed:
            base = self._base_size(now)
            if not base:
                self.push = self.scale = 1.0
                self.down_n = 0
                return False
            r = h.palm / base
            self.push, self.scale = self._push_val(r), r
            self.down_n = self.down_n + 1 if self.push > PUSH_IN else 0
            if self.down_n >= 2:
                self.press_base, self.up_n = base, 0
                return True
            return False
        r = h.palm / self.press_base
        self.push, self.scale = self._push_val(r), r
        self.up_n = self.up_n + 1 if self.push < PUSH_OUT else 0
        if self.up_n >= 2:
            self.size_hist = [(now, h.palm)]
            self.push_hist = []
            self.down_n, self.push, self.scale = 0, 1.0, 1.0
            return False
        return True

    def update(self, h, now, pressed):
        self.last_pressed = pressed
        if self.cfg.push_mode:
            self.flex = 1.0
            return self._push_update(h, now, pressed)
        if self.cfg.pinch_mode:
            self.flex = 1.0
            # (a medida 3D da IA erra quando os dedos se encostam: usamos a da imagem, que vale em qualquer ângulo)
            # encostar: valor cru, 2 quadros seguidos (apertadinha rápida já conta);
            # soltar: com tremor usa a mediana de 5 (vibrar não solta sem querer)
            self.pinch_hist = (self.pinch_hist + [h.tip_ratio])[-5:]
            med = sorted(self.pinch_hist)[len(self.pinch_hist) // 2]
            self.pinch = h.tip_ratio
            if not pressed:
                self.up_n = 0
                self.down_n = self.down_n + 1 if is_pinch(h.tip_ratio, h.thumb_base, h.tip_out, h.idx_cm) else 0
                return self.down_n >= 2
            self.down_n = 0
            v = med if self.cfg.tremor else h.tip_ratio
            self.up_n = self.up_n + 1 if v > PINCH_OPEN else 0
            return self.up_n < 2
            if not pressed:
                self.down_n = self.down_n + 1 if (h.tip_ratio < 0.30 and h.tip_out > 1.05) else 0
                return self.down_n >= 2
            self.up_n = self.up_n + 1 if h.tip_ratio > 0.45 else 0
            return self.up_n < 2
        if h.bend is not None:
            # ângulo real em 3D: esticado < ~30°; toque = passa de 55° em menos de 0,4 s
            if self.cfg.tremor:  # mediana dos últimos 5 quadros: o dedo vibrando não cruza o limite várias vezes
                self.bend_hist = (self.bend_hist + [h.bend])[-5:]
                self.bend = sorted(self.bend_hist)[len(self.bend_hist) // 2]
            else:
                self.bend = h.bend
            if self.bend > 45:
                self.last_bent = now
            if self.bend < 32:
                self.last_straight = now
                self.base_len = h.len if self.base_len is None else self.base_len + (h.len - self.base_len) * 0.2
            tr = self.cfg.tremor
            press_at, release_at, need = (58, 36, 3) if tr else (55, 38, 2)
            if not pressed:
                ok = self.bend > press_at and now - self.last_straight < (500 if tr else 400)
                self.down_n = self.down_n + 1 if ok else 0
                return self.down_n >= need
            self.up_n = self.up_n + 1 if self.bend < release_at else 0
            return self.up_n < need
        r = h.len / h.size
        if self.base_ratio is None:
            self.base_ratio = r
        if not pressed:
            self.base_ratio = r if r > self.base_ratio else self.base_ratio + (r - self.base_ratio) * 0.01
        self.flex = r / self.base_ratio
        if self.flex > 0.9:
            self.last_straight = now
            self.base_len = h.len if self.base_len is None else self.base_len + (h.len - self.base_len) * 0.2
        if not pressed:
            self.down_n = self.down_n + 1 if (self.flex < 0.72 and now - self.last_straight < 350) else 0
            return self.down_n >= 2
        self.up_n = self.up_n + 1 if self.flex > 0.86 else 0
        return self.up_n < 2

    def progress(self):
        if self.cfg.push_mode:
            return min(max((self.push - 1) / (PUSH_IN - 1), 0), 1)
        if self.cfg.pinch_mode:
            return 0.0 if self.pinch is None else min(max((0.62 - self.pinch) / (0.62 - PINCH_CLOSE), 0), 1)
        if self.bend is not None:
            return min(max((self.bend - 25) / 30, 0), 1)
        return min(max((1 - self.flex) / 0.28, 0), 1)

    def point(self, h):
        if self.cfg.push_mode:
            # chegar perto "abre" a imagem a partir do meio: desfaz isso para o mouse não escorregar
            k = min(max(self.scale, 0.7), 1.6)
            return 0.5 + (h.tip_x - 0.5) / k, 0.5 + (h.tip_y - 0.5) / k
        if self.cfg.pinch_mode:
            # cursor preso na junta da base do indicador + distância até a ponta medida com a pinça aberta:
            # juntar os dedos não tira o mouse do lugar
            mx, my = h.mcp[0] / h.aspect, h.mcp[1]
            closing = self.last_pressed or (self.pinch is not None and self.pinch < 0.45)
            if self.off is None or not closing:
                ox, oy = h.tip_x - mx, h.tip_y - my
                self.off = (ox, oy) if self.off is None else (self.off[0] + (ox - self.off[0]) * 0.15,
                                                              self.off[1] + (oy - self.off[1]) * 0.15)
            return mx + self.off[0], my + self.off[1]
        if self.base_len is None:
            return h.tip_x, h.tip_y
        return (h.mcp[0] + h.dir[0] * self.base_len) / h.aspect, h.mcp[1] + h.dir[1] * self.base_len


class Engine:
    def __init__(self, out, cfg, hud=lambda h: None):
        self.out, self.cfg, self.hud = out, cfg, hud
        self.lock = threading.Lock()
        self.paused = False
        self.cur = [0.5, 0.5]
        self.hist = []
        self.fx, self.fy = OneEuro(1.0, 4.0), OneEuro(1.0, 4.0)
        self.guard = JumpGuard()
        self.stab = TremorStabilizer()
        self.fast = (0.5, 0.5)
        self.last_t = 0
        self.hand_since = 0
        self.last_tip = None
        self.presser = Presser(cfg)
        self.presser2 = Presser(cfg)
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

    def on_hand(self, p, aspect, now, world=None):
        self.on_hands([] if p is None else [p], aspect, now, None if world is None else [world])

    def on_hands(self, hands, aspect, now, worlds=None):
        """worlds = os mesmos 21 pontos em 3D (metros), um por mão: medem a dobra real do dedo."""
        with self.lock:
            ok = [i for i, h in enumerate(hands) if h and len(h) >= 21]
            self._frame([hands[i] for i in ok], aspect, now,
                        [worlds[i] if worlds and i < len(worlds) else None for i in ok])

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
        lo = max(0.33, w / 2 + 0.02)
        hi = max(lo, 0.97 - w / 2)
        cy = lo + (hi - lo) * min(max(self.cfg.height, 0.0), 1.0)  # sentado: a tela no ar desce junto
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
    def _frame(self, hands, aspect, now, worlds=None):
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
            self.presser.reset(); self.presser2.reset()
            self.raw_hist = []
            self.palm_since = 0
            self.last_tip = None
            self.fx.reset(); self.fy.reset(); self.stab.reset(); self.guard.reset()
            self._hud(False, status="MOSTRE O INDICADOR PARA A CÂMERA")
            return
        if self.hand_since == 0:
            self.hand_since = now
        self.last_hand_at = now

        infos = [HandInfo(h, aspect, (worlds or [None] * len(hands))[i]) for i, h in enumerate(hands)]
        if len(infos) == 1 or self.last_tip is None:
            prim = next((i for i in infos if i.pointing), infos[0])
        else:
            prim = min(infos, key=lambda i: math.hypot(i.tip_x - self.last_tip[0], i.tip_y - self.last_tip[1]))
        sec = next((i for i in infos if i is not prim), None)
        self.last_tip = (prim.tip_x, prim.tip_y)

        # toque: dobrar o dedo (ou pinça); um toque NOVO só começa com o dedo para fora (punho não toca)
        pressed = self.presser.update(prim, now, self.touching or self.zooming)
        want = pressed and now - self.hand_since > 250 and (
            self.touching or self.zooming or self.cfg.pinch_mode or self.cfg.push_mode or (prim.tip_out > 1.0 and not (prim.bend or 0) > 110))
        press_progress = self.presser.progress()

        # mouse = onde a ponta do indicador estaria com o dedo esticado (não pula ao dobrar)
        b = self.box()
        ptx, pty = self.presser.point(prim)
        gx, gy = self.guard.filter((ptx - b[0]) / (b[2] - b[0]), (pty - b[1]) / (b[3] - b[1]))
        rx = min(max(gx, -0.05), 1.05)
        ry = min(max(gy, -0.05), 1.05)
        # filtro rápido (sempre calculado): o arrastar usa ele, para seguir a mão sem atraso
        self.fast = (min(max(self.fx.filter(rx, now), 0), 1), min(max(self.fy.filter(ry, now), 0), 1))
        if self.cfg.tremor:
            fx, fy = self.stab.filter(rx, ry, now)
            fx, fy = min(max(fx, 0), 1), min(max(fy, 0), 1)
        else:
            fx, fy = self.fast
        if now >= self.frozen_until and not self.zooming:
            self.cur = [fx, fy]
        self.hist.append((now, self.cur[0], self.cur[1]))
        del self.hist[:-20]
        self.raw_hist.append((now, rx, ry))
        del self.raw_hist[:-12]

        # segunda mão (zoom): o mesmo "toque"
        if sec:
            sec_closed = self.presser2.update(sec, now, self.zooming)
        else:
            self.presser2.reset()
            sec_closed = False

        label = None
        progress = 0.0 if self.touching else press_progress

        # fechou a mão em punho no meio de um toque (sem arrastar): cancela
        if self.touching and not self.dragging and not self.cfg.pinch_mode and not self.cfg.push_mode and (prim.tip_out < 0.95 or (prim.bend or 0) > 110):
            self._end_touch(cancel=True)
            self.presser.last_straight = -10_000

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

        # menu: um "L" em cada mão (parado meio segundo) abre/fecha
        if not self.touching and sec is not None and prim.l_shape and sec.l_shape:
            if self.palm_since == 0 or math.hypot(prim.cx - self.palm_at[0], prim.cy - self.palm_at[1]) > prim.size * 0.35:
                self.palm_since, self.palm_at = now, (prim.cx, prim.cy)
            if not self.palm_fired:
                progress = min((now - self.palm_since) / 650, 1.0)
                label = "MENU (L + L)" if self.menu is None else "FECHAR MENU"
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

        p = self.presser
        straight = p.flex > 0.85 if p.bend is None else (p.bend < 35 and now - p.last_bent > 400)
        if not self.touching and straight and not self.menu and not prim.palm_open:
            self._check_fling(now)

        if want and not self.touching:
            self.touching = True
            best = min(self.hist, key=lambda h: abs(h[0] - (now - 120)), default=None)
            self.anchor = [best[1], best[2]] if best else list(self.cur)
            if self.cfg.tremor:  # o clique cai na MÉDIA de onde o mouse esteve um pouco antes
                w = [h for h in self.hist if 100 <= now - h[0] <= 450]
                if w:
                    self.anchor = [sum(h[1] for h in w) / len(w), sum(h[2] for h in w) / len(w)]
            self.cur = list(self.anchor)
            self.frozen_until = now + 180
            self.touch_start = now
            self.dragging = self.long_fired = False
            self.menu_touch = self.menu is not None
            self.dock_hit = self._dock_at(*self.anchor)
            self.last_repeat = 0
            self.slop_n = 0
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
                # fora da área de tolerância por 2 quadros seguidos = arrastar de verdade (tremida não conta)
                slop = max(0.05, 3.5 * self.stab.amp) if self.cfg.tremor else 0.05  # cresce com o tremor
                far = self._dist(self.cur[0] - self.anchor[0], self.cur[1] - self.anchor[1]) > slop
                self.slop_n = self.slop_n + 1 if far else 0
                if self.slop_n >= 2:
                    if self.edge:
                        self.edge_active = True
                        self.edge_moved_at, self.edge_last = now, tuple(self.cur)
                        self._update_edge(now)
                        label = EDGE_LABELS.get(self.edge_action) or EDGE_HINTS.get(self.edge)
                    elif now - self.touch_start > 250 or sec is None:
                        self.dragging = True
                        self.drag_raw = tuple(self.fast)
                        self.out.drag_start(*self.anchor)
                elif self.slop_n == 0:
                    progress = min((now - self.touch_start) / 700, 1.0)
                    label = "SEGURE = CLIQUE DIREITO"
                    if progress >= 1:
                        self.long_fired = True
                        self.out.long_press(*self.anchor)
                        self._flash("CLIQUE DIREITO")
                        progress = 0.0
            if self.dragging:
                g = 1.3  # arrastar rende um pouco mais que o movimento da mão
                self.cur = [min(max(self.anchor[0] + (self.fast[0] - self.drag_raw[0]) * g, 0), 1),
                            min(max(self.anchor[1] + (self.fast[1] - self.drag_raw[1]) * g, 0), 1)]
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
            status = "● APONTE COM O INDICADOR"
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
        self.dock_hit = None
        self.edge, self.edge_active, self.edge_action = None, False, None
