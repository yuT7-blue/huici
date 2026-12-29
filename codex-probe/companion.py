"""Small Windows companion for Codex Desktop with HiDPI, System Tray, and encrypted Android relay."""

import argparse
import ctypes
import json
import os
import subprocess
import sys
import threading
import time
import tkinter as tk
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path
from tkinter import filedialog, messagebox

_SCRIPT_DIR = Path(__file__).resolve().parent
if str(_SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(_SCRIPT_DIR))

from mobile_relay import MobileRelay, local_address  # noqa: E402

try:
    from icon_gen import create_huici_icon  # noqa: E402
except ImportError:
    create_huici_icon = None


COLORS = {
    "paper": "#F7FAF7",
    "surface": "#FFFFFF",
    "card": "#E8F0E9",
    "text": "#172822",
    "muted": "#43584D",
    "accent": "#25543F",
    "line": "#74877A",
    "error": "#8C362B",
    "error_surface": "#FAEAE5",
}

DEFAULT_DELAY_SECONDS = 3.0


def _enable_windows_dpi_awareness():
    """Enable Per-Monitor HiDPI v2 awareness before Tk starts so text is crisp on 125%/150%/200% screens."""
    if sys.platform != "win32":
        return 96, 1.0
    try:
        user32 = ctypes.windll.user32
        if hasattr(user32, "SetProcessDpiAwarenessContext"):
            user32.SetProcessDpiAwarenessContext(ctypes.c_void_p(-4))
        else:
            ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(1)
        except Exception:
            try:
                ctypes.windll.user32.SetProcessDPIAware()
            except Exception:
                pass
    try:
        dpi = int(ctypes.windll.user32.GetDpiForSystem())
        if dpi >= 96:
            return dpi, dpi / 96.0
    except Exception:
        pass
    return 96, 1.0


def _tint_windows_titlebar(window, bgr_color=0x00F7FAF7):
    """Tint Windows 11 caption bar to match the sage-paper surface (#F7FAF7)."""
    if sys.platform != "win32":
        return
    try:
        window.update_idletasks()
        hwnd = ctypes.windll.user32.GetParent(window.winfo_id()) or window.winfo_id()
        color = ctypes.c_int(bgr_color)
        ctypes.windll.dwmapi.DwmSetWindowAttribute(hwnd, 35, ctypes.byref(color), ctypes.sizeof(color))
    except Exception:
        pass


def _show_window_no_activate(window):
    window.deiconify()
    if sys.platform == "win32":
        try:
            hwnd = ctypes.windll.user32.GetParent(window.winfo_id()) or window.winfo_id()
            ctypes.windll.user32.ShowWindow(hwnd, 4)  # SW_SHOWNOACTIVATE
        except Exception:
            pass


def _is_codex_desktop_file(path):
    try:
        with path.open("r", encoding="utf-8", errors="ignore") as handle:
            for _ in range(16):
                line = handle.readline()
                if not line:
                    break
                try:
                    row = json.loads(line)
                except ValueError:
                    continue
                if row.get("type") == "session_meta":
                    return (row.get("payload") or {}).get("originator") == "Codex Desktop"
    except OSError:
        return False
    return False


def find_latest_desktop_session(root_dir=None):
    base = Path(root_dir) if root_dir is not None else Path.home() / ".codex" / "sessions"
    if not base.exists():
        return None
    candidates = []
    for path in base.rglob("*.jsonl"):
        try:
            candidates.append((path.stat().st_mtime, path))
        except OSError:
            continue
    candidates.sort(key=lambda item: item[0], reverse=True)
    for _, path in candidates[:12]:
        if _is_codex_desktop_file(path):
            return path
    return None


def _parse_iso_ts(value):
    if not isinstance(value, str) or not value:
        return None
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
    except ValueError:
        return None


def read_turn(filename):
    reader = Path(__file__).with_name("desktop-turn.mjs")
    result = subprocess.run(["node", str(reader), str(filename), "--task", "--hooks"],
                            capture_output=True, encoding="utf-8", check=True, timeout=10,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return json.loads(result.stdout)["latest"]


class WindowsTray:
    """Zero-dependency Windows system tray icon using pywin32 (win32gui)."""

    WM_TRAY = 0x0400 + 20

    def __init__(self, icon_path, *, on_toggle_window, on_open_pairing, on_pick_session,
                 on_toggle_auto_follow, on_toggle_auto_hide, on_quit, get_flags):
        self.icon_path = icon_path
        self.on_toggle_window = on_toggle_window
        self.on_open_pairing = on_open_pairing
        self.on_pick_session = on_pick_session
        self.on_toggle_auto_follow = on_toggle_auto_follow
        self.on_toggle_auto_hide = on_toggle_auto_hide
        self.on_quit = on_quit
        self.get_flags = get_flags
        self._hwnd = None
        self._hicon = None
        self._ready = threading.Event()
        self.available = False

    def start(self):
        if sys.platform != "win32":
            return False
        try:
            import win32api  # noqa: F401
            import win32con  # noqa: F401
            import win32gui  # noqa: F401
        except ImportError:
            return False
        threading.Thread(target=self._run, daemon=True).start()
        self._ready.wait(timeout=3.0)
        return self.available

    def _run(self):
        import win32api
        import win32con
        import win32gui

        class_name = f"HuiciTray_{os.getpid()}_{int(time.time() * 1000)}"

        def wnd_proc(hwnd, msg, wparam, lparam):
            if msg == self.WM_TRAY:
                if lparam == win32con.WM_LBUTTONUP:
                    self.on_toggle_window()
                elif lparam == win32con.WM_RBUTTONUP:
                    self._show_menu(hwnd)
                return 0
            if msg == win32con.WM_COMMAND:
                cmd = win32api.LOWORD(wparam)
                if cmd == 1001:
                    self.on_toggle_window()
                elif cmd == 1002:
                    self.on_open_pairing()
                elif cmd == 1003:
                    self.on_toggle_auto_follow()
                elif cmd == 1004:
                    self.on_pick_session()
                elif cmd == 1005:
                    self.on_toggle_auto_hide()
                elif cmd == 1099:
                    self.on_quit()
                return 0
            if msg == win32con.WM_DESTROY:
                try:
                    win32gui.Shell_NotifyIcon(win32gui.NIM_DELETE, (hwnd, 0))
                except Exception:
                    pass
                win32gui.PostQuitMessage(0)
                return 0
            return win32gui.DefWindowProc(hwnd, msg, wparam, lparam)

        wc = win32gui.WNDCLASS()
        wc.hInstance = win32api.GetModuleHandle(None)
        wc.lpszClassName = class_name
        wc.lpfnWndProc = wnd_proc
        try:
            atom = win32gui.RegisterClass(wc)
            hwnd = win32gui.CreateWindow(atom, class_name, 0, 0, 0, 0, 0, 0, 0, wc.hInstance, None)
            self._hwnd = hwnd
            if self.icon_path and self.icon_path.exists():
                self._hicon = win32gui.LoadImage(
                    wc.hInstance, str(self.icon_path), win32con.IMAGE_ICON, 0, 0,
                    win32con.LR_LOADFROMFILE | win32con.LR_DEFAULTSIZE,
                )
            else:
                self._hicon = win32gui.LoadIcon(0, win32con.IDI_APPLICATION)
            flags = win32gui.NIF_ICON | win32gui.NIF_MESSAGE | win32gui.NIF_TIP
            win32gui.Shell_NotifyIcon(win32gui.NIM_ADD, (hwnd, 0, flags, self.WM_TRAY, self._hicon, "回此 · Codex"))
            self.available = True
        except Exception:
            self.available = False
        finally:
            self._ready.set()

        if self.available:
            win32gui.PumpMessages()

    def _show_menu(self, hwnd):
        import win32con
        import win32gui

        flags = self.get_flags()
        menu = win32gui.CreatePopupMenu()
        win32gui.AppendMenu(menu, win32con.MF_STRING, 1001, "隐藏窗口" if flags.get("visible") else "显示窗口")
        win32gui.AppendMenu(menu, win32con.MF_STRING, 1002, "安卓联动…")
        win32gui.AppendMenu(menu, win32con.MF_SEPARATOR, 0, "")
        win32gui.AppendMenu(
            menu, win32con.MF_STRING | (win32con.MF_CHECKED if flags.get("auto_follow") else 0),
            1003, "自动跟随活跃会话",
        )
        win32gui.AppendMenu(menu, win32con.MF_STRING, 1004, "切换 / 锁定会话…")
        win32gui.AppendMenu(
            menu, win32con.MF_STRING | (win32con.MF_CHECKED if flags.get("auto_hide") else 0),
            1005, "仅在等待时自动浮出",
        )
        win32gui.AppendMenu(menu, win32con.MF_SEPARATOR, 0, "")
        win32gui.AppendMenu(menu, win32con.MF_STRING, 1099, "退出回此")

        pos = win32gui.GetCursorPos()
        win32gui.SetForegroundWindow(hwnd)
        win32gui.TrackPopupMenu(menu, win32con.TPM_LEFTALIGN, pos[0], pos[1], 0, hwnd, None)
        win32gui.PostMessage(hwnd, win32con.WM_NULL, 0, 0)
        win32gui.DestroyMenu(menu)

    def set_tooltip(self, tip):
        if not self.available or not self._hwnd:
            return
        try:
            import win32gui
            win32gui.Shell_NotifyIcon(
                win32gui.NIM_MODIFY, (self._hwnd, 0, win32gui.NIF_TIP, self.WM_TRAY, self._hicon, tip[:120])
            )
        except Exception:
            pass

    def stop(self):
        if not self.available or not self._hwnd:
            return
        try:
            import win32con
            import win32gui
            win32gui.PostMessage(self._hwnd, win32con.WM_DESTROY, 0, 0)
        except Exception:
            pass


class Companion:
    def __init__(self, window, filename, *, scale=None, enable_tray=False, background=False,
                 auto_follow=False, auto_hide=True, delay_seconds=DEFAULT_DELAY_SECONDS):
        self.window = window
        self.filename = filename
        self.events = Path(__file__).with_name(".events")
        self.executor = ThreadPoolExecutor(max_workers=1)
        self.pending = None
        self.signature = None
        self.dismissed = None
        self.skipped_round = None
        self.manually_hidden_round = None
        self.turn = None
        self.checkpoints = ()
        self.snapshot = None
        self.relay = None
        self.pair_window = None
        self.tray = None
        self.auto_follow = auto_follow
        self.auto_hide = auto_hide
        self.delay_seconds = delay_seconds
        self.last_scan_mono = 0.0
        self.window_visible = not background
        self.manual_open = not background
        self.scale = scale if scale is not None else (window.winfo_fpixels("1i") / 96)
        self.priority = tk.StringVar(master=window)
        self.priority.trace_add("write", self.publish)

        icon_path = _SCRIPT_DIR / "huici.ico"
        if enable_tray and not icon_path.exists() and create_huici_icon is not None:
            try:
                create_huici_icon(icon_path)
            except Exception:
                pass

        window.title("回此 · Codex")
        window.attributes("-topmost", True)
        window.configure(bg=COLORS["paper"], padx=self.px(20), pady=self.px(16))
        window.resizable(False, False)
        if icon_path.exists():
            try:
                window.iconbitmap(str(icon_path))
            except Exception:
                pass
        window.protocol("WM_DELETE_WINDOW", self.on_window_close)

        header = tk.Frame(window, bg=COLORS["paper"])
        header.pack(fill="x")
        self.label(header, "回此", 18, bold=True).pack(side="left")
        controls = tk.Frame(header, bg=COLORS["paper"])
        controls.pack(side="right")
        self.follow_action = self.button(controls, "自动跟随" if self.auto_follow else "切换会话", self.pick_session)
        self.follow_action.pack(side="left", padx=(0, self.px(6)))
        self.pair_action = self.button(controls, "安卓联动…", self.open_pairing)
        self.pair_action.pack(side="left")

        self.status = self.label(window, "正在连接 Codex 会话…", 10, muted=True)
        self.status.pack(anchor="w", pady=(self.px(4), self.px(10)))
        self.task = self.label(window, "", 13, bold=True)
        self._task_packed = False
        self.preview = self.label(window, "", 10, muted=True)
        self.skip_button = self.button(window, "本轮不再分享", self.skip_round)

        self.card = tk.Frame(window, bg=COLORS["card"], padx=self.px(12), pady=self.px(10))
        self.label(self.card, "结果出来后，想先看哪一项？", 11, bold=True,
                   background=COLORS["card"]).pack(anchor="w")
        self.options = tk.Frame(self.card, bg=COLORS["card"])
        self.options.pack(fill="x", pady=(self.px(6), self.px(8)))
        self.button(self.card, "仅在电脑收起", self.dismiss).pack(anchor="w")

        window.update_idletasks()
        _tint_windows_titlebar(window)
        width = max(self.px(360), window.winfo_reqwidth())
        window.minsize(width, self.px(108))
        window.geometry(f"+{max(0, window.winfo_screenwidth() - width - self.px(24))}+{self.px(64)}")

        if enable_tray:
            tray = WindowsTray(
                icon_path,
                on_toggle_window=lambda: self.window.after(0, self.toggle_window_visibility),
                on_open_pairing=lambda: self.window.after(0, self.open_pairing),
                on_pick_session=lambda: self.window.after(0, self.pick_session),
                on_toggle_auto_follow=lambda: self.window.after(0, self.toggle_auto_follow),
                on_toggle_auto_hide=lambda: self.window.after(0, self.toggle_auto_hide),
                on_quit=lambda: self.window.after(0, self.close),
                get_flags=lambda: {
                    "visible": self.window_visible,
                    "auto_follow": self.auto_follow,
                    "auto_hide": self.auto_hide,
                },
            )
            if tray.start():
                self.tray = tray
                if background:
                    self.window.withdraw()
                    self.window_visible = False

        self.refresh()

    def px(self, size):
        return max(1, round(size * self.scale))

    def label(self, parent, text, size, *, bold=False, muted=False, wrap=316, background=None):
        return tk.Label(parent, text=text, font=("Microsoft YaHei UI", size, "bold" if bold else "normal"),
                        bg=background or COLORS["paper"], fg=COLORS["muted" if muted else "text"],
                        anchor="w", justify="left", wraplength=self.px(wrap))

    def button(self, parent, label, action, *, primary=False):
        background = COLORS["accent" if primary else "card"]
        foreground = COLORS["surface" if primary else "text"]
        return tk.Button(parent, text=label, command=action,
                         font=("Microsoft YaHei UI", 10, "bold" if primary else "normal"),
                         bg=background, fg=foreground, activebackground=background,
                         activeforeground=foreground, disabledforeground=COLORS["muted"],
                         relief="flat", bd=0, padx=self.px(10), pady=self.px(5),
                         highlightthickness=self.px(1), highlightcolor=COLORS["accent"],
                         highlightbackground=COLORS["paper"], takefocus=True, cursor="hand2")

    def toggle_auto_follow(self):
        self.auto_follow = not self.auto_follow
        self.follow_action.config(text="自动跟随" if self.auto_follow else "切换会话")
        if self.auto_follow:
            self.last_scan_mono = 0.0

    def toggle_auto_hide(self):
        self.auto_hide = not self.auto_hide

    def show_window(self, *, manual=False):
        if manual:
            self.manual_open = True
            self.window.deiconify()
            self.window.lift()
        else:
            _show_window_no_activate(self.window)
        self.window_visible = True

    def hide_to_tray(self, *, mark_round=True):
        self.manual_open = False
        if mark_round and self.turn:
            self.manually_hidden_round = self.turn
        if self.tray:
            self.window.withdraw()
            self.window_visible = False

    def toggle_window_visibility(self):
        if self.window_visible:
            self.hide_to_tray(mark_round=False)
        else:
            self.show_window(manual=True)

    def on_window_close(self):
        if self.tray:
            self.hide_to_tray(mark_round=True)
        else:
            self.close()

    def pick_session(self):
        self.show_window(manual=True)
        sessions = Path.home() / ".codex" / "sessions"
        selected = filedialog.askopenfilename(
            parent=self.window,
            title="回此 · 选择并锁定要跟随的 Codex 会话",
            initialdir=str(sessions if sessions.is_dir() else Path.home()),
            filetypes=[("Codex 会话 (*.jsonl)", "*.jsonl")],
        )
        if selected:
            self.auto_follow = False
            self.follow_action.config(text="切换会话")
            self.filename = Path(selected)
            self.signature = None
            self.snapshot = None
            self.window.title(f"回此 · {self.filename.stem[-12:]}")

    def _maybe_auto_follow(self):
        if not self.auto_follow:
            return
        now = time.monotonic()
        if now - self.last_scan_mono < 3.0:
            return
        self.last_scan_mono = now
        latest = find_latest_desktop_session()
        if latest is not None and latest != self.filename:
            self.filename = latest
            self.signature = None
            self.window.title(f"回此 · {latest.stem[-12:]}")

    def refresh(self):
        self._maybe_auto_follow()
        try:
            if self.pending and self.pending.done():
                snapshot = self.pending
                self.pending = None
                self.snapshot = snapshot.result()
                self.show(self.snapshot)
                self.publish()
            if self.filename is not None:
                stat = self.filename.stat()
                event_stamp = self.events.stat().st_mtime_ns if self.events.exists() else 0
                signature = stat.st_mtime_ns, stat.st_size, event_stamp
                if self.pending is None and signature != self.signature:
                    self.signature = signature
                    self.pending = self.executor.submit(read_turn, self.filename)
            else:
                self.show(None, "等待你在 Codex Desktop 开始会话…")
        except (OSError, ValueError, subprocess.SubprocessError):
            self.signature = None
            self.snapshot = None
            self.publish()
            self.show(None, "暂时读不到这个 Codex 会话")
        if self.pair_window is not None:
            self.update_pairing()
        self.window.after(250 if self.pending or self.relay else 1_000, self.refresh)

    def publish(self, *_args):
        turn = self.snapshot or {}
        running = turn.get("phase") == "running"
        share = running and turn.get("title") and turn.get("round") != self.skipped_round
        selected = self.priority.get()
        if selected not in (turn.get("checkpoints") or ()):
            selected = ""
        if self.relay:
            self.relay.publish(turn if share else None, selected=selected)
        if not running:
            self.preview.pack_forget()
            self.skip_button.pack_forget()
            return
        if share:
            text = "手机预览 · " + turn["title"] + ("\n" + selected if selected else "")
        else:
            text = "本轮不分享" if turn.get("title") else "任务不明确或可能含隐私，已跳过手机提醒"
        self.preview.config(text=text)
        anchor = self.task if self._task_packed else self.status
        self.preview.pack(after=anchor, anchor="w", pady=(self.px(8), self.px(4)))
        if share:
            self.skip_button.pack(after=self.preview, anchor="w")
        else:
            self.skip_button.pack_forget()

    def skip_round(self):
        self.skipped_round = self.snapshot["round"]
        self.publish()

    def _set_task_text(self, text):
        self.task.config(text=text)
        if text and not self._task_packed:
            self.task.pack(after=self.status, anchor="w")
            self._task_packed = True
        elif not text and self._task_packed:
            self.task.pack_forget()
            self._task_packed = False

    def show(self, turn, message=None):
        turn = turn or {}
        state = turn.get("phase")
        round_id = turn.get("round")
        if round_id and round_id != self.turn:
            self.turn = round_id
            self.priority.set("")
        labels = {"running": "Codex 正在处理", "ended": "本轮已结束，回 Codex 查看",
                  "ready": "结果已可读，回 Codex 查看", "approval": "请回 Codex 查看本轮确认",
                  "interrupted": "本轮已停止"}
        self.status.config(text=message or labels.get(state, "等待你在 Codex 提交任务"))
        task = turn.get("task", "") if state == "running" else ""
        if state in ("ready", "ended") and self.priority.get():
            task = "先核对你选的这一项\n" + self.priority.get()
        self._set_task_text(task)
        checkpoints = tuple(turn.get("checkpoints", ()))
        if state == "running" and checkpoints and self.turn != self.dismissed:
            self.render_options(checkpoints)
            self.card.pack(fill="x", pady=(self.px(12), 0))
        else:
            self.card.pack_forget()

        if self.tray:
            tip_map = {"running": "回此 · Codex 处理中", "approval": "回此 · Codex 待你确认",
                       "ready": "回此 · 结果已可读", "ended": "回此 · 本轮已结束"}
            self.tray.set_tooltip(tip_map.get(state, "回此 · 待机中"))
            if self.auto_hide:
                if state == "running" and not self.window_visible and round_id != self.manually_hidden_round:
                    started_ts = _parse_iso_ts(turn.get("startedAt"))
                    elapsed = (time.time() - started_ts) if started_ts else self.delay_seconds
                    if elapsed >= self.delay_seconds:
                        self.show_window(manual=False)
                elif state in ("ended", "ready", "interrupted", None) and self.window_visible and not self.manual_open:
                    self.hide_to_tray(mark_round=False)

    def render_options(self, checkpoints):
        if checkpoints == self.checkpoints:
            return
        self.checkpoints = checkpoints
        for option in self.options.winfo_children():
            option.destroy()
        for checkpoint in checkpoints:
            tk.Radiobutton(
                self.options, text=checkpoint, value=checkpoint, variable=self.priority,
                anchor="w", justify="left", wraplength=self.px(260), padx=self.px(4), pady=self.px(3),
                font=("Microsoft YaHei UI", 10), fg=COLORS["text"], bg=COLORS["card"],
                activebackground=COLORS["card"], selectcolor=COLORS["paper"], cursor="hand2",
            ).pack(fill="x", anchor="w")

    def dismiss(self):
        self.dismissed = self.turn
        self.card.pack_forget()

    def open_pairing(self):
        self.show_window(manual=True)
        if self.pair_window is not None:
            self.pair_window.lift()
            return
        panel = tk.Toplevel(self.window)
        panel.title("回此 · 安卓联动")
        panel.transient(self.window)
        panel.configure(bg=COLORS["paper"], padx=self.px(20), pady=self.px(16))
        panel.resizable(False, False)
        panel.protocol("WM_DELETE_WINDOW", self.close_pairing)
        panel.bind("<Escape>", lambda _event: self.close_pairing())
        _tint_windows_titlebar(panel)
        self.pair_window = panel
        self.label(panel, "连接安卓手机", 17, bold=True).pack(anchor="w")
        self.connection_state = self.label(panel, "", 10, bold=True)
        self.connection_state.pack(anchor="w", pady=(self.px(6), self.px(9)))
        self.label(panel, "手机会收到任务简称、你选的核对项、轮次标识、版本和有效时间。可在小窗预览或停止本轮分享。\n两台设备连同一局域网。请自行将配对码传到手机，同一 Wi-Fi 不会同步剪贴板。",
                   10, muted=True).pack(anchor="w")
        self.copy_button = self.button(panel, "复制配对码", self.copy_pairing, primary=True)
        self.copy_button.pack(fill="x", pady=(self.px(12), 0))
        feedback_area = tk.Frame(panel, bg=COLORS["paper"])
        feedback_area.pack(fill="x")
        self.pair_feedback = self.label(feedback_area, "", 10, muted=True)
        self.pair_feedback.configure(padx=self.px(8), pady=self.px(6), wraplength=self.px(294))

        address_area = tk.Frame(panel, bg=COLORS["paper"])
        address_area.pack(fill="x", pady=(self.px(15), 0))
        self.label(address_area, "电脑连接地址", 10, bold=True).pack(anchor="w")
        self.address = tk.StringVar(master=panel, value=self.relay.address if self.relay else local_address())
        self.address_entry = tk.Entry(address_area, textvariable=self.address, width=1,
                                      font=("Segoe UI", 11), relief="flat",
                                      bg=COLORS["surface"], fg=COLORS["text"],
                                      readonlybackground=COLORS["surface"],
                                      highlightthickness=self.px(1), highlightbackground=COLORS["line"],
                                      highlightcolor=COLORS["accent"])
        self.address_entry.pack(fill="x", pady=(self.px(4), 0), ipady=self.px(5))
        self.relay_endpoint = self.label(address_area, "", 10, muted=True)
        self.relay_endpoint.pack(anchor="w", pady=(self.px(7), 0))
        actions = tk.Frame(panel, bg=COLORS["paper"])
        actions.pack(fill="x", pady=(self.px(7), 0))
        self.relay_button = self.button(actions, "", self.toggle_relay)
        self.relay_button.pack(side="left")
        self.unpair_button = self.button(actions, "解除配对", self.revoke_phone)
        self.unpair_button.pack(side="right")
        self.update_pairing()
        self.copy_button.focus_set()

    def update_pairing(self):
        online = self.relay is not None
        paired = self.relay.is_paired() if online else False
        self.address_entry.config(state="readonly" if online else "normal")
        self.relay_button.config(text="暂停联动" if online else "启动联动")
        self.unpair_button.config(state="normal" if paired else "disabled")
        if online:
            label = "手机已配对" if paired else "等待手机配对"
            self.connection_state.config(text=f"联动已启动 · {label}", fg=COLORS["accent"])
            self.relay_endpoint.config(text=f"正在监听 {self.relay.address}:{self.relay.port}")
        else:
            self.connection_state.config(text="复制配对码时会启动联动", fg=COLORS["muted"])
            self.relay_endpoint.config(text="可填写这台电脑的局域网 IPv4 地址。")

    def show_pair_feedback(self, text="", *, error=False):
        if text:
            self.pair_feedback.config(text=text, fg=COLORS["error" if error else "muted"],
                                      bg=COLORS["error_surface" if error else "card"])
            self.pair_feedback.pack(fill="x", pady=(self.px(7), 0))
        else:
            self.pair_feedback.pack_forget()

    def toggle_relay(self):
        if self.relay:
            self.relay.close()
            self.relay = None
            self.show_pair_feedback("联动已暂停。可以重新启动后继续配对。")
        else:
            directory = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "Huici"
            try:
                self.relay = MobileRelay(self.address.get().strip(), directory)
            except ValueError:
                self.show_pair_feedback("电脑连接地址无效\n填入这台电脑的局域网 IPv4 地址，再点「复制配对码」。", error=True)
            except (OSError, subprocess.SubprocessError) as error:
                if getattr(error, "winerror", None) == 10048:
                    step = "配对端口被占用。关闭其他回此小窗，再点「复制配对码」。"
                elif getattr(error, "winerror", None) == 10049:
                    step = "这个地址不属于当前网络。填入本机目前的局域网 IPv4 地址，再重试。"
                else:
                    step = f"核对电脑地址和 OpenSSL 后重试。详情 {error}"
                self.show_pair_feedback(f"无法启动联动\n{step}", error=True)
            else:
                self.show_pair_feedback()
                self.publish()
        self.update_pairing()

    def copy_pairing(self):
        if not self.relay:
            self.toggle_relay()
            if not self.relay:
                return
        self.window.clipboard_clear()
        self.window.clipboard_append(self.relay.new_pairing())
        self.show_pair_feedback("已复制到电脑。请在 5 分钟内把配对码传到自己的手机，粘贴后连接 Windows。")

    def revoke_phone(self):
        try:
            self.relay.unpair()
        except OSError:
            self.show_pair_feedback("无法解除配对\n重开 Windows 小窗后再试。", error=True)
        else:
            self.show_pair_feedback("已解除配对。要连接手机，复制新的配对码。")
        self.update_pairing()

    def close_pairing(self):
        self.pair_window.destroy()
        self.pair_window = None
        self.pair_action.focus_set()

    def close(self):
        if self.tray:
            self.tray.stop()
        if self.relay:
            self.relay.close()
        self.executor.shutdown(wait=False, cancel_futures=True)
        self.window.destroy()


def main(argv=None):
    parser = argparse.ArgumentParser(description="回此 · Codex Desktop 伴随与安卓加密联动")
    parser.add_argument("session_file", nargs="?", help="可选：锁定跟随的 Codex 会话 .jsonl 路径")
    parser.add_argument("--background", action="store_true", help="启动时静默收进系统托盘（适合开机自启）")
    parser.add_argument("--no-tray", action="store_true", help="禁用系统托盘图标")
    parser.add_argument("--delay", type=float, default=DEFAULT_DELAY_SECONDS, help="托盘模式下自动浮出前的等待秒数（默认 3 秒）")
    args = parser.parse_args(argv)

    dpi, ui_scale = _enable_windows_dpi_awareness()
    sessions = Path.home() / ".codex" / "sessions"
    auto_follow = False
    if args.session_file:
        session = Path(args.session_file)
    elif thread := os.environ.get("CODEX_THREAD_ID"):
        session = next(sessions.rglob(f"*{thread}.jsonl"), None)
    else:
        session = find_latest_desktop_session(sessions)
        auto_follow = True

    window = tk.Tk()
    try:
        window.tk.call("tk", "scaling", dpi / 72.0)
    except Exception:
        pass
    window.withdraw()
    if args.session_file and not session.is_file():
        messagebox.showerror("回此 · 无法打开会话", "请传入一个存在的 Codex 会话 JSONL 文件。", parent=window)
        window.destroy()
        return 1
    if session is None and not args.background:
        selected = filedialog.askopenfilename(
            parent=window,
            title="回此 · 选择要跟随的 Codex 会话",
            initialdir=str(sessions if sessions.is_dir() else Path.home()),
            filetypes=[("Codex 会话 (*.jsonl)", "*.jsonl")],
        )
        if selected:
            session = Path(selected)
            auto_follow = False

    Companion(
        window,
        session,
        scale=ui_scale,
        enable_tray=not args.no_tray,
        background=args.background,
        auto_follow=auto_follow,
        delay_seconds=max(0.0, args.delay),
    )
    if not args.background:
        window.deiconify()
    window.mainloop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
