"""
AirTouch PC
Controle o computador inteiro com o dedo indicador, usando:
  - a webcam do próprio computador, ou
  - o celular com o app AirTouch (modo "Um computador (PC)").

Atalho para pausar/continuar a qualquer momento: Ctrl + Alt + P
"""
import os
import platform
import queue
import random
import socket
import sys
import threading
import time
import tkinter as tk
import urllib.request
from tkinter import messagebox, ttk

if platform.system() == "Windows":
    # sem isso, em telas com "zoom" (125%, 150%) o mouse vai para o lugar errado
    try:
        import ctypes
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass

from engine import EDGE_HINTS, Config, Engine, Hud, layout_menu, pc_dock, pc_menu  # noqa: E402
from scifi import HoloOverlay, MenuPanel, VirtualKeyboard  # noqa: E402

PORT = 47777
BEACON_PORT = 47778
MODEL_DIR = os.path.join(os.path.expanduser("~"), ".airtouch")
MODELS = {
    "hand": ("https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task",
             "hand_landmarker.task"),
}
HAND_LINKS = [(0, 1), (1, 2), (2, 3), (3, 4), (0, 5), (5, 6), (6, 7), (7, 8), (5, 9), (9, 10), (10, 11), (11, 12),
              (9, 13), (13, 14), (14, 15), (15, 16), (13, 17), (17, 18), (18, 19), (19, 20), (0, 17)]

BG, CARD, CYAN, MAGENTA, LIME, DIM = "#05070D", "#0B1220", "#00E5FF", "#FF2BD6", "#9DFF5B", "#8FA3B8"


def model_path(kind, progress=None):
    url, name = MODELS[kind]
    # no AirTouch.exe a inteligência já vem dentro do programa (não precisa baixar)
    bundled = os.path.join(getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__))), "models", name)
    if os.path.exists(bundled) and os.path.getsize(bundled) > 0:
        return bundled
    path = os.path.join(MODEL_DIR, name)
    if os.path.exists(path) and os.path.getsize(path) > 0:
        return path
    os.makedirs(MODEL_DIR, exist_ok=True)
    tmp = path + ".part"
    with urllib.request.urlopen(url, timeout=30) as r, open(tmp, "wb") as f:
        total = int(r.headers.get("Content-Length") or 0)
        done = 0
        while True:
            chunk = r.read(65536)
            if not chunk:
                break
            f.write(chunk)
            done += len(chunk)
            if progress and total:
                progress(kind, done * 100 // total)
    os.replace(tmp, path)
    return path


def local_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # não envia nada; só descobre qual placa de rede é usada
        return s.getsockname()[0]
    except Exception:
        return "127.0.0.1"
    finally:
        s.close()


# ====================================================================== webcam
class CameraWorker(threading.Thread):
    def __init__(self, app, cam_index):
        super().__init__(daemon=True)
        self.app, self.cam_index = app, cam_index
        self.stop_flag = threading.Event()

    def run(self):
        try:
            self._run()
        except Exception as e:  # mostra o erro em vez de fechar calado
            self.app.events.put(("error", f"{type(e).__name__}: {e}"))
        finally:
            self.app.events.put(("stopped", None))

    def _run(self):
        import cv2
        import mediapipe as mp
        from mediapipe.tasks.python import BaseOptions
        from mediapipe.tasks.python import vision

        def prog(kind, pct):
            self.app.events.put(("status", f"Baixando inteligência da mão: {pct}%"))

        hand = vision.HandLandmarker.create_from_options(vision.HandLandmarkerOptions(
            base_options=BaseOptions(model_asset_path=model_path("hand", prog)),
            running_mode=vision.RunningMode.VIDEO, num_hands=2,
            min_hand_detection_confidence=0.6, min_hand_presence_confidence=0.5, min_tracking_confidence=0.5))

        backend = cv2.CAP_DSHOW if platform.system() == "Windows" else cv2.CAP_ANY
        cap = cv2.VideoCapture(self.cam_index, backend)
        if not cap.isOpened():
            cap = cv2.VideoCapture(self.cam_index)
        if not cap.isOpened():
            raise RuntimeError("Não consegui abrir a webcam. Feche outros programas que usam a câmera.")
        cap.set(cv2.CAP_PROP_FRAME_WIDTH, 640)
        cap.set(cv2.CAP_PROP_FRAME_HEIGHT, 480)
        cap.set(cv2.CAP_PROP_BUFFERSIZE, 1)  # sem fila de quadros velhos (era um atraso grande)
        self.app.events.put(("status", "Ligado! Mostre a mão para a webcam."))

        engine = self.app.engine
        t0 = time.monotonic()
        last_ts = -1
        frame_no = 0
        try:
            while not self.stop_flag.is_set():
                ok, frame = cap.read()
                if not ok:
                    time.sleep(0.02)
                    continue
                frame = cv2.flip(frame, 1)  # espelho, como selfie
                h, w = frame.shape[:2]
                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                image = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb)
                ts = int((time.monotonic() - t0) * 1000)
                if ts <= last_ts:
                    ts = last_ts + 1
                last_ts = ts
                now = int(time.monotonic() * 1000)
                frame_no += 1
                res = hand.detect_for_video(image, ts)
                hands = [[(lm.x, lm.y) for lm in hl] for hl in res.hand_landmarks]
                worlds = [[(lm.x, lm.y, lm.z) for lm in wl] for wl in res.hand_world_landmarks]
                engine.on_hands(hands, w / h, now, worlds)

                # prévia pequena com o esqueleto da mão
                small = cv2.resize(frame, (320, 240))
                bx = engine.box()  # a "tela no ar": deixe a ponta do indicador dentro do quadrado verde
                cv2.rectangle(small, (int(bx[0] * 320), int(bx[1] * 240)), (int(bx[2] * 320), int(bx[3] * 240)), (91, 255, 157), 2)
                for k, pts in enumerate(hands):
                    cv2.circle(small, (int(pts[8][0] * 320), int(pts[8][1] * 240)), 7, (91, 255, 157), 2)
                    color = (255, 229, 0) if k == 0 else (255, 92, 138)
                    for a, b in HAND_LINKS:
                        cv2.line(small, (int(pts[a][0] * 320), int(pts[a][1] * 240)),
                                 (int(pts[b][0] * 320), int(pts[b][1] * 240)), color, 2)
                    for x, y in pts:
                        cv2.circle(small, (int(x * 320), int(y * 240)), 3, (214, 43, 255), -1)
                self.app.set_preview(cv2.cvtColor(small, cv2.COLOR_BGR2RGB))
        finally:
            cap.release()
            hand.close()


# ====================================================================== celular
class PhoneReceiver(threading.Thread):
    """Recebe os gestos do app AirTouch no celular pela rede Wi-Fi."""

    def __init__(self, app, code):
        super().__init__(daemon=True)
        self.app, self.code = app, code
        self.stop_flag = threading.Event()

    def run(self):
        out = self.app.output
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind(("0.0.0.0", PORT))
        except OSError as e:
            self.app.events.put(("error", f"A porta {PORT} já está em uso ({e}). Feche outro AirTouch PC aberto."))
            self.app.events.put(("stopped", None))
            return
        sock.settimeout(0.5)
        beacon = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        beacon.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        name = socket.gethostname()[:40]
        last_beacon = 0
        phone = None
        last_msg = 0
        warned = False
        try:
            while not self.stop_flag.is_set():
                if time.monotonic() - last_beacon > 1:
                    last_beacon = time.monotonic()
                    try:
                        beacon.sendto(f"AIRTOUCH_PC {name}".encode(), ("255.255.255.255", BEACON_PORT))
                    except OSError:
                        pass
                if phone and time.monotonic() - last_msg > 3:
                    phone = None
                    out.release_all()
                    self.app.events.put(("status", "Celular desconectado. Esperando..."))
                try:
                    data, addr = sock.recvfrom(512)
                except socket.timeout:
                    continue
                parts = data.decode(errors="ignore").split()
                if len(parts) < 3 or parts[0] != "AT1":
                    continue
                if parts[1] != self.code:
                    if not warned:
                        warned = True
                        self.app.events.put(("status", f"O celular {addr[0]} mandou o código errado. Confira o código."))
                    continue
                last_msg = time.monotonic()
                if phone != addr[0]:
                    phone = addr[0]
                    self.app.events.put(("status", f"Celular conectado ({phone}). Pode usar!"))
                if self.app.paused:
                    continue
                self.apply(out, parts[2], parts[3:])
        finally:
            out.release_all()
            sock.close()
            beacon.close()
            self.app.events.put(("stopped", None))

    def apply(self, out, cmd, args):
        try:
            f = [float(a) for a in args]
        except ValueError:
            return
        xy = f[:2] if len(f) >= 2 else None
        if cmd == "move" and xy:
            out.move(*xy)
        elif cmd == "tap" and xy:
            out.tap(*xy); self.app.flash("CLIQUE")
        elif cmd == "long" and xy:
            out.long_press(*xy); self.app.flash("CLIQUE DIREITO")
        elif cmd == "down" and xy:
            out.drag_start(*xy)
        elif cmd == "drag" and xy:
            out.drag_move(*xy)
        elif cmd == "up" and xy:
            out.drag_end(*xy)
        elif cmd == "ascroll" and f:
            out.auto_scroll(f[0])
        elif cmd == "aend":
            out.auto_scroll_end()
        elif cmd == "step" and f:
            out.scroll_step(int(f[0]))
        elif cmd == "zstart" and xy:
            out.zoom_start(*xy)
        elif cmd == "zoom" and f:
            out.zoom_update(f[0])
        elif cmd == "zend":
            out.zoom_end()
        elif cmd == "menushow" and f:
            out.menu_shown(f[0] > 0)
        elif cmd == "menu" and args:
            out.menu_action(args[0])
        elif cmd == "fling" and f:
            out.fling(int(f[0]))
            self.app.flash("↑ PRÓXIMO" if f[0] > 0 else "↓ ANTERIOR")
        elif cmd == "switch" and f:
            out.switch_app(int(f[0]))
            self.app.flash("TROCAR JANELA")
        elif cmd == "nav" and args:
            out.nav(args[0])
            self.app.flash(args[0].upper())


# ====================================================================== janela
class App:
    def __init__(self):
        self.root = tk.Tk()
        self.root.title("AirTouch PC")
        self.root.configure(bg=BG)
        self.root.resizable(False, False)
        self.sw, self.sh = self.root.winfo_screenwidth(), self.root.winfo_screenheight()
        self.events = queue.Queue()
        self.worker = None
        self.paused = False
        self.preview = None
        self.preview_lock = threading.Lock()
        self.hud_state = Hud()
        self.flash_text, self.flash_until = None, 0

        from pc_output import PcOutput
        self.output = PcOutput(self.sw, self.sh)
        self.cfg = Config(screen_hw=self.sh / self.sw, tremor=True, pinch_mode=False, height=0.6, push_mode=True)
        self.engine = Engine(self.output, self.cfg, self.on_hud)

        self._build()
        self._build_overlays()
        self._build_dock()
        # visual sci-fi: teclado holográfico, menu em roda e mão holográfica (Windows)
        self.keyboard = VirtualKeyboard(self.root, self.sw, self.sh, self.output.type_key)
        self.menu_panel = MenuPanel(self.root, self.sw, self.sh)
        self.holo = HoloOverlay(self.root, self.sw, self.sh)
        self.output.key_at = self.keyboard.key_at
        self.output.on_key = self.keyboard.press
        self.output.on_menu = lambda cmd: self.events.put(("menu_cmd", cmd))
        self.output.on_menu_shown = lambda opened: self.events.put(("menu_shown", opened))
        self._hotkey()
        self.root.protocol("WM_DELETE_WINDOW", self.quit)
        self.root.after(30, self.tick)

    # ------------------------------------------------------------ interface
    def _build(self):
        st = ttk.Style()
        try:
            st.theme_use("clam")
        except tk.TclError:
            pass
        st.configure("TFrame", background=BG)
        st.configure("Card.TFrame", background=CARD)
        st.configure("TLabel", background=CARD, foreground="white", font=("Segoe UI", 10))
        st.configure("Title.TLabel", background=BG, foreground=CYAN, font=("Segoe UI", 20, "bold"))
        st.configure("Sub.TLabel", background=BG, foreground=DIM)
        st.configure("Head.TLabel", background=CARD, foreground=CYAN, font=("Segoe UI", 11, "bold"))
        st.configure("Status.TLabel", background=BG, foreground=LIME, font=("Segoe UI", 10, "bold"))
        st.configure("TRadiobutton", background=CARD, foreground="white")
        st.configure("TCheckbutton", background=CARD, foreground="white")
        st.map("TRadiobutton", background=[("active", CARD)])
        st.map("TCheckbutton", background=[("active", CARD)])
        st.configure("Big.TButton", font=("Segoe UI", 11, "bold"), padding=8)

        root = ttk.Frame(self.root, padding=16)
        root.pack(fill="both")
        ttk.Label(root, text="AIRTOUCH PC", style="Title.TLabel").pack(anchor="w")
        ttk.Label(root, text="Controle o computador com o dedo indicador", style="Sub.TLabel").pack(anchor="w", pady=(0, 10))

        card = ttk.Frame(root, style="Card.TFrame", padding=12)
        card.pack(fill="x", pady=4)
        ttk.Label(card, text="Ajustes", style="Head.TLabel").pack(anchor="w")
        ttk.Label(card, text="Alcance (maior = mexe menos a mão)").pack(anchor="w", pady=(4, 0))
        self.reach = tk.DoubleVar(value=1.0)
        ttk.Scale(card, from_=0.6, to=2.0, variable=self.reach, command=lambda _: self._apply()).pack(fill="x")
        ttk.Label(card, text="Altura da mão (para a direita = mais baixa, bom sentado)").pack(anchor="w")
        self.height = tk.DoubleVar(value=0.6)
        ttk.Scale(card, from_=0.0, to=1.0, variable=self.height, command=lambda _: self._apply()).pack(fill="x")
        self.tremor = tk.BooleanVar(value=True)
        ttk.Checkbutton(card, text="Estabilizar tremor (tremor essencial)", variable=self.tremor,
                        command=self._apply).pack(anchor="w", pady=(6, 0))
        ttk.Label(card, text="Como clicar").pack(anchor="w", pady=(6, 0))
        self.touch = tk.StringVar(value="push")
        for val, txt in (("push", "✋ Aproximar a mão da câmera (afastar solta)"),
                         ("pinch", "🤏 Pinça (polegar na ponta do indicador)"),
                         ("bend", "☝️ Dobrar o dedo indicador")):
            ttk.Radiobutton(card, text=txt, value=val, variable=self.touch, command=self._apply).pack(anchor="w")
        row = ttk.Frame(card, style="Card.TFrame")
        row.pack(anchor="w", pady=(8, 0))
        ttk.Label(row, text="Webcam número: ").pack(side="left")
        self.cam_index = tk.IntVar(value=0)
        ttk.Spinbox(row, from_=0, to=5, width=4, textvariable=self.cam_index).pack(side="left")

        btns = ttk.Frame(root)
        btns.pack(fill="x", pady=8)
        self.btn_cam = ttk.Button(btns, text="Ligar com a webcam", style="Big.TButton", command=self.start_camera)
        self.btn_cam.pack(fill="x", pady=2)
        self.btn_phone = ttk.Button(btns, text="Usar o celular como câmera", style="Big.TButton", command=self.start_phone)
        self.btn_phone.pack(fill="x", pady=2)
        row2 = ttk.Frame(btns)
        row2.pack(fill="x", pady=2)
        self.btn_pause = ttk.Button(row2, text="Pausar (Ctrl+Alt+P)", command=self.toggle_pause, state="disabled")
        self.btn_pause.pack(side="left", expand=True, fill="x", padx=(0, 2))
        self.btn_stop = ttk.Button(row2, text="Desligar", command=self.stop, state="disabled")
        self.btn_stop.pack(side="left", expand=True, fill="x", padx=(2, 0))

        self.status = ttk.Label(root, text="Escolha como quer controlar e ligue.", style="Status.TLabel", wraplength=360)
        self.status.pack(anchor="w", pady=(4, 6))
        self.pair = tk.Label(root, text="", bg=BG, fg="white", font=("Segoe UI", 13, "bold"), justify="left")
        self.pair.pack(anchor="w")
        self.preview_label = tk.Label(root, bg=BG)
        self.preview_label.pack(pady=4)

        help_ = ttk.Frame(root, style="Card.TFrame", padding=12)
        help_.pack(fill="x", pady=4)
        ttk.Label(help_, text="Gestos", style="Head.TLabel").pack(anchor="w")
        ttk.Label(help_, justify="left", wraplength=360, text=(
            "É como uma tela de toque no ar:\n"
            "☝️ APONTE COM O INDICADOR = o mouse fica na ponta do dedo\n"
            "✋ APROXIMAR a mão da câmera rapidinho = clique (afastar = soltar)\n"
            "    (aproximar e segurar = clique direito · aproximar e mover = arrastar)\n"
            "⚡ Dedo RÁPIDO para cima/baixo = rolar a página\n"
            "🤟🤟 UM \"L\" EM CADA MÃO, parado = menu de comandos (navegador, YouTube, print, volume…)\n"
            "🙌 DUAS MÃOS: clique com as duas e afaste/junte = zoom\n"
            "⌨ Botão ⌨ na direita (ou no menu) = teclado holográfico\n"
            "BORDAS (clique na borda e deslize): de baixo = área de trabalho,\n"
            "    embaixo de lado = trocar janela, da esquerda = voltar, de cima = notificações"
        )).pack(anchor="w")

    def _build_overlays(self):
        # balãozinho perto do mouse (mostra "CLIQUE", progresso etc.)
        self.tip = tk.Toplevel(self.root)
        self.tip.overrideredirect(True)
        self.tip.attributes("-topmost", True)
        self.tip.configure(bg=BG)
        self.tip_label = tk.Label(self.tip, text="", bg=BG, fg="white", font=("Segoe UI", 10, "bold"), padx=8, pady=2)
        self.tip_label.pack()
        self.tip_bar = tk.Canvas(self.tip, width=120, height=5, bg=BG, highlightthickness=0)
        self.tip_bar.pack(fill="x")
        self.tip.withdraw()
        self.tip_shown = False


    def _build_dock(self):
        # barra lateral com botões (os mesmos que o app do celular usa quando controla o PC)
        self.dock_items = pc_dock()
        first, last = self.dock_items[0], self.dock_items[-1]
        x0, y0 = int(first.x0 * self.sw), int(first.y0 * self.sh)
        w, h = int((last.x1 - first.x0) * self.sw), int((last.y1 - first.y0) * self.sh)
        self.dock = tk.Toplevel(self.root)
        self.dock.overrideredirect(True)
        self.dock.attributes("-topmost", True)
        try:
            self.dock.attributes("-alpha", 0.85)
        except tk.TclError:
            pass
        self.dock.geometry(f"{w}x{h}+{x0}+{y0}")
        self.dock.configure(bg=BG)
        self.dock_labels = []
        for it in self.dock_items:
            lab = tk.Label(self.dock, text=it.icon, bg=CARD, fg="white", font=("Segoe UI", 16, "bold"))
            lab.place(x=2, y=int((it.y0 - first.y0) * self.sh) + 2, width=w - 4, height=int((it.y1 - it.y0) * self.sh) - 4)
            lab.bind("<Button-1>", lambda _e, a=it.action: self._dock_action(a))
            self.dock_labels.append(lab)
        self.dock.withdraw()
        self.dock_shown = False

    def _dock_action(self, action):
        if action == "keyboard":
            self.keyboard.show(not self.keyboard.visible)
        elif action in ("scroll_up", "scroll_down"):
            self.output.scroll_step(-1 if action == "scroll_up" else 1)
        else:
            self.output.nav(action)

    def _hotkey(self):
        try:
            from pynput import keyboard
            self.hk = keyboard.GlobalHotKeys({"<ctrl>+<alt>+p": lambda: self.events.put(("pause", None))})
            self.hk.daemon = True
            self.hk.start()
        except Exception:
            self.hk = None

    def _apply(self):
        self.cfg.reach = float(self.reach.get())
        self.cfg.height = float(self.height.get())
        self.cfg.pinch_mode = self.touch.get() == "pinch"
        self.cfg.push_mode = self.touch.get() == "push"
        self.cfg.tremor = bool(self.tremor.get())

    # ------------------------------------------------------------ ações
    def _running(self, on):
        self.btn_cam.configure(state="disabled" if on else "normal")
        self.btn_phone.configure(state="disabled" if on else "normal")
        self.btn_pause.configure(state="normal" if on else "disabled")
        self.btn_stop.configure(state="normal" if on else "disabled")

    def start_camera(self):
        self._apply()
        self.paused = self.engine.paused = False
        self.worker = CameraWorker(self, int(self.cam_index.get()))
        self.worker.start()
        self.pair.configure(text="")
        self.status.configure(text="Ligando a webcam...")
        self._running(True)

    def start_phone(self):
        # o código fica salvo: não precisa digitar de novo no celular toda vez
        code_file = os.path.join(MODEL_DIR, "codigo.txt")
        try:
            code = open(code_file).read().strip()
        except OSError:
            code = ""
        if len(code) != 4 or not code.isdigit():
            code = f"{random.randint(0, 9999):04d}"
            try:
                os.makedirs(MODEL_DIR, exist_ok=True)
                open(code_file, "w").write(code)
            except OSError:
                pass
        self.paused = False
        self.worker = PhoneReceiver(self, code)
        self.worker.start()
        self.pair.configure(text=f"No app do celular, use:\n   Endereço: {local_ip()}\n   Código: {code}")
        self.status.configure(text="Esperando o celular... (escolha \"Um computador\" no app e toque em LIGAR)")
        self._running(True)

    def stop(self):
        if self.worker:
            self.worker.stop_flag.set()
        self.engine.shutdown()
        self.output.release_all()
        self.keyboard.show(False)
        self.menu_panel.show(None)

    def toggle_pause(self):
        if not self.worker:
            return
        self.paused = not self.paused
        self.engine.paused = self.paused
        self.output.release_all()
        self.btn_pause.configure(text="Continuar (Ctrl+Alt+P)" if self.paused else "Pausar (Ctrl+Alt+P)")
        self.status.configure(text="⏸ Pausado" if self.paused else "Continuando")

    def flash(self, text):
        self.flash_text, self.flash_until = text, time.monotonic() + 0.7

    def on_hud(self, h):
        self.hud_state = h

    def set_preview(self, rgb):
        with self.preview_lock:
            self.preview = rgb

    def quit(self):
        self.stop()
        self.root.after(200, self.root.destroy)

    # ------------------------------------------------------------ loop da tela
    def tick(self):
        try:
            while True:
                kind, val = self.events.get_nowait()
                if kind == "status":
                    self.status.configure(text=val)
                elif kind == "error":
                    messagebox.showerror("AirTouch PC", val)
                elif kind == "stopped":
                    self.worker = None
                    self._running(False)
                    self.status.configure(text="Desligado.")
                    self.pair.configure(text="")
                elif kind == "pause":
                    self.toggle_pause()
                elif kind == "menu_cmd" and val == "keyboard":
                    self.keyboard.show(not self.keyboard.visible)
                elif kind == "menu_shown":
                    if val:
                        # webcam: o menu do cérebro; celular: o mesmo desenho que o app usa (tela 16:9)
                        slots = self.engine.menu if isinstance(self.worker, CameraWorker) else layout_menu(pc_menu(), 9 / 16)
                        self.menu_panel.show(slots)
                    else:
                        self.menu_panel.show(None)
        except queue.Empty:
            pass

        with self.preview_lock:
            img, self.preview = self.preview, None
        if img is not None:
            self._show_preview(img)

        self._draw_overlays()
        self.root.after(30, self.tick)

    def _show_preview(self, rgb):
        try:
            from PIL import Image, ImageTk
            photo = ImageTk.PhotoImage(Image.fromarray(rgb))
            self.preview_label.configure(image=photo)
            self.preview_label.image = photo
        except Exception:
            pass

    def _draw_overlays(self):
        h = self.hud_state
        try:
            pmx, pmy = self.output.mouse.position
        except Exception:
            pmx, pmy = -1, -1
        self.keyboard.tick(pmx / self.sw, pmy / self.sh)
        self.menu_panel.tick(pmx / self.sw, pmy / self.sh)
        self.holo.draw(h, self.engine.box(), bool(self.worker) and isinstance(self.worker, CameraWorker) and not self.paused)
        # barra lateral: aparece enquanto está ligado; acende o botão embaixo do mouse
        if self.worker and not self.dock_shown:
            self.dock.deiconify(); self.dock_shown = True
        elif not self.worker and self.dock_shown:
            self.dock.withdraw(); self.dock_shown = False
        if self.dock_shown:
            try:
                mx, my = self.output.mouse.position
            except Exception:
                mx, my = -1, -1
            nx, ny = mx / self.sw, my / self.sh
            for it, lab in zip(self.dock_items, self.dock_labels):
                hot = it.contains(nx, ny)
                lab.configure(bg=CYAN if hot else CARD, fg=BG if hot else "white")
            self.dock.lift()
        # balão perto do mouse
        label = h.label or (EDGE_HINTS.get(h.edge) if getattr(h, "edge", None) else None)
        if self.flash_text and time.monotonic() < self.flash_until:
            label = self.flash_text
        if self.paused:
            label = "⏸ PAUSADO"
        show = self.worker is not None and (label or h.progress > 0)
        if show:
            try:
                mx, my = self.output.mouse.position
            except Exception:
                mx, my = self.sw // 2, self.sh // 2
            self.tip_label.configure(text=label or "", fg=CYAN)
            self.tip_bar.delete("all")
            if h.progress > 0:
                self.tip_bar.create_rectangle(0, 0, 120 * h.progress, 5, fill=LIME, outline="")
            tx = int(min(mx + 28, self.sw - 140))
            ty = int(my + 28 if my < self.sh - 80 else my - 60)
            self.tip.geometry(f"+{tx}+{ty}")
            if not self.tip_shown:
                self.tip.deiconify(); self.tip_shown = True
            self.tip.lift()
        elif self.tip_shown:
            self.tip.withdraw(); self.tip_shown = False

    def run(self):
        self.root.mainloop()


def main():
    try:
        App().run()
    except Exception:
        # no .exe não tem janela preta: mostra o erro numa caixa e guarda num arquivo
        import traceback
        text = traceback.format_exc()
        try:
            os.makedirs(MODEL_DIR, exist_ok=True)
            with open(os.path.join(MODEL_DIR, "erro.txt"), "w", encoding="utf-8") as fh:
                fh.write(text)
        except OSError:
            pass
        try:
            r = tk.Tk(); r.withdraw()
            messagebox.showerror("AirTouch PC", "O AirTouch fechou por um erro.\n\n" + text[-1500:] +
                                 f"\n\n(salvo em {os.path.join(MODEL_DIR, 'erro.txt')})")
        except Exception:
            print(text)
        sys.exit(1)


def selftest(out_file):
    """Usado na montagem do AirTouch.exe: confere se a IA e o controle do mouse funcionam empacotados."""
    lines = []
    try:
        import numpy as np
        import mediapipe as mp
        from mediapipe.tasks.python import BaseOptions, vision
        path = model_path("hand")
        lines.append(f"modelo: {path}")
        lm = vision.HandLandmarker.create_from_options(vision.HandLandmarkerOptions(
            base_options=BaseOptions(model_asset_path=path), running_mode=vision.RunningMode.IMAGE, num_hands=2))
        res = lm.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=np.zeros((480, 640, 3), np.uint8)))
        lines.append(f"ia ok: {len(res.hand_landmarks)} maos numa imagem vazia")
        lm.close()
        import cv2
        lines.append(f"opencv ok: {cv2.__version__}")
        from pc_output import PcOutput
        out = PcOutput(1920, 1080)
        lines.append(f"mouse ok: {out.mouse.position}")
        from engine import Config, Engine
        Engine(out, Config())
        lines.append("SELFTEST OK")
        code = 0
    except Exception:
        import traceback
        lines.append(traceback.format_exc())
        code = 1
    with open(out_file, "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines))
    sys.exit(code)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--selftest":
        selftest(sys.argv[2])
    main()
