"""
O "cérebro" dos gestos do AirTouch PC.
É a mesma lógica do app Android (GestureEngine.kt), só que em Python.

Recebe os pontos da mão/rosto e chama um objeto "out" com:
  move(x, y), tap(x, y), long_press(x, y), drag_start/drag_move/drag_end(x, y),
  auto_scroll(v), auto_scroll_end(), scroll_step(dir), nav(nome)
Coordenadas de 0..1 (0,0 = canto de cima à esquerda).
"""
import math
import threading

HAND, EYES, BOTH = "hand", "eyes", "both"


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


class Config:
    def __init__(self, mode=HAND, hand_gain=1.0, eye_gain=1.0, dwell=False, screen_hw=9 / 16, edge_scroll=False):
        self.mode, self.hand_gain, self.eye_gain, self.dwell, self.screen_hw = mode, hand_gain, eye_gain, dwell, screen_hw
        self.edge_scroll = edge_scroll


class Hud:
    """O que a interface precisa mostrar."""

    def __init__(self, visible=False, x=0.5, y=0.5, source=0, progress=0.0, label=None, status="",
                 calibrating=False, cal=(0.5, 0.5), hand=None):
        self.visible, self.x, self.y, self.source = visible, x, y, source
        self.progress, self.label, self.status = progress, label, status
        self.calibrating, self.cal, self.hand = calibrating, cal, hand


NAV_NAMES = {"back": "VOLTAR", "home": "ÁREA DE TRABALHO", "recents": "JANELAS", "notifications": "NOTIFICAÇÕES"}

CAL_POINTS = [(0.5, 0.5), (0.12, 0.12), (0.88, 0.12), (0.88, 0.88), (0.12, 0.88)]
CAL_STEP_MS = 1600
CAL_SETTLE_MS = 650


class Engine:
    def __init__(self, out, cfg, hud=lambda h: None):
        self.out, self.cfg, self.hud = out, cfg, hud
        self.lock = threading.Lock()
        self.paused = False
        self.cur = [0.5, 0.5]
        self.hx, self.hy = OneEuro(2.0, 25.0), OneEuro(2.0, 25.0)
        self.palm = None  # posição anterior da palma (o cursor anda pela diferença, como um mouse)
        self.last_hand_move = -10_000
        self.scroll_start_y = 0.0
        self.gaze_follow = False
        self.gx, self.gy = OneEuro(0.6, 2.5), OneEuro(0.6, 2.5)
        self.hist = []
        # mão
        self.hand_since = 0
        self.last_hand_seen = -10_000
        self.pinch = 0
        self.active_pinch = 0
        self.pinch_start = 0
        self.anchor = [0.5, 0.5]
        self.dragging = False
        self.long_fired = False
        self.hold_pose = None
        self.hold_since = 0
        self.hold_fired = False
        self.hold_p = (0, 0)
        self.last_nav = -10_000
        # olhos
        self.cal_start = -1
        self.calibrating = False
        self.cal_samples = []
        self.model_x = self.model_y = None
        self.eyes_closed = False
        self.close_start = 0
        self.gaze_hist = []
        self.dwell_p = [0.5, 0.5]
        self.dwell_since = 0
        self.dwell_fired = True
        self.edge_dir = 0
        self.edge_since = 0
        self.last_edge = -10_000
        self.last_face_use = -10_000
        self.flash_label = None
        self.flash_until = 0
        self.now = 0

    # ------------------------------------------------------------ entradas
    def recalibrate(self):
        with self.lock:
            self.cal_start = -1
            self.calibrating = False

    def shutdown(self):
        with self.lock:
            self._end_pinch(cancel=True)

    def on_hand(self, p, aspect, now):
        with self.lock:
            self._hand(p, aspect, now)

    def on_face(self, p, blink_l, blink_r, now):
        with self.lock:
            self._face(p, blink_l, blink_r, now)

    # ------------------------------------------------------------ mão
    def _dist(self, dx, dy):
        return math.hypot(dx, dy * self.cfg.screen_hw)

    def _flash(self, text):
        self.flash_label, self.flash_until = text, self.now + 700

    def _hand(self, p, aspect, now):
        self.now = now
        if self.cfg.mode == EYES or self.calibrating:
            return
        if self.paused:
            self._end_pinch(cancel=True)
            self.hud(Hud(status="⏸ PAUSADO"))
            return
        if p is None:
            self._end_pinch(cancel=False)
            self.hold_pose = None
            self.hand_since = 0
            self.hx.reset(); self.hy.reset()
            self.palm = None
            if self.cfg.mode == HAND or now - self.last_face_use > 400:
                self.hud(Hud(status="MÃO: NÃO VEJO"))
            return
        if self.hand_since == 0:
            self.hand_since = now
        self.last_hand_seen = now

        def X(i): return p[i][0]
        def Y(i): return p[i][1]
        def d(a, b): return math.hypot((X(a) - X(b)) * aspect, Y(a) - Y(b))

        size = max(d(0, 9), 0.01)
        def ext(tip, pip): return d(tip, 0) > d(pip, 0) * 1.08
        idx, mid, ring, pnk = ext(8, 6), ext(12, 10), ext(16, 14), ext(20, 18)
        r_idx = d(4, 8) / size
        r_mid = d(4, 12) / size
        idx_out = d(8, 0) > size * 1.05
        mid_out = d(12, 0) > size * 1.05

        cx = sum(X(i) for i in (0, 5, 9, 13, 17)) / 5
        cy = sum(Y(i) for i in (0, 5, 9, 13, 17)) / 5
        # como um mouse: anda o quanto a mão anda (não importa em que parte da câmera ela está)
        fx, fy = self.hx.filter(cx, now), self.hy.filter(cy, now)
        if self.palm:
            dx, dy = fx - self.palm[0], fy - self.palm[1]
            dt = max((now - self.palm[2]) / 1000, 0.001)
            accel = 0.55 + 0.9 * min(math.hypot(dx, dy) / dt, 1.5)
            g = 2.6 * self.cfg.hand_gain * accel
            if math.hypot(dx, dy) > 0.0012 and self.active_pinch != 2:
                self.cur = [min(max(self.cur[0] + dx * g, 0), 1), min(max(self.cur[1] + dy * g * 1.1, 0), 1)]
                if math.hypot(dx, dy) > 0.004:
                    self.last_hand_move = now
        self.palm = (fx, fy, now)
        self.hist.append((now, self.cur[0], self.cur[1]))
        del self.hist[:-20]

        prev = self.pinch
        if self.pinch == 0 and now - self.hand_since > 150:
            if r_idx < 0.30 and r_idx <= r_mid and idx_out:
                self.pinch = 1
            elif r_mid < 0.30 and mid_out:
                self.pinch = 2
        elif self.pinch == 1 and r_idx > 0.45:
            self.pinch = 0
        elif self.pinch == 2 and r_mid > 0.45:
            self.pinch = 0

        label, progress = None, 0.0
        if self.pinch and not prev:
            self._start_pinch(now)
        if not self.pinch and prev:
            self._end_pinch(cancel=False)

        if self.pinch == 1:
            moved = self._dist(self.cur[0] - self.anchor[0], self.cur[1] - self.anchor[1])
            if not self.dragging and not self.long_fired:
                if moved > 0.05:
                    self.dragging = True
                    self.out.drag_start(*self.anchor)
                else:
                    progress = min((now - self.pinch_start) / 650, 1.0)
                    if progress >= 1:
                        self.long_fired = True
                        self.out.long_press(*self.anchor)
                        self._flash("CLIQUE DIREITO")
                        progress = 0.0
            if self.dragging:
                self.out.drag_move(*self.cur)
                label = "ARRASTANDO"
            elif not self.long_fired:
                label = "SEGURANDO"
        elif self.pinch == 2:
            # rolagem automática: suba ou desça a mão a partir de onde começou (como um joystick)
            sv = min(max((self.palm[1] - self.scroll_start_y) / 0.10, -1), 1)
            if abs(sv) < 0.15:
                sv = 0.0
            self.out.auto_scroll(sv)
            label = "ROLANDO ↑" if sv < 0 else ("ROLANDO ↓" if sv > 0 else "ROLAR: SUBA OU DESÇA A MÃO")
        if self.pinch:
            self.last_hand_move = now

        if self.pinch != 2:
            if self.pinch == 1 and not self.dragging:
                self.out.move(*self.anchor)
            else:
                self.out.move(*self.cur)

        if self.pinch:
            pose = None
        elif not idx and not mid and not ring and not pnk:
            pose = "fist"
        elif idx and mid and not ring and not pnk:
            pose = "peace"
        elif idx and mid and ring and not pnk:
            pose = "three"
        elif idx and not mid and not ring and pnk:
            pose = "rock"
        else:
            pose = None
        nav = {"fist": "back", "peace": "home", "three": "recents", "rock": "notifications"}.get(pose)
        if nav and now - self.hand_since > 400:
            if self.hold_pose != pose:
                self.hold_pose, self.hold_since, self.hold_fired, self.hold_p = pose, now, False, (cx, cy)
            if math.hypot(cx - self.hold_p[0], cy - self.hold_p[1]) > 0.05:
                self.hold_since, self.hold_p = now, (cx, cy)
            if not self.hold_fired:
                progress = min((now - self.hold_since) / 800, 1.0)
                label = NAV_NAMES[nav]
                if progress >= 1 and now - self.last_nav > 1200:
                    self.hold_fired = True
                    self.last_nav = now
                    self.out.nav(nav)
                    self._flash(NAV_NAMES[nav])
                    progress = 0.0
        else:
            self.hold_pose = None

        if self.flash_label and now < self.flash_until:
            label = self.flash_label
        self.hud(Hud(True, self.cur[0], self.cur[1], 1, progress, label, "● MÃO", hand=p))

    def _start_pinch(self, now):
        best = min(self.hist, key=lambda h: abs(h[0] - (now - 120)), default=None)
        self.anchor = [best[1], best[2]] if best else list(self.cur)
        self.pinch_start = now
        self.active_pinch = self.pinch
        self.dragging = False
        self.long_fired = False
        if self.pinch == 2:
            self.scroll_start_y = self.palm[1] if self.palm else 0.5
            self.cur = list(self.anchor)

    def _end_pinch(self, cancel):
        kind = self.active_pinch
        self.active_pinch = 0
        self.pinch = 0
        if kind == 1:
            if self.dragging:
                self.out.drag_end(*self.cur)
            elif not self.long_fired and not cancel:
                self.out.tap(*self.anchor)
                self._flash("CLIQUE")
        elif kind == 2:
            self.out.auto_scroll_end()
        self.dragging = False
        self.long_fired = False

    # ------------------------------------------------------------ olhos
    def _cal_point(self):
        if not self.calibrating or self.cal_start < 0:
            return CAL_POINTS[0]
        step = min(max(int((self.now - self.cal_start) // CAL_STEP_MS), 0), len(CAL_POINTS) - 1)
        return CAL_POINTS[step]

    def _face(self, p, blink_l, blink_r, now):
        self.now = now
        if self.cfg.mode == HAND:
            return
        if self.paused:
            if self.cfg.mode == EYES:
                self.hud(Hud(status="⏸ PAUSADO"))
            return
        if p is None:
            self.eyes_closed = False
            if self.cfg.mode == EYES or (now - self.last_hand_seen > 600 and not self.calibrating):
                self.hud(Hud(status="OLHOS: NÃO VEJO O ROSTO", calibrating=self.calibrating, cal=self._cal_point()))
            return

        def px(i): return p[i][0]
        def py(i): return p[i][1]

        def hr(iris, c1, c2):
            lo, hi = min(px(c1), px(c2)), max(px(c1), px(c2))
            return (px(iris) - lo) / max(hi - lo, 1e-4)

        # vertical: íris em relação à linha dos cantos do olho (as pálpebras deixavam o cursor preso embaixo)
        def vc(iris, c1, c2): return (py(iris) - (py(c1) + py(c2)) / 2) / max(abs(px(c2) - px(c1)), 1e-4)

        h = (hr(468, 33, 133) + hr(473, 362, 263)) / 2
        v = (vc(468, 33, 133) + vc(473, 362, 263)) / 2
        # para onde o rosto aponta: nariz em relação ao contorno do rosto
        fw = max(abs(px(454) - px(234)), 1e-4)
        fh = max(abs(py(152) - py(10)), 1e-4)
        nx = (px(1) - (px(234) + px(454)) / 2) / fw
        ny = (py(1) - (py(10) + py(152)) / 2) / fh
        closed = (blink_l + blink_r) / 2

        if self.cal_start < 0:
            self.cal_start, self.calibrating, self.cal_samples = now, True, []
            self._end_pinch(cancel=True)
        if self.calibrating:
            step = int((now - self.cal_start) // CAL_STEP_MS)
            if step < len(CAL_POINTS):
                tx, ty = CAL_POINTS[step]
                if (now - self.cal_start) % CAL_STEP_MS > CAL_SETTLE_MS and closed < 0.4:
                    self.cal_samples.append((tx, ty, h, v, nx, ny))
                prog = (now - self.cal_start) / (CAL_STEP_MS * len(CAL_POINTS))
                self.hud(Hud(True, tx, ty, 2, prog, None, "CALIBRANDO OS OLHOS", True, (tx, ty)))
                return
            self.calibrating = False
            self._fit()
            self.gx.reset(); self.gy.reset()
            self.dwell_fired = True

        # mãos e olhos se completam: olhos levam o cursor, a mão ajusta e faz as ações
        hand_here = self.cfg.mode == BOTH and now - self.last_hand_seen < 300
        if hand_here and (self.active_pinch or now - self.last_hand_move < 450):
            return
        self.last_face_use = now
        eyes_only = self.cfg.mode == EYES
        if not eyes_only:
            self.eyes_closed = False
            if closed > 0.5:
                return

        if eyes_only and not self.eyes_closed and closed > 0.6:
            self.eyes_closed = True
            self.close_start = now
            best = min(self.gaze_hist, key=lambda g: abs(g[0] - (now - 180)), default=None)
            if best:
                self.cur = [best[1], best[2]]
        if self.eyes_closed:
            if closed < 0.35:
                self.eyes_closed = False
                dur = now - self.close_start
                if 400 <= dur < 1300 and not self.cfg.dwell:
                    self.out.tap(*self.cur)
                    self._flash("CLIQUE")
                    self.dwell_p, self.dwell_since, self.dwell_fired = list(self.cur), now, True
                elif 1300 <= dur <= 3000:
                    self.out.nav("back")
                    self._flash("VOLTAR")
                self.gx.reset(); self.gy.reset()
            else:
                held = now - self.close_start
                prog = min(held / 1300, 1.0)
                lab = ("ABRA O OLHO (CANCELADO)" if held > 3000 else "ABRA = VOLTAR" if held >= 1300
                       else "ABRA = CLIQUE" if held >= 400 and not self.cfg.dwell else None)
                self.hud(Hud(True, self.cur[0], self.cur[1], 2, prog, lab, "● OLHOS"))
                return

        mx, my = self.model_x, self.model_y
        gx = mx[0] + mx[1] * h + mx[2] * nx if mx else 0.5
        gy = my[0] + my[1] * v + my[2] * ny if my else 0.5
        gx = 0.5 + (gx - 0.5) * self.cfg.eye_gain
        gy = 0.5 + (gy - 0.5) * self.cfg.eye_gain
        if mx and my:  # preso fora da tela? recentraliza aos poucos
            k = 0.03 / max(self.cfg.eye_gain, 0.1)
            dx = gx - 1.02 if gx > 1.02 else (gx + 0.02 if gx < -0.02 else 0)
            dy = gy - 1.02 if gy > 1.02 else (gy + 0.02 if gy < -0.02 else 0)
            self.model_x = mx = (mx[0] - dx * k, mx[1], mx[2])
            self.model_y = my = (my[0] - dy * k, my[1], my[2])
        gz = [min(max(self.gx.filter(gx, now), 0), 1), min(max(self.gy.filter(gy, now), 0), 1)]
        self.gaze_hist.append((now, gz[0], gz[1]))
        del self.gaze_hist[:-20]
        if hand_here:
            far = self._dist(gz[0] - self.cur[0], gz[1] - self.cur[1])
            if far > 0.22:
                self.gaze_follow = True
            elif far < 0.06:
                self.gaze_follow = False
            if not self.gaze_follow:
                self.hud(Hud(True, self.cur[0], self.cur[1], 1, 0.0, None, "● OLHOS + MÃO"))
                return
        else:
            self.gaze_follow = False
        self.cur = gz
        self.out.move(*self.cur)

        progress, label = 0.0, None
        if eyes_only and self.cfg.dwell:
            if self._dist(self.cur[0] - self.dwell_p[0], self.cur[1] - self.dwell_p[1]) > 0.12:
                self.dwell_p, self.dwell_since, self.dwell_fired = list(self.cur), now, False
            if not self.dwell_fired:
                progress = min((now - self.dwell_since) / 1600, 1.0)
                if progress >= 1:
                    self.dwell_fired = True
                    self.out.tap(*self.dwell_p)
                    self._flash("CLIQUE")
                    progress = 0.0

        edge = 0 if not (self.cfg.edge_scroll and eyes_only) else (-1 if self.cur[1] < 0.06 else (1 if self.cur[1] > 0.94 else 0))
        if edge:
            if self.edge_dir != edge:
                self.edge_dir, self.edge_since = edge, now
            elif now - self.edge_since > 700 and now - self.last_edge > 900:
                self.last_edge = now
                self.out.scroll_step(edge)
                self._flash("ROLAR ↑" if edge < 0 else "ROLAR ↓")
        else:
            self.edge_dir = 0

        if self.flash_label and now < self.flash_until:
            label = self.flash_label
        self.hud(Hud(True, self.cur[0], self.cur[1], 2, progress, label, "● OLHOS"))

    def _fit(self):
        s = self.cal_samples
        if len(s) >= 12:
            self.model_x = solve3([(r[2], r[4], r[0]) for r in s])
            self.model_y = solve3([(r[3], r[5], r[1]) for r in s])
            if self.model_x and self.model_y:
                return
        avg = lambda k, dflt: (sum(r[k] for r in s) / len(s)) if s else dflt
        h0, v0, nx0, ny0 = avg(2, 0.5), avg(3, 0.5), avg(4, 0.5), avg(5, 0.5)
        self.model_x = (0.5 - 2 * h0 - 4 * nx0, 2.0, 4.0)
        self.model_y = (0.5 - 3 * v0 - 5 * ny0, 3.0, 5.0)


def solve3(rows):
    """Mínimos quadrados para alvo = w0 + w1*f1 + w2*f2 (com um pouco de regularização)."""
    a = [[0.0] * 3 for _ in range(3)]
    b = [0.0] * 3
    for f1, f2, y in rows:
        f = (1.0, f1, f2)
        for i in range(3):
            for j in range(3):
                a[i][j] += f[i] * f[j]
            b[i] += f[i] * y
    lam = 1e-4 * len(rows)
    a[1][1] += lam
    a[2][2] += lam
    m = [a[i] + [b[i]] for i in range(3)]
    for c in range(3):
        piv = max(range(c, 3), key=lambda r: abs(m[r][c]))
        if abs(m[piv][c]) < 1e-12:
            return None
        m[c], m[piv] = m[piv], m[c]
        for r in range(3):
            if r != c:
                k = m[r][c] / m[c][c]
                for j in range(c, 4):
                    m[r][j] -= k * m[c][j]
    w = tuple(m[i][3] / m[i][i] for i in range(3))
    preds = [w[0] + w[1] * f1 + w[2] * f2 for f1, f2, _ in rows]
    spread = max(preds) - min(preds)
    if not (0.2 <= spread <= 3):
        return None
    return w
