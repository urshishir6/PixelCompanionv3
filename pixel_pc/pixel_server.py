#!/usr/bin/env python3
"""
Pixel PC server: lets the Pixel tablet control this computer over your WiFi (or USB).

  * Receives text commands from the tablet ("open YouTube", "volume up", "pause", "lock") and runs them.
  * Optionally acts as Pixel's FREE brain (Ollama), ears (faster-whisper) and voice (edge-tts).

Zero required packages: only the Python 3.8+ standard library.

SECURITY MODEL (read this)
  * Every request needs the pairing token printed at start-up (X-Pixel-Token header).
  * Only private-network / loopback clients are accepted.
  * The tablet can NOT run arbitrary commands. Everything is an allowlisted action:
    open a web URL (http/https only), open an app from a fixed table or from YOUR config.json,
    volume, media keys, lock, and (only if you enable it) sleep. No shell is ever used.
  * It is plain HTTP, so use it on a network you trust (your home WiFi), or use USB with `adb reverse`.
"""
import argparse
import hmac
import http.server
import ipaddress
import json
import os
import platform
import re
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from pathlib import Path

SYSTEM = platform.system()          # "Windows" | "Darwin" | "Linux"
CONF_DIR = Path.home() / ".pixel_pc"
CONF_FILE = CONF_DIR / "config.json"

DEFAULTS = {
    "token": "",
    "port": 8765,
    "discovery_port": 8766,
    "ollama_url": "http://127.0.0.1:11434",
    "ollama_model": "qwen3.5:4b",       # auto-corrected to whatever you really have installed (see `ollama list`)
    "whisper_model": "base.en",        # use "small" or "medium" for other languages / better accuracy
    "tts_voice": "en-US-AvaMultilingualNeural",
    "allow_power": True,             # shutdown / restart / sleep. Shutdown and restart ALWAYS ask "are you sure?" first.
    "power_delay": 15,               # seconds you get to say "cancel shutdown"
    "youtube_player": "browser",     # "browser" (default) or "mpv" (guaranteed autoplay; needs mpv + yt-dlp installed)
    "default_music_query": "top songs this week",
    "ai_commands": True,             # let Qwen understand natural phrasing ("make it a bit quieter")
    "kokoro_voice": "af_heart",
    "apps": {},                      # your own: {"obs": ["C:\\\\Program Files\\\\obs-studio\\\\bin\\\\64bit\\\\obs64.exe"]}
    "web": {},                       # your own shortcuts: {"school": "https://classroom.google.com"}
}


def load_config(path=CONF_FILE):
    cfg = dict(DEFAULTS)
    try:
        cfg.update(json.loads(Path(path).read_text("utf-8")))
    except FileNotFoundError:
        pass
    except Exception as e:
        print(f"! could not read {path}: {e}", file=sys.stderr)
    if not cfg.get("token"):
        cfg["token"] = "".join(secrets.choice("abcdefghjkmnpqrstuvwxyz23456789") for _ in range(8))
        try:
            Path(path).parent.mkdir(parents=True, exist_ok=True)
            Path(path).write_text(json.dumps(cfg, indent=2), "utf-8")
        except Exception as e:
            print(f"! could not save config: {e}", file=sys.stderr)
    return cfg


# --------------------------------------------------------------------------------------------------
# Actions
# --------------------------------------------------------------------------------------------------
WEB = {
    "youtube": "https://www.youtube.com", "google": "https://www.google.com", "gmail": "https://mail.google.com",
    "maps": "https://maps.google.com", "google maps": "https://maps.google.com", "github": "https://github.com",
    "netflix": "https://www.netflix.com", "reddit": "https://www.reddit.com", "wikipedia": "https://www.wikipedia.org",
    "twitter": "https://x.com", "x": "https://x.com", "chatgpt": "https://chatgpt.com", "drive": "https://drive.google.com",
    "google drive": "https://drive.google.com", "calendar": "https://calendar.google.com", "whatsapp": "https://web.whatsapp.com",
    "twitch": "https://www.twitch.tv", "amazon": "https://www.amazon.com", "translate": "https://translate.google.com",
    "spotify web": "https://open.spotify.com", "instagram": "https://www.instagram.com", "facebook": "https://www.facebook.com",
    "linkedin": "https://www.linkedin.com", "stack overflow": "https://stackoverflow.com", "news": "https://news.google.com",
}

BROWSERS = ("chrome", "firefox", "edge", "safari", "brave")


def _win(*parts):
    return [os.path.expandvars(p) for p in parts]


APPS = {
    "Windows": {
        "chrome": _win(r"%ProgramFiles%\Google\Chrome\Application\chrome.exe", r"%ProgramFiles(x86)%\Google\Chrome\Application\chrome.exe", r"%LocalAppData%\Google\Chrome\Application\chrome.exe"),
        "firefox": _win(r"%ProgramFiles%\Mozilla Firefox\firefox.exe", r"%ProgramFiles(x86)%\Mozilla Firefox\firefox.exe"),
        "edge": _win(r"%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe", r"%ProgramFiles%\Microsoft\Edge\Application\msedge.exe"),
        "brave": _win(r"%ProgramFiles%\BraveSoftware\Brave-Browser\Application\brave.exe"),
        "notepad": ["notepad.exe"], "calculator": ["calc.exe"], "paint": ["mspaint.exe"],
        "file explorer": ["explorer.exe"], "explorer": ["explorer.exe"], "files": ["explorer.exe"],
        "task manager": ["taskmgr.exe"], "spotify": _win(r"%AppData%\Spotify\Spotify.exe"),
        "vscode": ["code"], "visual studio code": ["code"], "discord": _win(r"%LocalAppData%\Discord\Update.exe"),
    },
    "Darwin": {
        "chrome": ["Google Chrome"], "firefox": ["Firefox"], "safari": ["Safari"], "edge": ["Microsoft Edge"], "brave": ["Brave Browser"],
        "spotify": ["Spotify"], "notes": ["Notes"], "calculator": ["Calculator"], "finder": ["Finder"], "files": ["Finder"],
        "music": ["Music"], "vscode": ["Visual Studio Code"], "visual studio code": ["Visual Studio Code"], "discord": ["Discord"],
    },
    "Linux": {
        "chrome": ["google-chrome", "google-chrome-stable", "chromium", "chromium-browser"], "firefox": ["firefox"],
        "brave": ["brave-browser", "brave"], "edge": ["microsoft-edge"], "spotify": ["spotify"], "vscode": ["code"],
        "visual studio code": ["code"], "files": ["nautilus", "dolphin", "thunar", "nemo"], "file manager": ["nautilus", "dolphin", "thunar", "nemo"],
        "calculator": ["gnome-calculator", "kcalc"], "text editor": ["gedit", "kate", "mousepad"], "discord": ["discord"],
        "settings": ["gnome-control-center", "systemsettings"],
    },
}

VK = {"vol_mute": 0xAD, "vol_down": 0xAE, "vol_up": 0xAF, "next": 0xB0, "prev": 0xB1, "stop": 0xB2, "play_pause": 0xB3}


PRETTY = {"youtube": "YouTube", "github": "GitHub", "chatgpt": "ChatGPT", "gmail": "Gmail", "whatsapp": "WhatsApp", "linkedin": "LinkedIn",
          "vscode": "VS Code", "netflix": "Netflix", "x": "X", "stack overflow": "Stack Overflow", "google maps": "Google Maps",
          "google drive": "Google Drive", "spotify web": "Spotify", "instagram": "Instagram", "wikipedia": "Wikipedia"}


def pretty(name):
    return PRETTY.get(name, name.title())


def valid_url(u):
    """http/https only, no whitespace or control characters. Returns the normalised URL or None."""
    try:
        p = urllib.parse.urlparse(u)
    except Exception:
        return None
    if p.scheme not in ("http", "https") or not p.netloc or re.search(r"[\s\x00-\x1f\"'<>`^|]", u):
        return None
    return u


MAC_KEYS = {
    "new_tab": 'keystroke "t" using command down', "close_tab": 'keystroke "w" using command down',
    "refresh": 'keystroke "r" using command down', "fullscreen": 'keystroke "f" using {control down, command down}',
    "screenshot": 'keystroke "3" using {command down, shift down}', "switch_window": "key code 48 using command down",
    "next_tab": "key code 48 using control down", "prev_tab": "key code 48 using {control down, shift down}",
    "show_desktop": "key code 103",
}


class Pc:
    """Everything that touches the computer. With dry=True nothing is executed; calls are only recorded (used by tests)."""

    def __init__(self, cfg, dry=False):
        self.cfg, self.dry, self.log = cfg, dry, []
        self.fetch = None                 # tests can inject a fake web fetch
        self.power_pending = None         # "shutdown" | "restart" while the countdown runs
        self._power_timer = None

    # ---- low-level helpers (never a shell: always an argument list)
    def _spawn(self, args):
        self.log.append(("run", list(args)))
        if self.dry:
            return True
        try:
            subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL)
            return True
        except Exception as e:
            print("spawn failed:", args[0], e)
            return False

    def _capture(self, args):
        if self.dry:
            return "50"
        try:
            return subprocess.run(args, capture_output=True, text=True, timeout=5).stdout.strip()
        except Exception:
            return ""

    def _winkey(self, name, times=1):
        self.log.append(("key", name, times))
        if self.dry:
            return
        import ctypes
        u = ctypes.windll.user32
        for _ in range(times):
            u.keybd_event(VK[name], 0, 0, 0)
            u.keybd_event(VK[name], 0, 2, 0)
            time.sleep(0.004)

    # ---- apps and URLs
    def find_app(self, name):
        user = self.cfg.get("apps", {}).get(name)
        if user:
            return [user] if isinstance(user, str) else list(user)
        cand = APPS.get(SYSTEM, {}).get(name)
        if not cand:
            return None
        if SYSTEM == "Darwin":
            return cand
        for c in cand:
            if os.path.isabs(c) and os.path.exists(c):
                return [c]
            w = shutil.which(c) if not os.path.isabs(c) else None
            if w:
                return [w]
        return [cand[0]] if self.dry else None

    def open_app(self, name, url=None):
        exe = self.find_app(name)
        if not exe:
            return False
        if SYSTEM == "Darwin" and not os.path.isabs(exe[0]):
            args = ["open", "-a", exe[0]] + ([url] if url else [])
        else:
            args = exe + ([url] if url else [])
        return self._spawn(args)

    def open_url(self, url, browser=None):
        if not valid_url(url):
            return False
        if browser and self.find_app(browser):
            return self.open_app(browser, url)
        self.log.append(("url", url))
        if not self.dry:
            webbrowser.open(url)
        return True

    # ---- volume
    def volume_change(self, delta):
        self.log.append(("volume", delta))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            self._winkey("vol_up" if delta > 0 else "vol_down", max(1, abs(delta) // 2))      # each press = 2%
        elif SYSTEM == "Darwin":
            cur = int(self._capture(["osascript", "-e", "output volume of (get volume settings)"]) or 50)
            subprocess.run(["osascript", "-e", f"set volume output volume {max(0, min(100, cur + delta))}"])
        else:
            if shutil.which("pactl"):
                subprocess.run(["pactl", "set-sink-volume", "@DEFAULT_SINK@", f"{'+' if delta > 0 else '-'}{abs(delta)}%"])
            elif shutil.which("amixer"):
                subprocess.run(["amixer", "sset", "Master", f"{abs(delta)}%{'+' if delta > 0 else '-'}"])
            else:
                return False
        return True

    def volume_set(self, pct):
        pct = max(0, min(100, int(pct)))
        self.log.append(("volume_set", pct))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            try:                                                        # exact, if pycaw is installed
                from ctypes import cast, POINTER
                from comtypes import CLSCTX_ALL
                from pycaw.pycaw import AudioUtilities, IAudioEndpointVolume
                dev = AudioUtilities.GetSpeakers()
                vol = cast(dev.Activate(IAudioEndpointVolume._iid_, CLSCTX_ALL, None), POINTER(IAudioEndpointVolume))
                vol.SetMasterVolumeLevelScalar(pct / 100.0, None)
                return True
            except Exception:
                self._winkey("vol_down", 50)
                self._winkey("vol_up", pct // 2)
        elif SYSTEM == "Darwin":
            subprocess.run(["osascript", "-e", f"set volume output volume {pct}"])
        elif shutil.which("pactl"):
            subprocess.run(["pactl", "set-sink-volume", "@DEFAULT_SINK@", f"{pct}%"])
        elif shutil.which("amixer"):
            subprocess.run(["amixer", "sset", "Master", f"{pct}%"])
        else:
            return False
        return True

    def mute(self, on=True):
        self.log.append(("mute", on))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            self._winkey("vol_mute")        # Windows only offers a toggle through media keys
        elif SYSTEM == "Darwin":
            subprocess.run(["osascript", "-e", f"set volume output muted {'true' if on else 'false'}"])
        elif shutil.which("pactl"):
            subprocess.run(["pactl", "set-sink-mute", "@DEFAULT_SINK@", "1" if on else "0"])
        elif shutil.which("amixer"):
            subprocess.run(["amixer", "sset", "Master", "mute" if on else "unmute"])
        else:
            return False
        return True

    # ---- media
    def media(self, what):
        self.log.append(("media", what))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            self._winkey({"play": "play_pause", "pause": "play_pause", "next": "next", "prev": "prev", "stop": "stop"}[what])
            return True
        if SYSTEM == "Darwin":
            verb = {"play": "play", "pause": "pause", "next": "next track", "prev": "previous track", "stop": "pause"}[what]
            for app in ("Spotify", "Music"):
                if self._capture(["pgrep", "-x", app]):
                    subprocess.run(["osascript", "-e", f'tell application "{app}" to {verb}'])
                    return True
            return False
        if shutil.which("playerctl"):
            subprocess.run(["playerctl", {"play": "play", "pause": "pause", "next": "next", "prev": "previous", "stop": "stop"}[what]])
            return True
        return False

    # ---- power
    def lock(self):
        self.log.append(("lock",))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            import ctypes
            return bool(ctypes.windll.user32.LockWorkStation())
        if SYSTEM == "Darwin":
            return self._spawn(["pmset", "displaysleepnow"])
        for cmd in (["loginctl", "lock-session"], ["xdg-screensaver", "lock"]):
            if shutil.which(cmd[0]):
                return self._spawn(cmd)
        return False

    def sleep(self):
        self.log.append(("sleep",))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            return self._spawn(["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"])
        if SYSTEM == "Darwin":
            return self._spawn(["pmset", "sleepnow"])
        return self._spawn(["systemctl", "suspend"])


    # ---- keyboard shortcuts (Windows: key presses, Linux: xdotool, macOS: System Events)
    HOTKEYS = {
        "show_desktop": (("win",), "d"), "switch_window": (("alt",), "tab"), "new_tab": (("ctrl",), "t"), "close_tab": (("ctrl",), "w"),
        "refresh": ((), "f5"), "fullscreen": ((), "f11"), "screenshot": (("win", "shift"), "s"),
        "next_tab": (("ctrl",), "tab"), "prev_tab": (("ctrl", "shift"), "tab"),
    }
    _WINVK = {"ctrl": 0x11, "alt": 0x12, "shift": 0x10, "win": 0x5B, "tab": 0x09, "f5": 0x74, "f11": 0x7A,
              "d": 0x44, "t": 0x54, "w": 0x57, "s": 0x53}

    def hotkey(self, name):
        mods, key = self.HOTKEYS[name]
        self.log.append(("hotkey", name))
        if self.dry:
            return True
        if SYSTEM == "Windows":
            import ctypes
            u = ctypes.windll.user32
            seq = [self._WINVK[m] for m in mods] + [self._WINVK[key]]
            for vk in seq:
                u.keybd_event(vk, 0, 0, 0)
            for vk in reversed(seq):
                u.keybd_event(vk, 0, 2, 0)
            return True
        if SYSTEM == "Linux" and shutil.which("xdotool"):
            xk = {"win": "super", "ctrl": "ctrl", "alt": "alt", "shift": "shift", "tab": "Tab", "f5": "F5", "f11": "F11"}
            combo = "+".join([xk.get(m, m) for m in mods] + [xk.get(key, key)])
            if name == "screenshot":
                combo = "Print"
            return self._spawn(["xdotool", "key", combo])
        if SYSTEM == "Darwin":
            script = MAC_KEYS.get(name)
            if not script:
                return False
            return self._spawn(["osascript", "-e", 'tell application "System Events" to ' + script])
        return False

    # ---- power: scheduled with a grace period so "cancel shutdown" works
    def schedule_power(self, kind):
        delay = int(self.cfg.get("power_delay", 15))
        self.log.append(("power_scheduled", kind, delay))
        self.power_pending = kind
        if self.dry:
            return delay
        self.cancel_power(quiet=True)
        self.power_pending = kind
        t = threading.Timer(delay, self._power_now, args=(kind,))
        t.daemon = True
        t.start()
        self._power_timer = t
        return delay

    def cancel_power(self, quiet=False):
        was = self.power_pending is not None
        self.power_pending = None
        if self._power_timer is not None:
            self._power_timer.cancel()
            self._power_timer = None
        if was and not quiet:
            self.log.append(("power_cancelled",))
        return was

    def _power_now(self, kind):
        self.power_pending = None
        self.log.append(("power_now", kind))
        if SYSTEM == "Windows":
            self._spawn(["shutdown", "/s" if kind == "shutdown" else "/r", "/t", "0"])
        elif SYSTEM == "Darwin":
            self._spawn(["osascript", "-e", f'tell application "System Events" to {"shut down" if kind == "shutdown" else "restart"}'])
        else:
            self._spawn(["systemctl", "poweroff" if kind == "shutdown" else "reboot"])

    # ---- YouTube: really play, not just search
    def play_youtube(self, query, browser=None):
        """Returns (ok, title_or_None, played_directly)."""
        q = query.strip()
        if self.cfg.get("youtube_player") == "mpv" and (self.dry or (shutil.which("mpv") and shutil.which("yt-dlp"))):
            return self._spawn(["mpv", "--force-window=immediate", "ytdl://ytsearch1:" + q]), None, True
        vid = youtube_first_video(q, self.fetch)
        if vid:
            return self.open_url(f"https://www.youtube.com/watch?v={vid[0]}", browser), vid[1], True
        url = "https://www.youtube.com/results?search_query=" + urllib.parse.quote_plus(q)
        return self.open_url(url, browser), None, False


_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"


def _http_get(url, timeout=7):
    req = urllib.request.Request(url, headers={"User-Agent": _UA, "Accept-Language": "en-US,en;q=0.9", "Cookie": "CONSENT=YES+1"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read().decode("utf-8", "replace")


def youtube_first_video(query, fetch=None):
    """(video_id, title) of the first real video for a search, or None. Scrapes the public results page (no API key)."""
    try:
        html = (fetch or _http_get)("https://www.youtube.com/results?search_query=" + urllib.parse.quote_plus(query) + "&sp=EgIQAQ%253D%253D")
    except Exception as e:
        print("   youtube lookup failed:", e.__class__.__name__)
        return None
    m = re.search(r'"videoRenderer":\{"videoId":"([A-Za-z0-9_-]{11})"', html)
    if not m:
        return None
    title = None
    t = re.search(r'"videoRenderer":\{"videoId":"' + m.group(1) + r'".{0,2500}?"title":\{"runs":\[\{"text":"((?:[^"\\]|\\.)*)"', html, re.S)
    if t:
        try:
            title = json.loads('"' + t.group(1) + '"')
        except Exception:
            title = None
    return m.group(1), title


# --------------------------------------------------------------------------------------------------
# Command understanding: fast rules first, then Qwen for natural phrasing. Both end in the same allowlisted actions.
# --------------------------------------------------------------------------------------------------
import random


def _pick(opts):
    return random.choice(opts)


PC_WORDS = r"(?:pc|computer|laptop|desktop|mac|macbook|windows(?: machine| pc)?)"
GENERIC_MEDIA = r"(?:the )?(?:music|song|songs|video|videos|playback|media|something|anything|next.*|previous.*)"
CONFIRM_YES = r"(?:yes|yeah|yep|yup|sure|confirm|do it|go ahead|go for it|ok|okay|affirmative|please do)(?: please)?"
CONFIRM_NO = r"(?:no|nope|nah|cancel|never ?mind|stop|don'?t|abort)(?: that| it)?"
COMMANDISH = re.compile(r"\b(open|launch|start|play|pause|resume|skip|next|previous|volume|louder|quieter|softer|mute|unmute|lock|sleep|shut|"
                        r"restart|reboot|power|search|look up|turn|switch|show|close|refresh|reload|screenshot|full ?screen|tab|window|"
                        r"desktop|minimi[sz]e|bring|put on|queue|listen|youtube|chrome|music|song)\b")


def normalize(text):
    t = text.lower()
    t = re.sub(r"[^\w\s:%.'-]", " ", t)
    t = re.sub(r"\s+", " ", t).strip()
    t = re.sub(r"^(hey|hi|ok|okay) pixel\b[ ,]*", "", t)
    t = re.sub(r"^pixel\b[ ,]*", "", t)
    t = re.sub(r"^(please|can you|could you|would you|will you)\s+", "", t)
    t = re.sub(r"\s+please$", "", t)
    return t.strip()


def _res(reply, emotion="happy", handled=True, confirm=False):
    d = {"handled": handled, "reply": reply, "emotion": emotion}
    if confirm:
        d["confirm"] = True
    return d


def handle_text(text, pc, target="auto", state=None, llm=None):
    """Returns {"handled": bool, "reply": str, "emotion": str, ["confirm": True]}.
    state: per-tablet dict (remembers a pending "are you sure?"). llm: optional callable(text) -> intent dict."""
    state = state if state is not None else {}
    raw = text.lower()
    explicit = re.search(rf"\b{PC_WORDS}\b", raw) is not None
    t = normalize(text)
    browser = None
    m = re.search(r"\b(?:in|on|with|using|via)\s+(?:the\s+|my\s+)?(chrome|firefox|edge|safari|brave)\b", t)
    if m:
        browser = m.group(1)
        t = (t[:m.start()] + t[m.end():]).strip()
    t0 = t                                                    # before "on my pc" is stripped ("show desktop" contains a PC word)
    t = re.sub(rf"\b(?:on|in|at|for|from|of|to)?\s*(?:my|the|this|your)?\s*{PC_WORDS}\b", " ", t)
    t = re.sub(r"\s+", " ", t).strip()
    ok = _res
    fail = lambda reply: _res(reply, "sad")
    no = _res("", "neutral", handled=False)

    # ---- an "are you sure?" is waiting
    pend = state.get("pending")
    if pend:
        state.pop("pending", None)
        if time.time() < pend["until"]:
            if re.fullmatch(CONFIRM_YES, t):
                return _do_power(pc, pend["kind"])
            if re.fullmatch(CONFIRM_NO, t):
                return ok("Okay, I won't.")
    if not t:
        return no

    # ---- cancel a running shutdown/restart countdown
    if re.search(r"\b(cancel|abort|stop|undo|never ?mind)\b.*\b(shut ?down|restart|reboot|power ?off)\b", t) or (
            pc.power_pending and re.fullmatch(r"(?:cancel|abort|stop|undo)(?: that| it)?", t)):
        return ok("Cancelled. Your PC stays on.") if pc.cancel_power() else ok("There's nothing to cancel.", "neutral")

    # ---- power
    wants_power = re.search(r"\b(shut ?down|power off|power down)\b", t) or re.search(r"\b(restart|reboot)\b", t) or \
        (re.search(r"\b(turn off|switch off)\b", t) and explicit)
    if wants_power and (explicit or target == "pc"):
        kind = "restart" if re.search(r"\b(restart|reboot)\b", t) else "shutdown"
        if not pc.cfg.get("allow_power", True):
            return fail("Power commands are switched off in the PC config.")
        state["pending"] = {"kind": kind, "until": time.time() + 30}
        return _res(f"Are you sure you want me to {'restart' if kind == 'restart' else 'shut down'} your PC? Say yes to confirm.", "curious", confirm=True)
    if re.search(r"\b(sleep|suspend|hibernate)\b", t) and explicit:
        if not pc.cfg.get("allow_power", True):
            return fail("Power commands are switched off in the PC config.")
        return ok("Putting your PC to sleep. Sweet dreams.") if pc.sleep() else fail("I couldn't put the PC to sleep.")
    if re.search(r"\block\b", t) and (explicit or re.search(r"\b(screen|it|workstation)\b", t) or t == "lock"):
        return ok(_pick(["Locking your PC.", "Locked up tight."])) if pc.lock() else fail("I couldn't lock the PC.")

    # ---- volume
    m = re.search(r"\bvolume (?:to|at) (\d{1,3})\b|\bset (?:the )?volume (?:to )?(\d{1,3})\b|\bvolume (\d{1,3})\b", t)
    if m:
        n = int(next(g for g in m.groups() if g))
        return ok(f"PC volume at {min(n, 100)} percent.") if pc.volume_set(n) else fail("I couldn't change the PC volume.")
    by = re.search(r"\bby (\d{1,2})\b", t)
    step = int(by.group(1)) if by else 10
    if re.search(r"\b(volume up|increase (?:the )?volume|raise (?:the )?volume|turn (?:it |the volume |the sound )?up|louder|turn up the volume|more volume)\b", t):
        return ok(_pick(["Turning it up.", "Volume up on your PC.", "Louder it is."])) if pc.volume_change(step) else fail("I couldn't change the PC volume.")
    if re.search(r"\b(volume down|decrease (?:the )?volume|lower (?:the )?volume|reduce (?:the )?volume|turn (?:it |the volume |the sound )?down|quieter|softer|turn down the volume|less volume)\b", t):
        return ok(_pick(["Turning it down.", "Volume down on your PC.", "Shhh, quieter."])) if pc.volume_change(-step) else fail("I couldn't change the PC volume.")
    if re.fullmatch(r"(?:un ?mute|sound on)(?: the)?(?: sound| volume| audio)?", t):
        return ok("Sound back on.") if pc.mute(False) else fail("I couldn't unmute the PC.")
    if re.fullmatch(r"mute(?: the)?(?: sound| volume| audio)?", t):
        return ok("Muted.") if pc.mute(True) else fail("I couldn't mute the PC.")

    # ---- media keys
    media = [
        (r"(?:play|resume)(?: the)?(?: music| song| songs| video| playback| media)?", "play", "Playing."),
        (r"(?:pause|stop)(?: the)?(?: music| song| songs| video| playback| media)?", "pause", "Paused."),
        (r"(?:next|skip)(?: the)?(?: song| track| video)?|play (?:the )?next(?: song| track)?", "next", "Next one."),
        (r"(?:previous|last)(?: song| track| video)|previous|go back a (?:song|track)|play (?:the )?previous(?: song| track)?", "prev", "Going back."),
    ]
    for pat, what, reply in media:
        if re.fullmatch(pat, t):
            return ok(reply) if pc.media(what) else fail("I couldn't reach a media player on the PC.")

    # ---- window / browser shortcuts
    hot = [
        (r"(?:show|go to|minimi[sz]e (?:all|everything)(?: windows)?|show me) ?(?:the )?desktop|minimi[sz]e (?:all|everything)(?: windows)?", "show_desktop", "Here's your desktop."),
        (r"(?:switch|change|alt tab)(?: the)?(?: window| windows| app| apps)?|alt tab", "switch_window", "Switching window."),
        (r"(?:open )?(?:a )?new tab|open (?:a )?tab", "new_tab", "New tab."),
        (r"close(?: this| the| current)? tab", "close_tab", "Tab closed."),
        (r"(?:next|right) tab|go to the next tab", "next_tab", "Next tab."),
        (r"(?:previous|last|left) tab", "prev_tab", "Previous tab."),
        (r"(?:refresh|reload)(?: the| this)?(?: page| tab)?", "refresh", "Refreshing."),
        (r"(?:go |make it |toggle )?full ?screen(?: mode)?|exit full ?screen", "fullscreen", "Toggling full screen."),
        (r"(?:take )?(?:a )?screenshot|screen ?shot|capture the screen", "screenshot", "Screenshot time."),
    ]
    for pat, name, reply in hot:
        if re.fullmatch(pat, t) or re.fullmatch(pat, t0):
            return ok(reply) if pc.hotkey(name) else fail("That shortcut isn't supported on this PC.")

    # ---- YouTube: really play
    m = re.fullmatch(r"(?:open )?youtube (?:and |then )?(?:play|search(?: for)?) (.+)", t)
    if m:
        return _play(pc, m.group(1), browser)
    m = re.fullmatch(r"play (.+?)(?: (?:on|in|from|using|with) (youtube|spotify))?", t)
    if m:
        q, site = m.group(1), m.group(2)
        generic = re.fullmatch(GENERIC_MEDIA, q) is not None
        if site == "spotify":
            return _search(pc, q, "spotify", browser, play=True)
        if site == "youtube" or not generic:
            return _play(pc, q, browser)
    m = re.fullmatch(r"(?:search|look up|find|google|youtube)(?: for)? (.+?)(?: (?:on|in) (youtube|google|spotify|wikipedia))?", t)
    if m:
        q, site = m.group(1), m.group(2)
        if t.startswith("youtube "):
            site = site or "youtube"
        return _search(pc, q, site or "google", browser)

    # ---- open something
    m = re.fullmatch(r"(?:open|launch|start|run|go to|show me|pull up|bring up) (?:the )?(.+?)(?: app| website| site| page)?", t)
    if m:
        name = m.group(1).strip()
        web = {**WEB, **pc.cfg.get("web", {})}
        if name in web and name != "spotify web":
            return ok(f"Opening {pretty(name)} on your PC.") if pc.open_url(web[name], browser) else fail(f"I couldn't open {name}.")
        if pc.find_app(name):
            return ok(f"Opening {pretty(name)}.") if pc.open_app(name) else fail(f"I couldn't start {name}.")
        if re.fullmatch(r"[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/\S*)?", name):
            return ok(f"Opening {name}.") if pc.open_url("https://" + name, browser) else fail("That doesn't look like a safe address.")
        if target == "pc" or explicit:
            if llm is None:
                return fail(f"I don't know an app called {name} on your PC. You can add it in the config file.")

    # ---- last resort: let Qwen translate natural phrasing into one of the actions above
    if llm is not None and (target == "pc" or explicit) and len(t) < 140 and COMMANDISH.search(t):
        try:
            intent = llm(text)
        except Exception as e:
            print("   AI command parsing failed:", e.__class__.__name__)
            intent = None
        canon = intent_to_text(intent)
        if canon:
            print(f"   AI understood {text!r} as {canon!r}")
            return handle_text(canon, pc, "pc", state, llm=None)
        if m and (target == "pc" or explicit):
            return fail("I don't know that app on your PC. You can add it in the config file.")
    return no


def _play(pc, query, browser):
    q = re.sub(r"^(?:some|a|an|me|the)\s+", "", query.strip())
    if re.fullmatch(GENERIC_MEDIA, q) or not q:
        q = pc.cfg.get("default_music_query", "top songs this week")
    good, title, direct = pc.play_youtube(q, browser)
    if not good:
        return _res("I couldn't open YouTube.", "sad")
    if direct and title:
        return _res(f"Playing {title[:70]} on YouTube.")
    if direct:
        return _res(f"Playing {q} on YouTube.")
    return _res(f"I couldn't pick a video automatically, so here are the YouTube results for {q}.", "curious")


def _search(pc, query, site, browser, play=False):
    q = urllib.parse.quote_plus(query.strip())
    url = {
        "youtube": f"https://www.youtube.com/results?search_query={q}",
        "spotify": f"https://open.spotify.com/search/{urllib.parse.quote(query.strip())}",
        "wikipedia": f"https://en.wikipedia.org/w/index.php?search={q}",
    }.get(site, f"https://www.google.com/search?q={q}")
    if not pc.open_url(url, browser):
        return _res("I couldn't open the search.", "sad")
    where = {"youtube": "YouTube", "spotify": "Spotify", "wikipedia": "Wikipedia"}.get(site, "Google")
    msg = f"Here's {query.strip()} on {where}. Spotify can't be auto-played from outside, so pick one." if play and site == "spotify" else f"Searching {where} for {query.strip()}."
    return _res(msg)


def _do_power(pc, kind):
    delay = pc.schedule_power(kind)
    noun = "restart" if kind == "restart" else "shutdown"
    verb = "Restarting" if kind == "restart" else "Shutting down"
    return _res(f"Okay. {verb} in {delay} seconds. Say cancel {noun} if you change your mind.", "sleepy")


# ---- Qwen as the command interpreter
INTENT_ACTIONS = ["volume_up", "volume_down", "volume_set", "mute", "unmute", "play_youtube", "search", "open", "media_play", "media_pause",
                  "media_next", "media_prev", "lock", "sleep", "shutdown", "restart", "show_desktop", "switch_window", "new_tab", "close_tab",
                  "refresh", "fullscreen", "screenshot", "none"]


def intent_to_text(intent):
    """Turns a (possibly sloppy) model answer into a canonical phrase for handle_text, or None. Only known actions pass."""
    if not isinstance(intent, dict):
        return None
    a = str(intent.get("action", "")).strip().lower()
    arg = re.sub(r"[^\w\s.:/%'-]", " ", str(intent.get("arg", "") or ""))[:100].strip()
    if a not in INTENT_ACTIONS or a == "none":
        return None
    simple = {"volume_up": "volume up", "volume_down": "volume down", "mute": "mute", "unmute": "unmute", "media_play": "play",
              "media_pause": "pause", "media_next": "next song", "media_prev": "previous song", "lock": "lock my pc",
              "sleep": "put my pc to sleep", "shutdown": "shut down my pc", "restart": "restart my pc", "show_desktop": "show desktop",
              "switch_window": "switch window", "new_tab": "new tab", "close_tab": "close tab", "refresh": "refresh",
              "fullscreen": "fullscreen", "screenshot": "take a screenshot"}
    if a in simple:
        return simple[a]
    if a == "volume_set":
        n = re.search(r"\d{1,3}", arg)
        return f"set volume to {n.group()}" if n else None
    if a == "play_youtube":
        return f"play {arg or 'music'} on youtube"
    if a == "search":
        return f"search for {arg}" if arg else None
    if a == "open":
        return f"open {arg}" if arg else None
    return None


def llm_intent(cfg, text):
    if not cfg.get("ai_commands", True) or ollama_models(cfg) is None:
        return None
    system = ("You convert a spoken request into ONE action for a computer remote control. Reply with JSON only: "
              '{"action": "<one of: ' + ", ".join(INTENT_ACTIONS) + '>", "arg": "<text or number, else empty>"}. '
              "play_youtube arg = what to play. search arg = search words. open arg = app or website name. volume_set arg = 0-100. "
              'If the request is not a computer-control command, use {"action":"none","arg":""}.')
    body = {"model": resolve_model(cfg), "stream": False, "think": False, "format": "json", "keep_alive": "30m",
            "messages": [{"role": "system", "content": system}, {"role": "user", "content": text}],
            "options": {"temperature": 0, "num_predict": 70}}
    url = cfg["ollama_url"].rstrip("/") + "/api/chat"
    try:
        out = _post_json(url, body, 25)
    except urllib.error.HTTPError as e:
        if e.code != 400:
            raise
        body.pop("think", None)
        out = _post_json(url, body, 25)
    return json.loads(strip_think(out["message"]["content"]))


ACTION_PHRASES = {
    "volume_up": "volume up", "volume_down": "volume down", "mute": "mute", "unmute": "unmute", "media_play": "play", "media_pause": "pause",
    "media_next": "next song", "media_prev": "previous song", "lock": "lock my pc", "sleep": "put my pc to sleep",
    "shutdown": "shut down my pc", "restart": "restart my pc", "show_desktop": "show desktop", "switch_window": "switch window",
    "new_tab": "new tab", "close_tab": "close tab", "refresh": "refresh", "fullscreen": "fullscreen", "screenshot": "take a screenshot",
}


def handle_action(action, arg, pc, state):
    """Direct, structured actions used by the tablet's custom commands."""
    a = str(action)
    if a == "open_url":
        u = valid_url(str(arg))
        return _res("Opening it.") if u and pc.open_url(u) else _res("That doesn't look like a safe web address.", "sad")
    if a == "youtube_play":
        return _play(pc, str(arg), None)
    if a == "volume_set":
        n = re.search(r"\d{1,3}", str(arg))
        return handle_text(f"set volume to {n.group()}", pc, "pc", state) if n else _res("I need a number.", "sad")
    if a in ACTION_PHRASES:
        return handle_text(ACTION_PHRASES[a], pc, "pc", state)
    return _res(f"I don't know the action {a}.", "sad")


# --------------------------------------------------------------------------------------------------
# Brain (Ollama), ears (Whisper), voice (edge-tts): all free
# --------------------------------------------------------------------------------------------------
def have(mod):
    import importlib.util
    try:
        return importlib.util.find_spec(mod) is not None
    except Exception:
        return False


def ollama_models(cfg):
    try:
        with urllib.request.urlopen(cfg["ollama_url"].rstrip("/") + "/api/tags", timeout=2) as r:
            return [m["name"] for m in json.loads(r.read()).get("models", [])]
    except Exception:
        return None            # None = Ollama is not running


def resolve_model(cfg, requested=None, models=None):
    """Use the configured model if it exists, else a close match, else any Qwen, else the first installed model."""
    models = ollama_models(cfg) if models is None else models
    want = (requested or cfg["ollama_model"] or "").strip()
    if not models:
        return want
    low = {m.lower(): m for m in models}
    if want.lower() in low:
        return low[want.lower()]
    for m in models:
        if m.lower().startswith(want.lower()) or want.lower().startswith(m.lower().split(":")[0] + ":"):
            return m
    for m in models:
        if "qwen" in m.lower():
            return m
    return models[0]


THINK_RE = re.compile(r"(?is)<think>.*?</think>")


def strip_think(text):
    """Qwen3-style models may print their reasoning in <think> tags; Pixel only wants the answer."""
    t = THINK_RE.sub("", text)
    if "<think>" in t.lower():                      # unterminated block: drop it
        t = re.split(r"(?i)<think>", t)[0]
    return t.strip()


def _post_json(url, body, timeout):
    req = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read())


def ollama_chat(cfg, system, messages, model=None):
    body = {
        "model": resolve_model(cfg, model), "stream": False, "think": False, "keep_alive": "30m",
        "messages": [{"role": "system", "content": system}] + [{"role": m["role"], "content": m["content"]} for m in messages],
        "options": {"num_predict": 260, "temperature": 0.8},
    }
    url = cfg["ollama_url"].rstrip("/") + "/api/chat"
    try:
        out = _post_json(url, body, 170)
    except urllib.error.HTTPError as e:
        if e.code != 400:
            raise
        body.pop("think", None)                      # older Ollama / non-thinking model that rejects the flag
        out = _post_json(url, body, 170)
    return strip_think(out["message"]["content"])


# ---- speech recognition (faster-whisper preferred, openai-whisper also supported)
_whisper = {}
HALLUCINATIONS = ("thanks for watching", "thank you for watching", "subtitles by", "amara.org", "please subscribe")


def stt_backend():
    if have("faster_whisper"):
        return "faster-whisper"
    if have("whisper") and have("torch"):
        return "openai-whisper"
    return None


def wav_to_float(wav_bytes):
    """16-bit PCM WAV bytes -> float32 mono array at 16 kHz (no ffmpeg needed)."""
    import io
    import wave
    import numpy as np
    with wave.open(io.BytesIO(wav_bytes)) as w:
        ch, width, rate, frames = w.getnchannels(), w.getsampwidth(), w.getframerate(), w.readframes(w.getnframes())
    if width != 2:
        raise ValueError("expected 16-bit audio")
    a = np.frombuffer(frames, dtype=np.int16).astype(np.float32) / 32768.0
    if ch > 1:
        a = a.reshape(-1, ch).mean(axis=1)
    if rate != 16000 and len(a):
        a = np.interp(np.linspace(0, len(a) - 1, int(len(a) * 16000 / rate)), np.arange(len(a)), a).astype(np.float32)
    return a


def whisper_model_name(cfg, lang):
    name = cfg["whisper_model"]
    if lang and lang != "en" and name.endswith(".en"):
        name = name[:-3]                           # English-only models can't do other languages
    return name


def transcribe(cfg, wav, lang):
    audio = wav_to_float(wav)
    if len(audio) < 1600:
        return ""
    name = whisper_model_name(cfg, lang)
    backend = stt_backend()
    if backend == "faster-whisper":
        from faster_whisper import WhisperModel
        if ("f", name) not in _whisper:
            _whisper[("f", name)] = WhisperModel(name, device="cpu", compute_type="int8")
        kw = {"language": lang or None, "vad_filter": True, "beam_size": 1, "condition_on_previous_text": False}
        if lang == "en":
            kw["initial_prompt"] = "Hey Pixel."
        segs, _ = _whisper[("f", name)].transcribe(audio, **kw)
        text = " ".join(x.text.strip() for x in segs)
    elif backend == "openai-whisper":
        import whisper
        if ("o", name) not in _whisper:
            _whisper[("o", name)] = whisper.load_model(name)
        kw = {"language": lang or None, "fp16": False, "condition_on_previous_text": False}
        if lang == "en":
            kw["initial_prompt"] = "Hey Pixel."
        text = _whisper[("o", name)].transcribe(audio, **kw)["text"]
    else:
        raise RuntimeError("no whisper installed")
    text = text.strip()
    if any(h in text.lower() for h in HALLUCINATIONS):
        return ""
    return text


# ---- voice (Microsoft neural voices through edge-tts)
_voices = {"names": None}


def edge_voice_names():
    if _voices["names"] is None:
        import asyncio
        import edge_tts
        try:
            _voices["names"] = {v["ShortName"] for v in asyncio.run(edge_tts.list_voices())}
        except Exception:
            _voices["names"] = set()
    return _voices["names"]


def has_devanagari(text):
    return any("\u0900" <= ch <= "\u097f" for ch in (text or ""))


def pick_voice(requested, names=None, text=""):
    names = edge_voice_names() if names is None else names
    is_ne = has_devanagari(text) or str(requested or "").lower().startswith("ne-")
    if is_ne and not str(requested or "").lower().startswith("ne-"):
        requested = "ne-NP-HemkalaNeural"
    if not names or requested in names:
        return requested
    if is_ne:
        for fallback in ("ne-NP-HemkalaNeural", "ne-NP-SagarNeural", "hi-IN-SwaraNeural", "hi-IN-MadhurNeural"):
            if fallback in names:
                return fallback
    for fallback in ("en-US-AvaNeural", "en-US-AriaNeural", "en-US-JennyNeural"):
        if fallback in names:
            return fallback
    return sorted(names)[0]


def synth_edge(text, voice, emotion, speed):
    import asyncio
    import edge_tts
    voice = pick_voice(voice, text=text)
    rate_pct = int(round((speed - 1.0) * 100)) + {"excited": 10, "surprised": 6, "angry": 6, "sad": -10, "sleepy": -16}.get(emotion, 0)
    pitch_hz = {"excited": 5, "happy": 2, "playful": 3, "sad": -5, "sleepy": -7, "angry": -2}.get(emotion, 0)

    async def go():
        c = edge_tts.Communicate(text, voice, rate=f"{rate_pct:+d}%", pitch=f"{pitch_hz:+d}Hz")
        out = bytearray()
        async for chunk in c.stream():
            if chunk["type"] == "audio":
                out += chunk["data"]
        return bytes(out)

    audio = asyncio.run(go())
    if not audio:
        raise RuntimeError("no audio came back (is this PC online?)")
    return audio


_kokoro = {}


def synth_kokoro(text, voice, speed):
    """Offline neural voice (Kokoro-82M). Optional: pip install kokoro, plus the espeak-ng program."""
    import io
    import wave
    import numpy as np
    from kokoro import KPipeline
    lang = "b" if voice[:1] == "b" else "a"
    if lang not in _kokoro:
        _kokoro[lang] = KPipeline(lang_code=lang)
    chunks = []
    for _, _, audio in _kokoro[lang](text, voice=voice, speed=max(0.5, min(2.0, speed))):
        a = audio.detach().cpu().numpy() if hasattr(audio, "detach") else np.asarray(audio)
        chunks.append(a.astype(np.float32))
    if not chunks:
        raise RuntimeError("Kokoro produced no audio")
    pcm = (np.clip(np.concatenate(chunks), -1, 1) * 32767).astype(np.int16)
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(24000); w.writeframes(pcm.tobytes())
    return buf.getvalue()


def synth_any(cfg, text, voice, kvoice, emotion, speed, engine):
    """Returns (audio_bytes, content_type, engine_used). Tries the chosen engine first, then the other one."""
    order = ["kokoro", "edge"] if engine == "kokoro" else ["edge", "kokoro"]
    errors = []
    for e in order:
        try:
            if e == "edge":
                if not have("edge_tts"):
                    errors.append("edge-tts is not installed"); continue
                return synth_edge(text, voice or cfg["tts_voice"], emotion, speed), "audio/mpeg", "edge-tts"
            if not have("kokoro"):
                errors.append("kokoro is not installed"); continue
            return synth_kokoro(text, kvoice or cfg.get("kokoro_voice", "af_heart"), speed), "audio/wav", "kokoro"
        except Exception as ex:
            errors.append(f"{e}: {ex.__class__.__name__}: {str(ex)[:120]}")
    raise RuntimeError("; ".join(errors) + ". Run: python pixel_server.py --setup   (and update with: pip install -U edge-tts)")



KOREAN_WORD_SEEDS = [
    {"word_kr": "일정", "romanization": "il-jeong", "meaning_en_ne": "schedule / itinerary (कार्यतालिका)", "example_kr": "오늘 일정이 어떻게 되나요?"},
    {"word_kr": "확인하다", "romanization": "hwa-gin-ha-da", "meaning_en_ne": "to check / confirm (जाँच गर्नु)", "example_kr": "이메일을 먼저 확인해 주세요."},
    {"word_kr": "회의", "romanization": "hoe-ui", "meaning_en_ne": "meeting (बैठक)", "example_kr": "오후 두 시에 팀 회의가 있어요."},
    {"word_kr": "준비하다", "romanization": "jun-bi-ha-da", "meaning_en_ne": "to prepare (तयारी गर्नु)", "example_kr": "내일 발표를 열심히 준비하고 있어요."},
    {"word_kr": "보고서", "romanization": "bo-go-seo", "meaning_en_ne": "report (प्रतिवेदन)", "example_kr": "보고서는 금요일까지 보내면 돼요."},
    {"word_kr": "마감", "romanization": "ma-gam", "meaning_en_ne": "deadline (समयसीमा)", "example_kr": "이 프로젝트 마감일이 다음 주예요."},
]


def daily_korean_word(cfg, date_key="", level="TOPIK II Level 3", use_llm=True):
    """Return a practical Korean word with romanization, EN/NE meaning, and example."""
    if use_llm and ollama_models(cfg):
        prompt = (
            f"Give exactly one {level} Korean daily or workplace vocabulary word as strict JSON "
            f"with keys word_kr, romanization, meaning_en_ne, example_kr. Date: {date_key or 'today'}."
        )
        try:
            raw = ollama_chat(cfg, "Reply with strict JSON only.", [{"role": "user", "content": prompt}])
            m = re.search(r"\{[\s\S]*\}", raw)
            if m:
                j = json.loads(m.group(0))
                if j.get("word_kr"):
                    return {
                        "word_kr": str(j["word_kr"]).strip(),
                        "romanization": str(j.get("romanization", "")).strip(),
                        "meaning_en_ne": str(j.get("meaning_en_ne", "")).strip(),
                        "example_kr": str(j.get("example_kr", "")).strip(),
                        "source": "ollama",
                    }
        except Exception:
            pass
    idx = sum(ord(ch) for ch in (date_key or time.strftime("%Y-%m-%d"))) % len(KOREAN_WORD_SEEDS)
    item = dict(KOREAN_WORD_SEEDS[idx])
    item["source"] = "seed"
    return item


def describe_scene(cfg, image_b64, prompt="Describe briefly what you see in front of the tablet."):
    """Optional on-demand scene description via Ollama multimodal model when available."""
    models = ollama_models(cfg) or []
    vision_model = next((m for m in models if any(k in m.lower() for k in ("llava", "vision", "vl", "gemma3"))), None)
    if not vision_model or not image_b64:
        return {"ok": False, "description": "", "error": "No vision model installed on PC (e.g. ollama pull llava or qwen2.5vl)."}
    url = cfg["ollama_url"].rstrip("/") + "/api/generate"
    body = {"model": vision_model, "prompt": prompt, "images": [image_b64], "stream": False}
    try:
        res = _post_json(url, body, 45)
        return {"ok": True, "description": strip_think(res.get("response", "")).strip(), "model": vision_model}
    except Exception as e:
        return {"ok": False, "description": "", "error": f"Vision failed: {e.__class__.__name__}"}


def classify_rps(cfg, image_b64):
    """Optional PC vision classification for Rock-Paper-Scissors gesture."""
    models = ollama_models(cfg) or []
    vision_model = next((m for m in models if any(k in m.lower() for k in ("llava", "vision", "vl", "gemma3"))), None)
    if not vision_model or not image_b64:
        return {"ok": False, "gesture": "unknown", "error": "No vision model installed on PC."}
    url = cfg["ollama_url"].rstrip("/") + "/api/generate"
    prompt = "Identify the hand gesture in this image. Reply with exactly one word: rock, paper, scissors, or unknown."
    try:
        res = _post_json(url, {"model": vision_model, "prompt": prompt, "images": [image_b64], "stream": False}, 30)
        raw = strip_think(res.get("response", "")).strip().lower()
        for g in ("rock", "paper", "scissors"):
            if g in raw:
                return {"ok": True, "gesture": g, "model": vision_model}
        return {"ok": True, "gesture": "unknown", "model": vision_model}
    except Exception as e:
        return {"ok": False, "gesture": "unknown", "error": f"RPS vision failed: {e.__class__.__name__}"}


def features(cfg):
    models = ollama_models(cfg)
    return {"ollama": models is not None, "ollama_model": resolve_model(cfg, None, models) if models else "",
            "whisper": stt_backend() or False, "tts": have("edge_tts") or have("kokoro"),
            "tts_engines": [n for n, m in (("edge-tts", "edge_tts"), ("kokoro", "kokoro")) if have(m)], "vision": any(any(k in m.lower() for k in ("llava", "vision", "vl", "gemma3")) for m in (models or [])), "korean_word": True, "nepali_voices": ["ne-NP-HemkalaNeural", "ne-NP-SagarNeural"], "rps": True, "pair": True, "version": 7}


def warmup(cfg):
    """Load the AI and speech models in the background so the first command isn't slow."""
    def go():
        try:
            if ollama_models(cfg):
                ollama_chat(cfg, "Reply with one word.", [{"role": "user", "content": "hi"}])
                print("   warm-up: AI model loaded")
        except Exception as e:
            print("   warm-up (AI) skipped:", e.__class__.__name__)
        try:
            if stt_backend():
                import wave, io
                buf = io.BytesIO()
                with wave.open(buf, "wb") as w:
                    w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(b"\x00\x00" * 16000)
                transcribe(cfg, buf.getvalue(), "en")
                print("   warm-up: speech model loaded")
        except Exception as e:
            print("   warm-up (speech) skipped:", e.__class__.__name__)
    threading.Thread(target=go, daemon=True).start()


def startup_files(system, python_exe, script, home, appdata=None):
    """{path: content} that make the server start by itself when you log in. Pure function (tested)."""
    home = Path(home)
    script = str(script)
    if system == "Windows":
        pyw = str(python_exe)
        if pyw.lower().endswith("python.exe"):
            pyw = pyw[:-10] + "pythonw.exe"
        base = Path(appdata) if appdata else home / "AppData" / "Roaming"
        vbs = ('Set sh = CreateObject("WScript.Shell")\r\n'
               'sh.CurrentDirectory = "' + str(Path(script).parent) + '"\r\n'
               'sh.Run """' + pyw + '"" ""' + script + '""", 0, False\r\n')
        return {base / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup" / "PixelServer.vbs": vbs}
    if system == "Darwin":
        plist = ('<?xml version="1.0" encoding="UTF-8"?>\n<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">\n'
                 '<plist version="1.0"><dict>\n<key>Label</key><string>com.pixel.server</string>\n<key>ProgramArguments</key><array>'
                 '<string>' + str(python_exe) + '</string><string>' + script + '</string></array>\n'
                 '<key>RunAtLoad</key><true/>\n<key>KeepAlive</key><true/>\n</dict></plist>\n')
        return {home / "Library" / "LaunchAgents" / "com.pixel.server.plist": plist}
    desktop = ("[Desktop Entry]\nType=Application\nName=Pixel server\nExec=" + str(python_exe) + ' "' + script + '"\nX-GNOME-Autostart-enabled=true\nTerminal=false\n')
    return {home / ".config" / "autostart" / "pixel-server.desktop": desktop}


def install_startup(remove=False):
    files = startup_files(SYSTEM, sys.executable, Path(__file__).resolve(), Path.home(), os.environ.get("APPDATA"))
    for path, content in files.items():
        if remove:
            if path.exists():
                path.unlink()
                print("Removed", path)
            else:
                print("Nothing to remove at", path)
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, "utf-8")
            print("Installed:", path)
    if not remove:
        print("The Pixel server will now start by itself when you log in" + (" (macOS: also run  launchctl load ~/Library/LaunchAgents/com.pixel.server.plist )." if SYSTEM == "Darwin" else "."))
        print("It runs hidden. To see your address and pairing code any time:  python pixel_server.py --show-info")


def run_setup():
    """`--setup`: install the free optional packages (Whisper and the neural voice) if they are missing."""
    todo = []
    if not stt_backend():
        todo.append("faster-whisper")
    if not have("edge_tts"):
        todo.append("edge-tts")
    if SYSTEM == "Windows" and not have("pycaw"):
        todo += ["pycaw", "comtypes"]
    if todo:
        print("Installing:", " ".join(todo))
        subprocess.call([sys.executable, "-m", "pip", "install", *todo])
    if have("edge_tts"):
        print("Making sure edge-tts is up to date (Microsoft changes its service sometimes)...")
        subprocess.call([sys.executable, "-m", "pip", "install", "-U", "edge-tts"])
    print("Done. For an OFFLINE human voice you can also try Kokoro:  pip install kokoro  (needs espeak-ng installed too).")


# --------------------------------------------------------------------------------------------------
# HTTP server
# --------------------------------------------------------------------------------------------------
class App:
    def __init__(self, cfg, dry=False):
        self.cfg, self.pc = cfg, Pc(cfg, dry)
        self.fails = {}
        self.states = {}
        self.lock = threading.Lock()

    def state_for(self, ip):
        with self.lock:
            return self.states.setdefault(ip, {})

    def allowed_ip(self, ip):
        try:
            a = ipaddress.ip_address(ip.split("%")[0])
            return a.is_private or a.is_loopback or a.is_link_local
        except ValueError:
            return False

    def rate_limited(self, ip):
        now = time.time()
        with self.lock:
            hits = [t for t in self.fails.get(ip, []) if now - t < 60]
            self.fails[ip] = hits
            return len(hits) >= 10

    def note_fail(self, ip):
        with self.lock:
            self.fails.setdefault(ip, []).append(time.time())


def make_handler(app):
    class H(http.server.BaseHTTPRequestHandler):
        server_version = "PixelPC/1.0"

        def log_message(self, fmt, *a):
            print(f"[{time.strftime('%H:%M:%S')}] {self.client_address[0]} {fmt % a}")

        def _send(self, code, obj=None, raw=None, ctype="application/json"):
            body = raw if raw is not None else json.dumps(obj if obj is not None else {}).encode()
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _auth(self):
            ip = self.client_address[0]
            if not app.allowed_ip(ip):
                self._send(403, {"error": "only local-network clients are allowed"})
                return False
            if app.rate_limited(ip):
                self._send(429, {"error": "too many wrong codes, wait a minute"})
                return False
            hdr_tok = self.headers.get("X-Pixel-Token", "")
            auth_hdr = self.headers.get("Authorization", "")
            if not hdr_tok and auth_hdr.lower().startswith("bearer "):
                hdr_tok = auth_hdr[7:].strip()
            if not hmac.compare_digest(hdr_tok, app.cfg["token"]):
                app.note_fail(ip)
                self._send(401, {"error": "bad pairing code"})
                return False
            return True

        def _body(self, limit):
            n = int(self.headers.get("Content-Length") or 0)
            if n > limit:
                raise ValueError("body too large")
            return self.rfile.read(n)

        def do_GET(self):
            p = urllib.parse.urlparse(self.path).path
            if p not in ("/ping", "/heartbeat"):
                return self._send(404, {"error": "not found"})
            if not self._auth():
                return
            if p == "/heartbeat":
                return self._send(200, {"ok": True, "name": socket.gethostname(), "ts": int(time.time())})
            self._send(200, {"ok": True, "name": socket.gethostname(), "os": SYSTEM, "features": features(app.cfg)})

        def do_POST(self):
            path = urllib.parse.urlparse(self.path)
            if path.path == "/pair":
                ip = self.client_address[0]
                if not app.allowed_ip(ip):
                    return self._send(403, {"ok": False, "error": "only local-network clients are allowed"})
                if app.rate_limited(ip):
                    return self._send(429, {"ok": False, "error": "too many wrong codes, wait a minute"})
                try:
                    j = json.loads(self._body(16384) or b"{}")
                except Exception:
                    return self._send(400, {"ok": False, "error": "invalid json"})
                code = str(j.get("code", "")).strip()
                if not hmac.compare_digest(code, app.cfg["token"]):
                    app.note_fail(ip)
                    return self._send(401, {"ok": False, "error": "bad pairing code"})
                return self._send(200, {
                    "ok": True,
                    "token": app.cfg["token"],
                    "name": socket.gethostname(),
                    "os": SYSTEM,
                    "protocol_version": 3,
                    "default_model": DEFAULTS["ollama_model"],
                    "features": features(app.cfg),
                })
            if not self._auth():
                return
            try:
                if path.path == "/command":
                    j = json.loads(self._body(65536))
                    llm = (lambda t: llm_intent(app.cfg, t)) if app.cfg.get("ai_commands", True) and not app.pc.dry else None
                    r = handle_text(str(j.get("text", ""))[:400], app.pc, j.get("target", "auto"), app.state_for(self.client_address[0]), llm)
                    print(f"   command: {j.get('text')!r} -> {r['reply'] if r['handled'] else '(not for the PC)'}")
                    return self._send(200, r)
                if path.path == "/action":
                    j = json.loads(self._body(65536))
                    r = handle_action(j.get("action", ""), j.get("arg", ""), app.pc, app.state_for(self.client_address[0]))
                    print(f"   action: {j.get('action')} {str(j.get('arg', ''))[:60]!r} -> {r['reply']}")
                    return self._send(200, r)
                if path.path == "/chat":
                    j = json.loads(self._body(1_000_000))
                    try:
                        text = ollama_chat(app.cfg, str(j.get("system", "")), j.get("messages", []), j.get("model") or None)
                    except Exception as e:
                        return self._send(503, {"error": f"Ollama is not reachable ({e.__class__.__name__}). Start Ollama, and check `ollama list`."})
                    return self._send(200, {"text": text})
                if path.path == "/transcribe":
                    if not stt_backend():
                        return self._send(501, {"error": "no Whisper installed: run python pixel_server.py --setup"})
                    lang = urllib.parse.parse_qs(path.query).get("lang", [""])[0]
                    text = transcribe(app.cfg, self._body(25_000_000), lang)
                    print(f"   heard: {text!r}")
                    return self._send(200, {"text": text})
                if path.path == "/tts":
                    if not (have("edge_tts") or have("kokoro")):
                        return self._send(501, {"error": "no voice engine installed: run python pixel_server.py --setup"})
                    j = json.loads(self._body(65536))
                    try:
                        audio, ctype, used = synth_any(app.cfg, str(j.get("text", ""))[:1000], j.get("voice"), j.get("kokoro_voice"),
                                                       j.get("emotion", ""), float(j.get("speed", 1.0)), j.get("engine", "edge"))
                    except Exception as e:
                        print("   voice error:", e)
                        return self._send(500, {"error": str(e)[:300]})
                    return self._send(200, raw=audio, ctype=ctype)
                if path.path == "/vision":
                    j = json.loads(self._body(6_000_000))
                    r = describe_scene(app.cfg, str(j.get("image_b64", "")), str(j.get("prompt", "Describe briefly what you see.")))
                    return self._send(200 if r.get("ok") else 503, r)
                if path.path == "/korean_word":
                    j = json.loads(self._body(16384) or b"{}")
                    w = daily_korean_word(app.cfg, str(j.get("date", "")), str(j.get("level", "TOPIK II Level 3")), use_llm=not app.pc.dry)
                    return self._send(200, w)
                if path.path == "/rps":
                    j = json.loads(self._body(6_000_000))
                    if j.get("user_move") and j.get("outcome") and not j.get("image_b64"):
                        outcome = str(j.get("outcome", "draw")).lower()
                        cue = "rps_win" if outcome == "pixel_win" else ("rps_lose" if outcome == "user_win" else "rps_draw")
                        banter = "Rematch? I'm just warming up!" if outcome == "pixel_win" else ("Okay okay, you got me!" if outcome == "user_win" else "Draw! Again!")
                        return self._send(200, {
                            "ok": True,
                            "round_id": str(j.get("round_id", "")),
                            "gesture": str(j.get("user_move", "unknown")),
                            "confidence": float(j.get("confidence", 0.0)),
                            "audio_cue": cue,
                            "banter": banter,
                        })
                    r = classify_rps(app.cfg, str(j.get("image_b64", "")))
                    return self._send(200 if r.get("ok") else 503, r)
                self._send(404, {"error": "not found"})
            except ValueError as e:
                self._send(400, {"error": str(e)})
            except Exception as e:
                print("error:", e)
                self._send(500, {"error": e.__class__.__name__})

    return H


def discovery_loop(cfg, stop):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        s.bind(("", cfg["discovery_port"]))
    except OSError as e:
        print("! discovery disabled:", e)
        return
    s.settimeout(1.0)
    reply = json.dumps({"name": socket.gethostname(), "port": cfg["port"]}).encode()
    while not stop.is_set():
        try:
            data, addr = s.recvfrom(256)
        except socket.timeout:
            continue
        except OSError:
            break
        if data.startswith(b"PIXEL_DISCOVER"):
            s.sendto(reply, addr)


def local_ips():
    ips = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))
        ips.add(s.getsockname()[0])
        s.close()
    except Exception:
        pass
    return sorted(ips) or ["127.0.0.1"]


def main(argv=None):
    ap = argparse.ArgumentParser(description="Pixel PC server")
    ap.add_argument("--host", default="0.0.0.0", help="use 127.0.0.1 for USB-only mode (adb reverse)")
    ap.add_argument("--port", type=int)
    ap.add_argument("--dry-run", action="store_true", help="print what would happen, change nothing")
    ap.add_argument("--reset-token", action="store_true", help="generate a new pairing code")
    ap.add_argument("--setup", action="store_true", help="install the free optional packages (Whisper, edge-tts) and exit")
    ap.add_argument("--no-warmup", action="store_true", help="don't preload the AI/speech models at start")
    ap.add_argument("--install-startup", action="store_true", help="start the server automatically when you log in")
    ap.add_argument("--remove-startup", action="store_true", help="undo --install-startup")
    ap.add_argument("--show-info", action="store_true", help="print your address and pairing code, then exit")
    args = ap.parse_args(argv)
    if args.setup:
        return run_setup()
    if args.install_startup or args.remove_startup:
        return install_startup(remove=args.remove_startup)
    cfg = load_config()
    if args.show_info:
        print("Address:", ", ".join(local_ips()), "  Port:", cfg["port"], "  Pairing code:", cfg["token"])
        return
    if args.reset_token:
        cfg["token"] = ""
        CONF_FILE.write_text(json.dumps({**cfg}, indent=2), "utf-8")
        cfg = load_config()
    if args.port:
        cfg["port"] = args.port
    app = App(cfg, args.dry_run)
    httpd = http.server.ThreadingHTTPServer((args.host, cfg["port"]), make_handler(app))
    stop = threading.Event()
    if args.host != "127.0.0.1":
        threading.Thread(target=discovery_loop, args=(cfg, stop), daemon=True).start()
    print("=" * 60)
    print(" Pixel PC server is running" + ("   [DRY RUN: nothing will be executed]" if args.dry_run else ""))
    for ip in local_ips():
        print(f"   Address : {ip}   Port: {cfg['port']}")
    print(f"   Pairing code (type it into the tablet):  {cfg['token']}")
    f = features(cfg)
    print(f"   AI     : {('ready, model ' + f['ollama_model']) if f['ollama'] else 'Ollama is NOT running (start it, then run `ollama list`)'}")
    print(f"   Ears   : {('ready (' + f['whisper'] + ')') if f['whisper'] else 'no Whisper found: run  python pixel_server.py --setup'}")
    print(f"   Voice  : {('ready (' + ', '.join(f['tts_engines']) + ')') if f['tts'] else 'no voice engine: run  python pixel_server.py --setup'}")
    print(f"   Config  : {CONF_FILE}")
    print(" Press Ctrl+C to stop.")
    print("=" * 60)
    if not args.dry_run and not args.no_warmup:
        warmup(cfg)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\nbye")
    finally:
        stop.set()


if __name__ == "__main__":
    main()
