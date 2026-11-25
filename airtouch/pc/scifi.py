"""
Visual "ficção científica" do AirTouch PC:
  • VirtualKeyboard: teclado holográfico grande; você digita "tocando" as teclas no ar.
    As teclas NÃO recebem clique: o programa digita direto no aplicativo que está aberto.
  • MenuPanel: menu de comandos prontos em roda (abre com a mão aberta).
  • HoloOverlay (só Windows): camada transparente na tela inteira que desenha a mão
    holográfica e a mira, sem bloquear os cliques (o clique "atravessa").
Tudo em coordenadas 0..1 da tela, iguais às do cérebro dos gestos (engine.py).
"""
import math
import platform
import threading
import time
import tkinter as tk

BG, PANEL, CYAN, MAGENTA, VIOLET, LIME, WHITE, DIM = (
    "#05070D", "#030A14", "#00E5FF", "#FF2BD6", "#8A5CFF", "#9DFF5B", "#FFFFFF", "#5F7A90")

HAND_LINKS = [(0, 1), (1, 2), (2, 3), (3, 4), (0, 5), (5, 6), (6, 7), (7, 8), (5, 9), (9, 10), (10, 11), (11, 12),
              (9, 13), (13, 14), (14, 15), (15, 16), (13, 17), (17, 18), (18, 19), (19, 20), (0, 17)]


def _round_rect(c, x0, y0, x1, y1, r, **kw):
    pts = [x0 + r, y0, x1 - r, y0, x1, y0, x1, y0 + r, x1, y1 - r, x1, y1, x1 - r, y1, x0 + r, y1,
           x0, y1, x0, y1 - r, x0, y0 + r, x0, y0]
    return c.create_polygon(pts, smooth=True, **kw)


# ====================================================================== teclado
class VirtualKeyboard:
    # (rótulo, largura em "teclas")
    ROWS = [
        [(c, 1) for c in "1234567890"] + [("⌫", 1.6)],
        [(c, 1) for c in "qwertyuiop"] + [("ç", 1)],
        [(c, 1) for c in "asdfghjkl"] + [("⏎", 1.9)],
        [("⇧", 1.5)] + [(c, 1) for c in "zxcvbnm"] + [(",", 1), (".", 1), ("?", 1)],
        [("✕", 1.5), ("@", 1), ("␣", 5.5), ("!", 1), ("←", 1), ("→", 1)],
    ]
    SHIFT = dict(zip("1234567890,.?", "!@#$%&*()=;:/"))
    X0, X1, Y0, Y1 = 0.10, 0.90, 0.56, 0.97  # onde o teclado fica na tela

    def __init__(self, root, sw, sh, typer):
        self.root, self.sw, self.sh, self.typer = root, sw, sh, typer
        self.shift = False
        self.visible = False
        self.pressed = None
        self.pressed_until = 0
        self.lock = threading.Lock()
        self.keys = self._layout()
        self.win = tk.Toplevel(root)
        self.win.overrideredirect(True)
        self.win.attributes("-topmost", True)
        try:
            self.win.attributes("-alpha", 0.9)
        except tk.TclError:
            pass
        x0, y0 = int(self.X0 * sw), int(self.Y0 * sh)
        self.w, self.h = int((self.X1 - self.X0) * sw), int((self.Y1 - self.Y0) * sh)
        self.win.geometry(f"{self.w}x{self.h}+{x0}+{y0}")
        self.canvas = tk.Canvas(self.win, width=self.w, height=self.h, bg=PANEL, highlightthickness=0)
        self.canvas.pack()
        self.win.withdraw()
        self.hover = None
        self._draw()

    def _layout(self):
        keys = []  # (label, x0, y0, x1, y1) em frações da tela
        top_pad = 0.035
        rh = (self.Y1 - self.Y0 - top_pad) / len(self.ROWS)
        for r, row in enumerate(self.ROWS):
            units = sum(wid for _, wid in row)
            kw = (self.X1 - self.X0) / units
            x = self.X0
            y0 = self.Y0 + top_pad + r * rh
            for label, wid in row:
                keys.append((label, x, y0, x + wid * kw, y0 + rh))
                x += wid * kw
        return keys

    def _label(self, k):
        if not self.shift:
            return k
        if k.isalpha() and len(k) == 1:
            return k.upper()
        return self.SHIFT.get(k, k)

    # chamada da thread da câmera: só faz conta, não mexe na janela
    def key_at(self, x, y):
        if not self.visible:
            return None
        for label, x0, y0, x1, y1 in self.keys:
            if x0 <= x <= x1 and y0 <= y <= y1:
                return label
        if self.X0 <= x <= self.X1 and self.Y0 <= y <= self.Y1:
            return ""  # em cima do teclado, entre teclas: não clica atrás
        return None

    def press(self, label):
        """Uma tecla foi "tocada" no ar."""
        if not label:
            return
        with self.lock:
            self.pressed, self.pressed_until = label, time.monotonic() + 0.25
            if label == "⇧":
                self.shift = not self.shift
                return
            if label == "✕":
                self.visible_request = False
                return
            out = self._label(label)
            if self.shift and label.isalpha():
                self.shift = False  # maiúscula só para a próxima letra
        self.typer(out)

    def show(self, on):
        self.visible = on
        if on:
            self.win.deiconify()
            self.win.lift()
        else:
            self.win.withdraw()

    def tick(self, mx, my):
        """Atualiza o destaque da tecla embaixo do cursor (chamado pela janela principal)."""
        if getattr(self, "visible_request", None) is False:
            self.visible_request = None
            self.show(False)
        if not self.visible:
            return
        hover = None
        for label, x0, y0, x1, y1 in self.keys:
            if x0 <= mx <= x1 and y0 <= my <= y1:
                hover = label
        pressed = self.pressed if time.monotonic() < self.pressed_until else None
        state = (hover, pressed, self.shift)
        if state != getattr(self, "_last", None):
            self._last = state
            self.hover = hover
            self._draw(pressed)

    def _draw(self, pressed=None):
        c = self.canvas
        c.delete("all")
        c.create_rectangle(1, 1, self.w - 2, self.h - 2, outline=CYAN, width=2)
        c.create_text(14, 12, text="◢ TECLADO HOLOGRÁFICO ◣   toque nas teclas no ar · ✕ fecha",
                      fill=CYAN, anchor="w", font=("Segoe UI", 10, "bold"))
        fx0, fy0 = self.X0 * self.sw, self.Y0 * self.sh
        for label, x0, y0, x1, y1 in self.keys:
            a, b = x0 * self.sw - fx0 + 3, y0 * self.sh - fy0 + 3
            cc, d = x1 * self.sw - fx0 - 3, y1 * self.sh - fy0 - 3
            hot = label == self.hover
            down = label == pressed or (label == "⇧" and self.shift)
            fill = MAGENTA if down else ("#06303A" if hot else "#071321")
            _round_rect(c, a, b, cc, d, 10, fill=fill, outline=WHITE if hot else CYAN, width=2 if hot else 1)
            txt = {"␣": "espaço"}.get(label, self._label(label))
            c.create_text((a + cc) / 2, (b + d) / 2, text=txt, fill=WHITE,
                          font=("Segoe UI", 20 if len(txt) == 1 else 13, "bold"))


# ====================================================================== menu
class MenuPanel:
    def __init__(self, root, sw, sh):
        self.root, self.sw, self.sh = root, sw, sh
        self.slots = None
        self.win = tk.Toplevel(root)
        self.win.overrideredirect(True)
        self.win.attributes("-topmost", True)
        try:
            self.win.attributes("-alpha", 0.92)
        except tk.TclError:
            pass
        self.canvas = tk.Canvas(self.win, bg=PANEL, highlightthickness=0)
        self.canvas.pack(fill="both", expand=True)
        self.win.withdraw()
        self._last = None

    def show(self, slots):
        self.slots = slots
        if not slots:
            self.win.withdraw()
            return
        pad = 0.02
        self.bx0 = min(s.cx - s.rx for s in slots) - pad
        self.by0 = min(s.cy - s.ry for s in slots) - pad
        bx1 = max(s.cx + s.rx for s in slots) + pad
        by1 = max(s.cy + s.ry for s in slots) + pad
        w, h = int((bx1 - self.bx0) * self.sw), int((by1 - self.by0) * self.sh)
        self.win.geometry(f"{w}x{h}+{int(self.bx0 * self.sw)}+{int(self.by0 * self.sh)}")
        self.win.deiconify()
        self.win.lift()
        self._last = None

    def tick(self, mx, my):
        if not self.slots:
            return
        hover = next((s for s in self.slots if s.contains(mx, my)), None)
        t = int(time.monotonic() * 8)
        if (hover, t) == self._last:
            return
        self._last = (hover, t)
        c = self.canvas
        c.delete("all")
        def X(v): return (v - self.bx0) * self.sw
        def Y(v): return (v - self.by0) * self.sh
        cx, cy = X(0.5), Y(0.5)
        for s in self.slots:
            c.create_line(cx, cy, X(s.cx), Y(s.cy), fill="#0B4A57")
        r = 0.06 * self.sh
        start = (time.monotonic() * 90) % 360
        c.create_arc(cx - r, cy - r, cx + r, cy + r, start=start, extent=270, style="arc", outline=CYAN, width=3)
        c.create_text(cx, cy, text="COMANDOS", fill=WHITE, font=("Segoe UI", 12, "bold"))
        for s in self.slots:
            hot = s is hover
            rx, ry = s.rx * self.sw * (1.1 if hot else 1), s.ry * self.sh * (1.1 if hot else 1)
            x, y = X(s.cx), Y(s.cy)
            if hot:
                c.create_oval(x - rx - 8, y - ry - 8, x + rx + 8, y + ry + 8, outline="#0B6E80", width=6)
            c.create_oval(x - rx, y - ry, x + rx, y + ry, fill="#071321", outline=WHITE if hot else CYAN, width=2)
            c.create_text(x, y - ry * 0.12, text=s.item.icon, fill=WHITE, font=("Segoe UI Emoji", 24))
            c.create_text(x, y + ry * 0.55, text=s.item.label, fill=WHITE if hot else CYAN, font=("Segoe UI", 9, "bold"))


# ====================================================================== mão holográfica (Windows)
class HoloOverlay:
    """Camada transparente que deixa o clique passar. Só liga se o Windows confirmar isso."""
    KEY = "#010203"

    def __init__(self, root, sw, sh):
        self.ok = False
        self.root, self.sw, self.sh = root, sw, sh
        if platform.system() != "Windows":
            return
        try:
            import ctypes
            win = tk.Toplevel(root)
            win.overrideredirect(True)
            win.attributes("-topmost", True)
            win.configure(bg=self.KEY)
            win.attributes("-transparentcolor", self.KEY)
            win.geometry(f"{sw}x{sh}+0+0")
            canvas = tk.Canvas(win, width=sw, height=sh, bg=self.KEY, highlightthickness=0)
            canvas.pack()
            win.update_idletasks()
            user32 = ctypes.windll.user32
            hwnd = user32.GetParent(win.winfo_id()) or win.winfo_id()
            GWL_EXSTYLE, WS_EX_LAYERED, WS_EX_TRANSPARENT, WS_EX_TOOLWINDOW, WS_EX_NOACTIVATE = (
                -20, 0x80000, 0x20, 0x80, 0x08000000)
            style = user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
            user32.SetWindowLongW(hwnd, GWL_EXSTYLE,
                                  style | WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE)
            check = user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
            if not (check & WS_EX_TRANSPARENT and check & WS_EX_LAYERED):
                win.destroy()  # sem garantia de que o clique atravessa: não usa
                return
            self.win, self.canvas, self.ok = win, canvas, True
            win.withdraw()
            self.shown = False
        except Exception:
            self.ok = False

    def draw(self, hud, box, on):
        if not self.ok:
            return
        if not on:
            if self.shown:
                self.win.withdraw(); self.shown = False
            return
        if not self.shown:
            self.win.deiconify(); self.shown = True
        c = self.canvas
        c.delete("all")
        if not hud or not hud.visible:
            return
        def mx(v): return (v - box[0]) / (box[2] - box[0]) * self.sw
        def my(v): return (v - box[1]) / (box[3] - box[1]) * self.sh
        col = MAGENTA if hud.touching else CYAN
        # mãozinha do tamanho de um cursor, com a ponta do indicador no mouse
        def small_hand(p, ax, ay, colr):
            hx, hy = (p[8][0] - p[0][0]) * 1.33, p[8][1] - p[0][1]
            k = 70 / max(math.hypot(hx, hy), 1e-3)
            def px(i): return ax + (p[i][0] - p[8][0]) * 1.33 * k
            def py(i): return ay + (p[i][1] - p[8][1]) * k
            for a, b in HAND_LINKS:
                c.create_line(px(a), py(a), px(b), py(b), fill=colr, width=2, capstyle="round")
            for i in range(21):
                if i != 8:
                    c.create_oval(px(i) - 2, py(i) - 2, px(i) + 2, py(i) + 2, fill=WHITE if i == 4 else colr, outline="")
        if hud.hand2:
            small_hand(hud.hand2, mx(hud.hand2[8][0]), my(hud.hand2[8][1]), VIOLET)
        if hud.hand:
            small_hand(hud.hand, hud.x * self.sw, hud.y * self.sh, col)
        if hud.zoom and hud.hand and hud.hand2:
            a, b = hud.hand[8], hud.hand2[8]
            c.create_line(mx(a[0]), my(a[1]), mx(b[0]), my(b[1]), fill=MAGENTA, width=4)
        x, y = hud.x * self.sw, hud.y * self.sh
        r = 18 if hud.touching else 26
        t = time.monotonic() * 1.2
        c.create_oval(x - r, y - r, x + r, y + r, outline=col, width=2)
        for k in range(4):
            ang = t + k * math.pi / 2
            c.create_line(x + math.cos(ang) * (r + 6), y + math.sin(ang) * (r + 6),
                          x + math.cos(ang) * (r + 14), y + math.sin(ang) * (r + 14), fill=WHITE, width=2)
        if hud.progress > 0:
            c.create_arc(x - r + 3, y - r + 3, x + r - 3, y + r - 3, start=90, extent=-360 * hud.progress,
                         style="arc", outline=LIME, width=4)
        if hud.edge:
            th = 8
            rect = {"bottom": (self.sw * 0.25, self.sh - th - 4, self.sw * 0.75, self.sh - 4),
                    "left": (2, self.sh * 0.3, 2 + th, self.sh * 0.7),
                    "right": (self.sw - th - 2, self.sh * 0.3, self.sw - 2, self.sh * 0.7),
                    "top": (self.sw * 0.25, 4, self.sw * 0.75, 4 + th)}.get(hud.edge)
            if rect:
                c.create_rectangle(*rect, fill=LIME, outline="")
