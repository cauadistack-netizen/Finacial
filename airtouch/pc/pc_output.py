"""Mexe no mouse e no teclado do computador (Windows, Mac e Linux)."""
import platform
import threading
import time

from pynput.keyboard import Controller as Keyboard, Key
from pynput.mouse import Button, Controller as Mouse

SYSTEM = platform.system()  # "Windows", "Darwin" (Mac) ou "Linux"


class PcOutput:
    def __init__(self, width, height, on_action=None):
        self.w, self.h = width, height
        self.mouse = Mouse()
        self.kb = Keyboard()
        self.down = False
        self.scroll_last = None
        self.scroll_acc = 0.0
        self.on_action = on_action or (lambda text: None)
        # o mouse desliza até o alvo 120x por segundo (fica liso mesmo com a câmera mais lenta)
        self.target = None
        self.pos = None
        self.lock = threading.Lock()
        threading.Thread(target=self._glide, daemon=True).start()

    def _glide(self):
        while True:
            time.sleep(1 / 120)
            with self.lock:
                if self.target is None:
                    continue
                if self.pos is None:
                    self.pos = list(self.target)
                self.pos[0] += (self.target[0] - self.pos[0]) * 0.35
                self.pos[1] += (self.target[1] - self.pos[1]) * 0.35
                if abs(self.target[0] - self.pos[0]) < 1 and abs(self.target[1] - self.pos[1]) < 1:
                    self.pos = list(self.target)
                    self.target = None  # chegou: solta o mouse (você pode usar o mouse de verdade)
                p = (int(self.pos[0]), int(self.pos[1]))
            try:
                if self.mouse.position != p:
                    self.mouse.position = p
            except Exception:
                pass

    def _px(self, x, y):
        x = min(max(x, 0.0), 1.0)
        y = min(max(y, 0.0), 1.0)
        return int(x * (self.w - 1)), int(y * (self.h - 1))

    def move(self, x, y):
        with self.lock:
            self.target = self._px(x, y)

    def _jump(self, x, y):
        # clique precisa ir exatamente no ponto, sem esperar deslizar
        p = self._px(x, y)
        with self.lock:
            self.target = p
            self.pos = list(p)
        self.mouse.position = p

    def tap(self, x, y):
        self._jump(x, y)
        self.mouse.click(Button.left)

    def long_press(self, x, y):
        self._jump(x, y)
        self.mouse.click(Button.right)

    def drag_start(self, x, y):
        self._jump(x, y)
        if not self.down:
            self.mouse.press(Button.left)
            self.down = True

    def drag_move(self, x, y):
        self.move(x, y)

    def drag_end(self, x, y):
        self._jump(x, y)
        if self.down:
            self.mouse.release(Button.left)
            self.down = False

    # rolar: a mão sobe = o conteúdo sobe (como arrastar uma folha, igual ao celular)
    def scroll_begin(self, x, y):
        self.scroll_last = y
        self.scroll_acc = 0.0

    def scroll_move(self, x, y):
        if self.scroll_last is None:
            self.scroll_last = y
            return
        self.scroll_acc += (y - self.scroll_last) * 30
        self.scroll_last = y
        n = int(self.scroll_acc)
        if n:
            self.scroll_acc -= n
            self.mouse.scroll(0, n)

    def scroll_end(self, x, y):
        self.scroll_last = None

    def scroll_step(self, direction):
        self.mouse.scroll(0, -3 if direction > 0 else 3)

    def _combo(self, *keys):
        for k in keys:
            self.kb.press(k)
        time.sleep(0.03)
        for k in reversed(keys):
            self.kb.release(k)

    def nav(self, name):
        if SYSTEM == "Darwin":
            combos = {
                "back": (Key.cmd, "["),
                "home": (Key.f11,),
                "recents": (Key.ctrl, Key.up),
                "notifications": (Key.cmd, Key.alt, "n"),
                "quick_settings": (Key.cmd, Key.alt, "n"),
            }
        elif SYSTEM == "Windows":
            combos = {
                "back": (Key.alt, Key.left),
                "home": (Key.cmd, "d"),
                "recents": (Key.cmd, Key.tab),
                "notifications": (Key.cmd, "n"),
                "quick_settings": (Key.cmd, "a"),
            }
        else:
            combos = {
                "back": (Key.alt, Key.left),
                "home": (Key.cmd, "d"),
                "recents": (Key.cmd,),
                "notifications": (Key.cmd, "v"),
                "quick_settings": (Key.cmd, "v"),
            }
        keys = combos.get(name)
        if keys:
            self._combo(*keys)

    def fling(self, direction):
        # rolar uma "página" (feed): dedo para cima = descer a página
        self.mouse.scroll(0, -8 if direction > 0 else 8)

    def switch_app(self, direction):
        # trocar de janela: Alt+Tab (no Mac, Cmd+Tab); para a esquerda, com Shift
        main = Key.cmd if SYSTEM == "Darwin" else Key.alt
        if direction < 0:
            self._combo(main, Key.shift, Key.tab)
        else:
            self._combo(main, Key.tab)

    def release_all(self):
        if self.down:
            self.mouse.release(Button.left)
            self.down = False
