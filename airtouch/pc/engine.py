"""
O "cérebro" dos gestos do AirTouch PC: tudo com o dedo indicador.
É a mesma lógica do app Android (GestureEngine.kt), só que em Python.

  • Indicador levantado e mexendo            → mexe o mouse
  • Abrir o polegar e fechar de novo          → clique (o mouse não sai do lugar)
  • Pinça (polegar na ponta do indicador)    → segurar = clique direito, mover = arrastar
  • Indicador + dedo do meio levantados      → rolar (subindo/descendo a mão)
  • Fechar o indicador                       → o mouse fica parado (para reposicionar a mão)
  • Punho / mão aberta / três dedos / chifrinho, parados → voltar / área de trabalho / janelas / notificações

Chama um objeto "out" com: move, tap, long_press, drag_start/drag_move/drag_end,
scroll_begin/scroll_move/scroll_end, nav(nome). Coordenadas de 0..1.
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


class Config:
    def __init__(self, speed=1.0, screen_hw=9 / 16):
        self.speed, self.screen_hw = speed, screen_hw


class Hud:
    def __init__(self, visible=False, x=0.5, y=0.5, progress=0.0, label=None, status="", hand=None):
        self.visible, self.x, self.y = visible, x, y
        self.progress, self.label, self.status, self.hand = progress, label, status, hand


NAV_NAMES = {"back": "VOLTAR", "home": "ÁREA DE TRABALHO", "recents": "JANELAS", "notifications": "NOTIFICAÇÕES"}
NAV_OF = {"fist": "back", "palm": "home", "three": "recents", "rock": "notifications"}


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
        self.pose = None
        self.candidate, self.candidate_n = None, 0
        self.pressed = False
        self.thumb_open_at = -10_000
        self.thumb_closed = True
        self.click_pending_at = 0
        self.frozen_until = 0
        self.pinch_on = False
        self.pinch_end_at = -10_000
        self.press_start = 0
        self.anchor = [0.5, 0.5]
        self.dragging = False
        self.long_fired = False
        self.scrolling = False
        self.scroll_ref_y = 0.0
        self.hold_pose = None
        self.hold_since = 0
        self.hold_fired = False
        self.hold_p = (0, 0)
        self.last_nav = -10_000
        self.flash_label, self.flash_until = None, 0

    def shutdown(self):
        with self.lock:
            self._release()
            self._stop_scroll()

    def on_hand(self, p, aspect, now):
        with self.lock:
            self._frame(p, aspect, now)

    def _flash(self, text):
        self.flash_label, self.flash_until = text, self.last_t + 700

    def _dist(self, dx, dy):
        return math.hypot(dx, dy * self.cfg.screen_hw)

    def _frame(self, p, aspect, now):
        if self.paused:
            self._release()
            self._stop_scroll()
            self.pinch_on, self.click_pending_at = False, 0
            self.hud(Hud(status="⏸ PAUSADO"))
            return
        if p is None:
            self._release()
            self._stop_scroll()
            self.pinch_on, self.click_pending_at, self.thumb_closed = False, 0, True
            self.hand_since = 0
            self.ref = None
            self.fx.reset(); self.fy.reset()
            self.pose, self.candidate, self.candidate_n = None, None, 0
            self.hold_pose = None
            self.hud(Hud(status="MÃO: NÃO VEJO"))
            return
        if self.hand_since == 0:
            self.hand_since = now

        def X(i): return p[i][0] * aspect
        def Y(i): return p[i][1]
        def d(a, b): return math.hypot(X(a) - X(b), Y(a) - Y(b))

        size = max(d(0, 9), 0.02)
        def ext(tip, pip): return d(tip, 0) > d(pip, 0) * 1.08
        idx, mid, ring, pnk = ext(8, 6), ext(12, 10), ext(16, 14), ext(20, 18)

        if idx and not mid and not ring and not pnk:
            raw = "point"
        elif idx and mid and not ring and not pnk:
            raw = "scroll"
        elif not idx and not mid and not ring and not pnk:
            raw = "fist"
        elif idx and mid and ring and pnk:
            raw = "palm"
        elif idx and mid and ring and not pnk:
            raw = "three"
        elif idx and not mid and not ring and pnk:
            raw = "rock"
        else:
            raw = "other"
        if raw == self.candidate:
            self.candidate_n += 1
        else:
            self.candidate, self.candidate_n = raw, 1
        if self.candidate_n >= 2 or self.pose is None:
            self.pose = self.candidate
        pose = self.pose

        # polegar aberto (arminha) ou fechado (encostado no lado do indicador)
        thumb = min(d(4, 5), d(4, 6)) / size
        if thumb > 0.70 and not self.pinch_on:
            self.thumb_open_at = now
        was_closed = self.thumb_closed
        if self.thumb_closed and thumb > 0.62:
            self.thumb_closed = False
        elif not self.thumb_closed and thumb < 0.42:
            self.thumb_closed = True
        # pinça: polegar na ponta do indicador, com o indicador esticado (no punho o dedo fica perto do pulso)
        tip_ratio, tip_out = d(4, 8) / size, d(8, 0) / size
        if not self.pinch_on and tip_ratio < 0.30 and tip_out > 1.15 and now - self.hand_since > 200:
            self.pinch_on = True
        elif self.pinch_on and (tip_ratio > 0.45 or tip_out < 1.0):
            self.pinch_on = False

        tx = 0.75 * X(8) + 0.25 * X(7)
        ty = 0.75 * Y(8) + 0.25 * Y(7)
        fx, fy = self.fx.filter(tx, now), self.fy.filter(ty, now)
        dt = 0.033 if self.last_t == 0 else max((now - self.last_t) / 1000, 0.001)
        self.last_t = now

        label, progress = None, 0.0

        # mover: o cursor só anda quando o dedo se afasta da "guia" (tremida não mexe, lento mexe)
        can_move = pose == "point" or self.pressed
        if self.ref is None or not can_move:
            self.ref = [fx, fy]
        else:
            vx, vy = fx - self.ref[0], fy - self.ref[1]
            dd = math.hypot(vx, vy)
            dz = 0.018 * size
            if dd > dz:
                k = (dd - dz) / dd
                mx, my = vx * k, vy * k
                self.ref[0] += mx
                self.ref[1] += my
                speed = math.hypot(mx, my) / size / dt
                accel = min(max(0.35 + 0.32 * speed, 0.35), 2.4)
                g = 0.55 * self.cfg.speed * accel
                frozen = now < self.frozen_until or self.click_pending_at or (self.pressed and now - self.press_start < 220)
                if not frozen:
                    self.cur[0] = min(max(self.cur[0] + mx / size * g, 0), 1)
                    self.cur[1] = min(max(self.cur[1] + my / size * g / math.sqrt(max(self.cfg.screen_hw, 0.3)), 0), 1)
        self.hist.append((now, self.cur[0], self.cur[1]))
        del self.hist[:-20]

        # clique: abrir e fechar o polegar
        if (not was_closed and self.thumb_closed and now - self.thumb_open_at < 1500 and now - self.pinch_end_at > 700
                and pose == "point" and raw == "point" and not self.pinch_on and not self.pressed and now - self.hand_since > 200):
            self.click_pending_at = now
            self._set_anchor(now - 100)
            self.cur = list(self.anchor)
        if self.click_pending_at:
            if self.pinch_on or pose != "point":
                self.click_pending_at = 0
            elif now - self.click_pending_at >= 90:
                self.click_pending_at = 0
                self.frozen_until = now + 150
                self.out.tap(*self.anchor)
                self._flash("CLIQUE")

        # pinça: segurar = clique direito, mover = arrastar
        if self.pinch_on and not self.pressed:
            self.pressed = True
            self.press_start = now
            self.dragging = self.long_fired = False
            self._set_anchor(now - 120)
            self.cur = list(self.anchor)
        elif not self.pinch_on and self.pressed:
            self._release()
            self.pinch_end_at = now
        if self.pressed:
            if not self.dragging and not self.long_fired:
                if self._dist(self.cur[0] - self.anchor[0], self.cur[1] - self.anchor[1]) > 0.035:
                    self.dragging = True
                    self.out.drag_start(*self.anchor)
                else:
                    progress = min((now - self.press_start) / 650, 1.0)
                    label = "SEGURANDO"
                    if progress >= 1:
                        self.long_fired = True
                        self.out.long_press(*self.anchor)
                        self._flash("CLIQUE DIREITO")
                        progress = 0.0
            if self.dragging:
                self.out.drag_move(*self.cur)
                label = "ARRASTANDO"

        if pose == "scroll" and not self.pressed:
            if not self.scrolling:
                self.scrolling = True
                self.scroll_ref_y = fy
                self.out.scroll_begin(*self.cur)
            dy = (fy - self.scroll_ref_y) / size * 0.6 / math.sqrt(max(self.cfg.screen_hw, 0.3)) * self.cfg.speed
            self.out.scroll_move(self.cur[0], min(max(self.cur[1] + dy, 0), 1))
            label = "ROLANDO"
        else:
            self._stop_scroll()

        nav = NAV_OF.get(pose)
        if nav and not self.pressed and now - self.hand_since > 400:
            hx, hy = X(9), Y(9)
            if self.hold_pose != pose:
                self.hold_pose, self.hold_since, self.hold_fired, self.hold_p = pose, now, False, (hx, hy)
            if math.hypot(hx - self.hold_p[0], hy - self.hold_p[1]) > size * 0.35:
                self.hold_since, self.hold_p = now, (hx, hy)
            if not self.hold_fired:
                need = 1000 if pose == "palm" else 800
                progress = min((now - self.hold_since) / need, 1.0)
                label = NAV_NAMES[nav]
                if progress >= 1 and now - self.last_nav > 1200:
                    self.hold_fired = True
                    self.last_nav = now
                    self.out.nav(nav)
                    self._flash(NAV_NAMES[nav])
                    progress = 0.0
        else:
            self.hold_pose = None

        self.out.move(*self.cur)
        if self.flash_label and now < self.flash_until:
            label = self.flash_label
        status = "● PINÇA" if self.pressed else {"point": "● DEDO", "scroll": "● ROLAR"}.get(pose, "● MÃO (levante o indicador)")
        self.hud(Hud(True, self.cur[0], self.cur[1], progress, label, status, hand=p))

    def _set_anchor(self, t):
        best = min(self.hist, key=lambda h: abs(h[0] - t), default=None)
        self.anchor = [best[1], best[2]] if best else list(self.cur)

    def _release(self):
        if not self.pressed:
            return
        self.pressed = False
        if self.dragging:
            self.out.drag_end(*self.cur)
        self.dragging = self.long_fired = False

    def _stop_scroll(self):
        if self.scrolling:
            self.scrolling = False
            self.out.scroll_end(*self.cur)
