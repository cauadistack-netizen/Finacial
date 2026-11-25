"""
AirTouch PC
Controle o computador inteiro com as mãos e os olhos, usando:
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

from engine import BOTH, EYES, HAND, Config, Engine, Hud  # noqa: E402

PORT = 47777
BEACON_PORT = 47778
MODEL_DIR = os.path.join(os.path.expanduser("~"), ".airtouch")
MODELS = {
    "hand": ("https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task",
             "hand_landmarker.task"),
    "face": ("https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task",
             "face_landmarker.task"),
}
HAND_LINKS = [(0, 1), (1, 2), (2, 3), (3, 4), (0, 5), (5, 6), (6, 7), (7, 8), (5, 9), (9, 10), (10, 11), (11, 12),
              (9, 13), (13, 14), (14, 15), (15, 16), (13, 17), (17, 18), (18, 19), (19, 20), (0, 17)]

BG, CARD, CYAN, MAGENTA, LIME, DIM = "#05070D", "#0B1220", "#00E5FF", "#FF2BD6", "#9DFF5B", "#8FA3B8"


def model_path(kind, progress=None):
    url, name = MODELS[kind]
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
    def __init__(self, app, mode, cam_index):
        super().__init__(daemon=True)
        self.app, self.mode, self.cam_index = app, mode, cam_index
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
            self.app.events.put(("status", f"Baixando inteligência ({'mão' if kind == 'hand' else 'rosto'}): {pct}%"))

        hand = face = None
        if self.mode != EYES:
            hand = vision.HandLandmarker.create_from_options(vision.HandLandmarkerOptions(
                base_options=BaseOptions(model_asset_path=model_path("hand", prog)),
                running_mode=vision.RunningMode.VIDEO, num_hands=1,
                min_hand_detection_confidence=0.6, min_tracking_confidence=0.5))
        if self.mode != HAND:
            face = vision.FaceLandmarker.create_from_options(vision.FaceLandmarkerOptions(
                base_options=BaseOptions(model_asset_path=model_path("face", prog)),
                running_mode=vision.RunningMode.VIDEO, num_faces=1, output_face_blendshapes=True))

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
                pts = None
                if hand:
                    res = hand.detect_for_video(image, ts)
                    if res.hand_landmarks:
                        pts = [(lm.x, lm.y) for lm in res.hand_landmarks[0]]
                    engine.on_hand(pts, w / h, now)
                if face and (hand is None or frame_no % 2 == 0):
                    res = face.detect_for_video(image, ts)
                    if res.face_landmarks:
                        fp = [(lm.x, lm.y) for lm in res.face_landmarks[0]]
                        bl = br = 0.0
                        if res.face_blendshapes:
                            for c in res.face_blendshapes[0]:
                                if c.category_name == "eyeBlinkLeft":
                                    bl = c.score
                                elif c.category_name == "eyeBlinkRight":
                                    br = c.score
                        engine.on_face(fp, bl, br, now)
                    else:
                        engine.on_face(None, 0, 0, now)

                # prévia pequena com o esqueleto da mão
                small = cv2.resize(frame, (320, 240))
                if pts:
                    for a, b in HAND_LINKS:
                        cv2.line(small, (int(pts[a][0] * 320), int(pts[a][1] * 240)),
                                 (int(pts[b][0] * 320), int(pts[b][1] * 240)), (255, 229, 0), 2)
                    for x, y in pts:
                        cv2.circle(small, (int(x * 320), int(y * 240)), 3, (214, 43, 255), -1)
                self.app.set_preview(cv2.cvtColor(small, cv2.COLOR_BGR2RGB))
        finally:
            cap.release()
            if hand:
                hand.close()
            if face:
                face.close()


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
        elif cmd == "cal" and xy:
            self.app.on_hud(Hud(True, xy[0], xy[1], 2, 0.0, None, "", True, (xy[0], xy[1])))
        elif cmd == "calend":
            self.app.on_hud(Hud())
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
        self.cfg = Config(screen_hw=self.sh / self.sw)
        self.engine = Engine(self.output, self.cfg, self.on_hud)

        self._build()
        self._build_overlays()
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
        ttk.Label(root, text="Controle o computador com as mãos e os olhos", style="Sub.TLabel").pack(anchor="w", pady=(0, 10))

        card = ttk.Frame(root, style="Card.TFrame", padding=12)
        card.pack(fill="x", pady=4)
        ttk.Label(card, text="Como quer controlar?", style="Head.TLabel").pack(anchor="w")
        self.mode = tk.StringVar(value=HAND)
        for text, val in (("Só as mãos", HAND), ("Só os olhos", EYES), ("Mãos e olhos juntos (olhos levam o cursor, mão faz as ações)", BOTH)):
            ttk.Radiobutton(card, text=text, value=val, variable=self.mode).pack(anchor="w")
        self.dwell = tk.BooleanVar(value=False)
        ttk.Checkbutton(card, text="Só olhos: clicar olhando parado (em vez de piscar)", variable=self.dwell,
                        command=self._apply).pack(anchor="w", pady=(6, 0))
        self.edge = tk.BooleanVar(value=False)
        ttk.Checkbutton(card, text="Só olhos: rolar olhando para o topo ou o fim da tela", variable=self.edge,
                        command=self._apply).pack(anchor="w")
        ttk.Label(card, text="Alcance da mão (maior = mexe menos a mão)").pack(anchor="w", pady=(8, 0))
        self.hand_gain = tk.DoubleVar(value=1.0)
        ttk.Scale(card, from_=0.6, to=2.0, variable=self.hand_gain, command=lambda _: self._apply()).pack(fill="x")
        ttk.Label(card, text="Força do movimento dos olhos").pack(anchor="w", pady=(6, 0))
        self.eye_gain = tk.DoubleVar(value=1.0)
        ttk.Scale(card, from_=0.5, to=2.0, variable=self.eye_gain, command=lambda _: self._apply()).pack(fill="x")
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
        self.btn_cal = ttk.Button(row2, text="Recalibrar olhos", command=self.engine.recalibrate, state="disabled")
        self.btn_cal.pack(side="left", expand=True, fill="x", padx=2)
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
            "Cada gesto faz uma coisa só.\n"
            "MÃO: mexer = mouse (como um mouse de verdade)\n"
            "• Polegar + indicador, juntar e soltar: clique\n"
            "• Juntar e segurar parado: clique direito\n"
            "• Juntar e mover: arrastar\n"
            "• Polegar + dedo do meio e subir/descer: rolagem automática\n"
            "• Punho parado: voltar · V parado: área de trabalho\n"
            "• Três dedos parado: janelas · Chifrinho: notificações\n"
            "OLHOS: aponte o rosto e olhe a bolinha na calibração.\n"
            "• Só olhos: fechar ½ s = clique; fechar mais de 1,3 s = voltar\n"
            "• Mãos e olhos: olhos levam o mouse, a mão ajusta e clica"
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

        # tela cheia da calibração dos olhos
        self.cal = tk.Toplevel(self.root)
        self.cal.withdraw()
        self.cal.overrideredirect(True)
        self.cal.attributes("-topmost", True)
        self.cal.geometry(f"{self.sw}x{self.sh}+0+0")
        self.cal_canvas = tk.Canvas(self.cal, bg="#000A14", highlightthickness=0)
        self.cal_canvas.pack(fill="both", expand=True)
        self.cal_shown = False

    def _hotkey(self):
        try:
            from pynput import keyboard
            self.hk = keyboard.GlobalHotKeys({"<ctrl>+<alt>+p": lambda: self.events.put(("pause", None))})
            self.hk.daemon = True
            self.hk.start()
        except Exception:
            self.hk = None

    def _apply(self):
        self.cfg.hand_gain = float(self.hand_gain.get())
        self.cfg.eye_gain = float(self.eye_gain.get())
        self.cfg.dwell = bool(self.dwell.get())
        self.cfg.edge_scroll = bool(self.edge.get())

    # ------------------------------------------------------------ ações
    def _running(self, on):
        self.btn_cam.configure(state="disabled" if on else "normal")
        self.btn_phone.configure(state="disabled" if on else "normal")
        self.btn_pause.configure(state="normal" if on else "disabled")
        self.btn_stop.configure(state="normal" if on else "disabled")
        self.btn_cal.configure(state="normal" if on and self.cfg.mode != HAND and isinstance(self.worker, CameraWorker) else "disabled")

    def start_camera(self):
        self._apply()
        self.cfg.mode = self.mode.get()
        self.paused = self.engine.paused = False
        self.engine.recalibrate()
        self.worker = CameraWorker(self, self.cfg.mode, int(self.cam_index.get()))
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
        # calibração
        if h.calibrating and self.worker and not self.cal_shown:
            self.cal.deiconify(); self.cal.lift(); self.cal_shown = True
        elif not h.calibrating and self.cal_shown:
            self.cal.withdraw(); self.cal_shown = False
        if self.cal_shown:
            c = self.cal_canvas
            c.delete("all")
            x, y = h.cal[0] * self.sw, h.cal[1] * self.sh
            pulse = 6 * (0.5 + 0.5 * __import__("math").sin(time.monotonic() * 5))
            for k in range(3):
                r = 22 + k * 14 + pulse
                c.create_oval(x - r, y - r, x + r, y + r, outline=MAGENTA, width=2)
            c.create_oval(x - 6, y - 6, x + 6, y + 6, fill="white", outline="")
            c.create_text(self.sw / 2, self.sh / 2 + 120, text="OLHE PARA A BOLINHA", fill="white",
                          font=("Segoe UI", 22, "bold"))
            c.create_text(self.sw / 2, self.sh / 2 + 155, text="aponte o rosto e olhe para ela", fill=DIM,
                          font=("Segoe UI", 13))
            bw = 300
            c.create_rectangle(self.sw / 2 - bw / 2, self.sh / 2 + 180, self.sw / 2 + bw / 2, self.sh / 2 + 186, fill="#223", outline="")
            c.create_rectangle(self.sw / 2 - bw / 2, self.sh / 2 + 180, self.sw / 2 - bw / 2 + bw * min(h.progress, 1),
                               self.sh / 2 + 186, fill=MAGENTA, outline="")

        # balão perto do mouse
        label = h.label
        if self.flash_text and time.monotonic() < self.flash_until:
            label = self.flash_text
        if self.paused:
            label = "⏸ PAUSADO"
        show = self.worker is not None and not h.calibrating and (label or h.progress > 0)
        if show:
            try:
                mx, my = self.output.mouse.position
            except Exception:
                mx, my = self.sw // 2, self.sh // 2
            self.tip_label.configure(text=label or "", fg=MAGENTA if h.source == 2 else CYAN)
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


if __name__ == "__main__":
    if sys.version_info < (3, 9):
        print("Precisa do Python 3.9 ou mais novo.")
        sys.exit(1)
    App().run()
