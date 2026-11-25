"""Mexe no mouse e no teclado do computador (Windows, Mac e Linux)."""
import platform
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

    def _px(self, x, y):
        x = min(max(x, 0.0), 1.0)
        y = min(max(y, 0.0), 1.0)
        return int(x * (self.w - 1)), int(y * (self.h - 1))

    def move(self, x, y):
        self.mouse.position = self._px(x, y)

    def tap(self, x, y):
        self.move(x, y)
        self.mouse.click(Button.left)

    def long_press(self, x, y):
        self.move(x, y)
        self.mouse.click(Button.right)

    def drag_start(self, x, y):
        self.move(x, y)
        if not self.down:
            self.mouse.press(Button.left)
            self.down = True

    def drag_move(self, x, y):
        self.move(x, y)

    def drag_end(self, x, y):
        self.move(x, y)
        if self.down:
            self.mouse.release(Button.left)
            self.down = False

    # rolar: mão sobe = o conteúdo sobe (como arrastar uma folha)
    def scroll_begin(self, x, y):
        self.scroll_last = y
        self.scroll_acc = 0.0

    def scroll_move(self, x, y):
        if self.scroll_last is None:
            self.scroll_last = y
            return
        self.scroll_acc += (y - self.scroll_last) * 40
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
            }
        elif SYSTEM == "Windows":
            combos = {
                "back": (Key.alt, Key.left),
                "home": (Key.cmd, "d"),
                "recents": (Key.cmd, Key.tab),
                "notifications": (Key.cmd, "n"),
            }
        else:
            combos = {
                "back": (Key.alt, Key.left),
                "home": (Key.cmd, "d"),
                "recents": (Key.cmd,),
                "notifications": (Key.cmd, "v"),
            }
        keys = combos.get(name)
        if keys:
            self._combo(*keys)

    def release_all(self):
        if self.down:
            self.mouse.release(Button.left)
            self.down = False
