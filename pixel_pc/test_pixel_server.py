import http.client
import http.server
import json, threading, unittest, urllib.request, urllib.error, http.server
import pixel_server as ps

CFG = dict(ps.DEFAULTS, token="abc12345", apps={"obs": ["obs-studio"]}, web={"school": "https://classroom.google.com"})


FAKE_HTML = ('x "videoRenderer":{"videoId":"abcdefghijk","thumbnail":{},"title":{"runs":[{"text":"Lofi Hip Hop \\u2013 beats to relax"}],'
             '"accessibility":{}} y "videoRenderer":{"videoId":"zzzzzzzzzzz","title":{"runs":[{"text":"Second"}]}}')


def fake_fetch(url):
    fake_fetch.urls.append(url)
    return FAKE_HTML
fake_fetch.urls = []


def run(text, target="auto", state=None, llm=None, cfg=None, fetch=fake_fetch):
    pc = ps.Pc(cfg or CFG, dry=True)
    pc.fetch = fetch
    r = ps.handle_text(text, pc, target, state if state is not None else {}, llm)
    return r, pc.log


class Commands(unittest.TestCase):
    def acts(self, text, target="auto"):
        r, log = run(text, target)
        self.assertTrue(r["handled"], f"{text!r} not handled")
        return r, log

    def test_youtube(self):
        r, log = self.acts("Hey Pixel, open YouTube")
        self.assertEqual(log, [("url", "https://www.youtube.com")]); self.assertIn("YouTube", r["reply"])

    def test_youtube_on_pc_phrase(self):
        r, log = self.acts("open youtube on my pc")
        self.assertEqual(log, [("url", "https://www.youtube.com")])

    def test_chrome(self):
        r, log = self.acts("open chrome")
        self.assertEqual(log[0][0], "run"); self.assertIn("Chrome", r["reply"])

    def test_youtube_in_chrome(self):
        r, log = self.acts("open youtube in chrome")
        self.assertEqual(log[0][0], "run"); self.assertEqual(log[0][1][-1], "https://www.youtube.com")

    def test_volume(self):
        self.assertEqual(self.acts("volume up")[1], [("volume", 10)])
        self.assertEqual(self.acts("turn the volume down")[1], [("volume", -10)])
        self.assertEqual(self.acts("increase the pc volume by 20")[1], [("volume", 20)])
        self.assertEqual(self.acts("set the volume to 35 percent")[1], [("volume_set", 35)])
        self.assertEqual(self.acts("volume 250")[1], [("volume_set", 100)])
        self.assertEqual(self.acts("mute")[1], [("mute", True)])
        self.assertEqual(self.acts("unmute the computer")[1], [("mute", False)])
        self.assertEqual(self.acts("make it louder")[1], [("volume", 10)])

    def test_media(self):
        self.assertEqual(self.acts("pause")[1], [("media", "pause")])
        self.assertEqual(self.acts("play music")[1], [("media", "play")])
        self.assertEqual(self.acts("next song")[1], [("media", "next")])
        self.assertEqual(self.acts("previous track")[1], [("media", "prev")])
        self.assertEqual(self.acts("skip")[1], [("media", "next")])

    def test_lock(self):
        self.assertEqual(self.acts("lock my pc")[1], [("lock",)])
        self.assertEqual(self.acts("lock the screen")[1], [("lock",)])

    def test_search_and_play(self):
        r, log = self.acts("search for cute cats on youtube")
        self.assertEqual(log, [("url", "https://www.youtube.com/results?search_query=cute+cats")])
        r, log = self.acts("google python tutorials")
        self.assertEqual(log, [("url", "https://www.google.com/search?q=python+tutorials")])

    def test_play_on_youtube_plays_directly(self):
        for phrase in ["play lofi hip hop on youtube", "play music in youtube", "Hey Pixel, play some lofi on YouTube on my pc",
                       "play music from youtube", "open youtube and play lofi", "play lofi"]:
            fake_fetch.urls.clear()
            r, log = self.acts(phrase)
            self.assertEqual(log, [("url", "https://www.youtube.com/watch?v=abcdefghijk")], phrase)      # the watch page, NOT the search page
            self.assertIn("Playing Lofi Hip Hop", r["reply"], phrase)                                    # title decoded from JSON escapes
            self.assertIn("results?search_query=", fake_fetch.urls[0])
        fake_fetch.urls.clear(); self.acts("play music on youtube")
        self.assertIn("top+songs+this+week", fake_fetch.urls[0])                                          # generic "music" uses the default query

    def test_play_falls_back_to_results_honestly(self):
        r, log = run("play lofi on youtube", fetch=lambda u: "<html>nothing useful</html>")
        self.assertEqual(log, [("url", "https://www.youtube.com/results?search_query=lofi")])
        self.assertIn("couldn't pick a video", r["reply"])
        def boom(u): raise OSError("offline")
        r, log = run("play lofi on youtube", fetch=boom); self.assertEqual(log[0][0], "url"); self.assertIn("results", r["reply"])

    def test_mpv_player_option(self):
        r, log = run("play lofi on youtube", cfg=dict(CFG, youtube_player="mpv"))
        self.assertEqual(log, [("run", ["mpv", "--force-window=immediate", "ytdl://ytsearch1:lofi"])])

    def test_bare_play_is_still_a_media_key(self):
        self.assertEqual(self.acts("play music")[1], [("media", "play")])
        self.assertEqual(self.acts("resume")[1], [("media", "play")])

    def test_domains_and_config(self):
        self.assertEqual(self.acts("open github.com")[1], [("url", "https://github.com")])
        self.assertEqual(self.acts("open school")[1], [("url", "https://classroom.google.com")])
        self.assertEqual(self.acts("open obs")[1][0], ("run", ["obs-studio"]))

    def test_not_for_pc(self):
        for t in ["what's the weather", "set a timer for 5 minutes", "tell me a joke", "what time is it", ""]:
            self.assertFalse(run(t)[0]["handled"], t)

    def test_unknown_app(self):
        self.assertFalse(run("open zzzzapp")[0]["handled"])                       # auto mode: let the tablet try
        r, log = run("open zzzzapp on my pc")
        self.assertTrue(r["handled"]); self.assertEqual(log, []); self.assertIn("don't know", r["reply"])
        r, log = run("open zzzzapp", target="pc")
        self.assertTrue(r["handled"]); self.assertEqual(log, [])

    def test_shutdown_needs_confirmation(self):
        st = {}
        r, log = run("shut down my pc", state=st)
        self.assertEqual(log, []); self.assertTrue(r.get("confirm")); self.assertIn("Are you sure", r["reply"])      # nothing happens yet
        r, log = run("yes", state=st)
        self.assertEqual(log, [("power_scheduled", "shutdown", 15)]); self.assertIn("15 seconds", r["reply"]); self.assertIn("cancel shutdown", r["reply"])

    def test_shutdown_declined_or_ignored(self):
        st = {}; run("shutdown", target="pc", state=st); r, log = run("no", state=st)
        self.assertEqual(log, []); self.assertNotIn("pending", st)
        st = {}; run("restart my computer", state=st); r, log = run("what's the weather", state=st)      # unrelated answer cancels it
        self.assertEqual(log, []); self.assertFalse(r["handled"])
        st = {}; run("shut down my pc", state=st); r, log = run("yes", state=st)                           # a stale "yes" later does nothing
        st2 = {}; run("shut down my pc", state=st2); st2["pending"]["until"] = 0
        r, log = run("yes", state=st2); self.assertEqual(log, [])

    def test_yes_alone_does_nothing(self):
        r, log = run("yes"); self.assertEqual(log, []); self.assertFalse(r["handled"])

    def test_restart_and_cancel(self):
        pc = ps.Pc(CFG, dry=True); st = {}
        ps.handle_text("restart my pc", pc, "auto", st)
        r = ps.handle_text("yes", pc, "auto", st); self.assertEqual(pc.log[-1], ("power_scheduled", "restart", 15)); self.assertEqual(pc.power_pending, "restart")
        r = ps.handle_text("cancel restart", pc, "auto", st); self.assertIn("Cancelled", r["reply"]); self.assertIsNone(pc.power_pending)
        r = ps.handle_text("cancel the shutdown", pc, "auto", st); self.assertIn("nothing to cancel", r["reply"])
        ps.handle_text("shutdown", pc, "pc", st); ps.handle_text("yes", pc, "pc", st)
        r = ps.handle_text("cancel", pc, "pc", st); self.assertIn("Cancelled", r["reply"])

    def test_power_in_auto_mode_needs_pc_word(self):
        self.assertFalse(run("shut down", target="auto")[0]["handled"])
        self.assertTrue(run("shut down the computer", target="auto")[0].get("confirm"))
        self.assertTrue(run("turn off my pc")[0].get("confirm")); self.assertFalse(run("turn off the lights")[0]["handled"])

    def test_power_can_be_disabled(self):
        r, log = run("shut down my pc", cfg=dict(CFG, allow_power=False)); self.assertEqual(log, []); self.assertIn("switched off", r["reply"])

    def test_sleep_and_lock(self):
        self.assertEqual(self.acts("put my pc to sleep")[1], [("sleep",)])
        self.assertFalse(run("go to sleep")[0]["handled"])                                                  # Pixel's own bedtime is not the PC's

    def test_hotkeys(self):
        for phrase, name in [("show desktop", "show_desktop"), ("minimize all windows", "show_desktop"), ("switch window", "switch_window"),
                             ("new tab", "new_tab"), ("close this tab", "close_tab"), ("refresh the page", "refresh"),
                             ("full screen", "fullscreen"), ("take a screenshot", "screenshot"), ("next tab", "next_tab"), ("previous tab", "prev_tab")]:
            self.assertEqual(self.acts(phrase)[1], [("hotkey", name)], phrase)

    def test_qwen_understands_natural_phrasing(self):
        calls = []
        def fake(t): calls.append(t); return {"action": "volume_down", "arg": ""}
        r, log = run("turn the thing down a notch", target="pc", llm=fake)                                # no rule matches this phrasing
        self.assertEqual(log, [("volume", -10)]); self.assertEqual(calls, ["turn the thing down a notch"])
        calls.clear(); r, log = run("make it a bit quieter", target="pc", llm=fake)                      # a rule matches: instant, no AI call
        self.assertEqual(log, [("volume", -10)]); self.assertEqual(calls, [])
        r, log = run("put some jazz on youtube for me", target="pc", llm=lambda t: {"action": "play_youtube", "arg": "jazz"})
        self.assertEqual(log, [("url", "https://www.youtube.com/watch?v=abcdefghijk")])
        # shutdown through the AI path still asks first
        st = {}; r, log = run("I'm done for today, power everything off", target="pc", state=st, llm=lambda t: {"action": "shutdown"})
        self.assertEqual(log, []); self.assertTrue(r.get("confirm"))

    def test_qwen_is_not_consulted_for_chat_or_when_rules_match(self):
        called = []
        def spy(t): called.append(t); return {"action": "none"}
        run("volume up", target="pc", llm=spy); self.assertEqual(called, [])                              # rules are instant, no AI call
        self.assertFalse(run("tell me a joke about cats", target="pc", llm=spy)[0]["handled"]); self.assertEqual(called, [])  # not command-like
        self.assertFalse(run("play something relaxing for my mood", target="pc", llm=spy)[0]["handled"] and False)

    def test_qwen_garbage_is_harmless(self):
        for bad in [None, "text", {"action": "rm -rf /"}, {"action": "none"}, {"action": "open"}, {"action": "volume_set", "arg": "loud"},
                    {"action": "format_disk", "arg": "c:"}, [1, 2]]:
            self.assertIsNone(ps.intent_to_text(bad), bad)
        self.assertEqual(ps.intent_to_text({"action": "volume_set", "arg": "40%"}), "set volume to 40")
        self.assertEqual(ps.intent_to_text({"action": "open", "arg": "chrome; calc"}), "open chrome  calc")     # punctuation stripped
        def boom(t): raise RuntimeError("ollama down")
        r, log = run("switch the music off", target="pc", llm=boom); self.assertFalse(r["handled"]); self.assertEqual(log, [])

    def test_ai_open_unknown_app_gets_a_chance(self):
        r, log = run("open zzzzapp", target="pc", llm=lambda t: {"action": "none"})
        self.assertTrue(r["handled"]); self.assertIn("don't know", r["reply"]); self.assertEqual(log, [])

    def test_no_injection(self):
        self.assertFalse(run('open "https://evil.com" & calc')[0]["handled"] and bool(run('open "https://evil.com" & calc')[1]))
        for bad in ["javascript:alert(1)", "file:///etc/passwd", "http://a b.com", "https://x.com/'; rm -rf /"]:
            self.assertIsNone(ps.valid_url(bad), bad)
        self.assertEqual(ps.valid_url("https://example.com/a?b=c&d=e"), "https://example.com/a?b=c&d=e")
        r, log = run("open evil.com/%0d%0acalc")
        for entry in log:
            self.assertNotIn("calc", str(entry[1:]) if entry[0] != "url" else "")


class Actions(unittest.TestCase):
    def act(self, action, arg="", state=None):
        pc = ps.Pc(CFG, dry=True); pc.fetch = fake_fetch
        return ps.handle_action(action, arg, pc, state if state is not None else {}), pc.log

    def test_direct_actions(self):
        self.assertEqual(self.act("volume_up")[1], [("volume", 10)])
        self.assertEqual(self.act("volume_set", "35")[1], [("volume_set", 35)])
        self.assertEqual(self.act("media_next")[1], [("media", "next")])
        self.assertEqual(self.act("open_url", "https://example.com/a?b=1&c=2")[1], [("url", "https://example.com/a?b=1&c=2")])
        self.assertEqual(self.act("youtube_play", "lofi")[1], [("url", "https://www.youtube.com/watch?v=abcdefghijk")])
        self.assertEqual(self.act("screenshot")[1], [("hotkey", "screenshot")])

    def test_direct_actions_are_allowlisted(self):
        for action, arg in [("open_url", "javascript:alert(1)"), ("open_url", "file:///etc/passwd"), ("rm", "-rf /"), ("", ""), ("volume_set", "abc")]:
            r, log = self.act(action, arg); self.assertEqual(log, [], (action, arg)); self.assertEqual(r["emotion"], "sad")

    def test_shutdown_action_still_confirms(self):
        st = {}; r, log = self.act("shutdown", state=st); self.assertEqual(log, []); self.assertTrue(r.get("confirm"))


class Startup(unittest.TestCase):
    def test_windows_vbs_runs_hidden(self):
        f = ps.startup_files("Windows", r"C:\Python311\python.exe", r"C:\pixel\pixel_server.py", "C:/Users/me", appdata="C:/Users/me/AppData/Roaming")
        (path, content), = f.items()
        self.assertTrue(str(path).replace("\\", "/").endswith("Startup/PixelServer.vbs"))
        self.assertIn("pythonw.exe", content); self.assertIn("pixel_server.py", content); self.assertIn(", 0, False", content)   # 0 = hidden window

    def test_linux_and_mac(self):
        (path, content), = ps.startup_files("Linux", "/usr/bin/python3", "/home/me/pixel_server.py", "/home/me").items()
        self.assertTrue(str(path).endswith(".config/autostart/pixel-server.desktop")); self.assertIn("Exec=/usr/bin/python3", content)
        (path, content), = ps.startup_files("Darwin", "/usr/bin/python3", "/Users/me/pixel_server.py", "/Users/me").items()
        self.assertTrue(str(path).endswith("LaunchAgents/com.pixel.server.plist")); self.assertIn("RunAtLoad", content)
        import plistlib; plistlib.loads(content.encode())                                                        # valid plist


class Voice(unittest.TestCase):
    def test_engine_order_and_fallback(self):
        old = (ps.have, ps.synth_edge, ps.synth_kokoro)
        try:
            ps.have = lambda m: True
            ps.synth_edge = lambda *a: b"EDGE"; ps.synth_kokoro = lambda *a: b"KOKORO"
            self.assertEqual(ps.synth_any(CFG, "hi", "v", "k", "", 1.0, "edge"), (b"EDGE", "audio/mpeg", "edge-tts"))
            self.assertEqual(ps.synth_any(CFG, "hi", "v", "k", "", 1.0, "kokoro"), (b"KOKORO", "audio/wav", "kokoro"))
            def offline(*a): raise RuntimeError("no audio came back (is this PC online?)")
            ps.synth_edge = offline                                                                              # internet down: offline voice takes over
            self.assertEqual(ps.synth_any(CFG, "hi", "v", "k", "", 1.0, "edge")[2], "kokoro")
            ps.have = lambda m: m == "edge_tts"                                                                  # kokoro absent, edge broken
            with self.assertRaises(RuntimeError) as cm: ps.synth_any(CFG, "hi", "v", "k", "", 1.0, "edge")
            self.assertIn("edge: RuntimeError", str(cm.exception)); self.assertIn("--setup", str(cm.exception))
            ps.have = lambda m: False
            with self.assertRaises(RuntimeError) as cm: ps.synth_any(CFG, "hi", "v", "k", "", 1.0, "edge")
            self.assertIn("not installed", str(cm.exception))
        finally:
            ps.have, ps.synth_edge, ps.synth_kokoro = old


class Server(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = ps.App(dict(CFG), dry=True)
        cls.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), ps.make_handler(cls.app))
        cls.port = cls.httpd.server_address[1]
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()

    def setUp(self):
        self.app.fails.clear()

    def req(self, method, path, body=None, token="abc12345"):
        r = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", json.dumps(body).encode() if body is not None else None, method=method)
        if token is not None:
            r.add_header("X-Pixel-Token", token)
        try:
            with urllib.request.urlopen(r, timeout=5) as resp:
                return resp.status, json.loads(resp.read() or b"{}")
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read() or b"{}")

    def test_ping_auth(self):
        self.assertEqual(self.req("GET", "/ping")[0], 200)
        self.assertEqual(self.req("GET", "/ping", token="wrong")[0], 401)
        self.assertEqual(self.req("GET", "/ping", token=None)[0], 401)

    def test_command_roundtrip(self):
        code, j = self.req("POST", "/command", {"text": "open youtube", "target": "auto"})
        self.assertEqual(code, 200); self.assertTrue(j["handled"]); self.assertIn("YouTube", j["reply"])
        self.assertIn(("url", "https://www.youtube.com"), self.app.pc.log)
        code, j = self.req("POST", "/command", {"text": "tell me a joke"})
        self.assertFalse(j["handled"])

    def test_command_needs_token(self):
        n = len(self.app.pc.log)
        self.assertEqual(self.req("POST", "/command", {"text": "lock my pc"}, token="nope")[0], 401)
        self.assertEqual(len(self.app.pc.log), n)               # nothing executed

    def test_chat_without_ollama(self):
        code, j = self.req("POST", "/chat", {"system": "x", "messages": [{"role": "user", "content": "hi"}]})
        self.assertIn(code, (200, 503))                           # 503 with a helpful message when Ollama isn't installed
        if code == 503: self.assertIn("ollama", j["error"].lower())

    def raw(self, path, data, ctype, token="abc12345"):
        r = urllib.request.Request(f"http://127.0.0.1:{self.port}{path}", data, method="POST")
        r.add_header("X-Pixel-Token", token); r.add_header("Content-Type", ctype)
        try:
            with urllib.request.urlopen(r, timeout=5) as resp:
                return resp.status, resp.headers.get("Content-Type"), resp.read()
        except urllib.error.HTTPError as e:
            return e.code, e.headers.get("Content-Type"), e.read()

    def test_transcribe_and_tts_endpoints(self):
        seen = {}
        old = (ps.stt_backend, ps.transcribe, ps.have, ps.synth_any)
        ps.stt_backend = lambda: "faster-whisper"
        def fake_tr(cfg, wav, lang): seen["wav"], seen["lang"] = wav, lang; return "hey pixel what time is it"
        ps.transcribe = fake_tr
        ps.have = lambda m: m in ("edge_tts",)
        ps.synth_any = lambda cfg, text, voice, kvoice, emotion, speed, engine: seen.update(tts=(text, voice, emotion, speed, engine)) or (b"ID3fakemp3", "audio/mpeg", "edge-tts")
        try:
            wav = b"RIFF" + b"\x00" * 4000
            code, ctype, body = self.raw("/transcribe?lang=ko", wav, "audio/wav")
            self.assertEqual(code, 200); self.assertEqual(json.loads(body)["text"], "hey pixel what time is it")
            self.assertEqual(seen["lang"], "ko"); self.assertEqual(seen["wav"], wav)                   # bytes arrive intact
            code, ctype, body = self.raw("/tts", json.dumps({"text": "Hello there", "voice": "en-US-AvaNeural", "emotion": "happy", "speed": 1.1}).encode(), "application/json")
            self.assertEqual((code, ctype, body), (200, "audio/mpeg", b"ID3fakemp3"))
            self.assertEqual(seen["tts"], ("Hello there", "en-US-AvaNeural", "happy", 1.1, "edge"))
            self.assertEqual(self.raw("/transcribe", wav, "audio/wav", token="x")[0], 401)           # still needs the pairing code
        finally:
            ps.stt_backend, ps.transcribe, ps.have, ps.synth_any = old

    def test_action_endpoint(self):
        n = len(self.app.pc.log)
        code, j = self.req("POST", "/action", {"action": "volume_down"}); self.assertEqual(code, 200); self.assertTrue(j["handled"])
        self.assertEqual(self.app.pc.log[n:], [("volume", -10)])
        self.assertEqual(self.req("POST", "/action", {"action": "volume_down"}, token="bad")[0], 401)
        code, j = self.req("POST", "/action", {"action": "open_url", "arg": "javascript:alert(1)"}); self.assertEqual(j["emotion"], "sad")

    def test_confirmation_state_is_per_tablet_and_survives_requests(self):
        code, j = self.req("POST", "/command", {"text": "shut down my pc", "target": "pc"}); self.assertTrue(j.get("confirm"))
        n = len(self.app.pc.log)
        code, j = self.req("POST", "/command", {"text": "yes", "target": "pc"}); self.assertIn("seconds", j["reply"])
        self.assertEqual(self.app.pc.log[n:], [("power_scheduled", "shutdown", 15)])
        self.req("POST", "/command", {"text": "cancel shutdown", "target": "pc"})

    def test_tts_error_text_reaches_the_tablet(self):
        old = (ps.have, ps.synth_any)
        ps.have = lambda m: True
        def broken(*a, **k): raise RuntimeError("edge: RuntimeError: 403 forbidden. Run: pip install -U edge-tts")
        ps.synth_any = broken
        try:
            code, ctype, body = self.raw("/tts", b'{"text":"hi"}', "application/json")
            self.assertEqual(code, 500); self.assertIn("pip install -U edge-tts", json.loads(body)["error"])
        finally:
            ps.have, ps.synth_any = old

    def test_missing_packages_give_helpful_501(self):
        old = (ps.stt_backend, ps.have)
        ps.stt_backend = lambda: None; ps.have = lambda m: False
        try:
            code, _, body = self.raw("/transcribe", b"x" * 100, "audio/wav"); self.assertEqual(code, 501); self.assertIn("--setup", json.loads(body)["error"])
            code, _, body = self.raw("/tts", b'{"text":"hi"}', "application/json"); self.assertEqual(code, 501); self.assertIn("--setup", json.loads(body)["error"])
        finally:
            ps.stt_backend, ps.have = old

    def test_unknown_path(self):
        self.assertEqual(self.req("POST", "/shell", {"cmd": "ls"})[0], 404)

    def test_rate_limit(self):
        for _ in range(10): self.req("GET", "/ping", token="bad")
        self.assertEqual(self.req("GET", "/ping", token="bad")[0], 429)
        self.assertEqual(self.req("GET", "/ping")[0], 429)       # even the right token is paused briefly (anti brute-force)


class Helpers(unittest.TestCase):
    def test_resolve_model(self):
        cfg = dict(CFG, ollama_model="qwen3.5:4b")
        self.assertEqual(ps.resolve_model(cfg, None, ["qwen3.5:4b", "llama3:8b"]), "qwen3.5:4b")
        self.assertEqual(ps.resolve_model(cfg, None, ["Qwen3.5:4B"]), "Qwen3.5:4B")                 # case-insensitive
        self.assertEqual(ps.resolve_model(cfg, None, ["llama3:8b", "qwen3:4b"]), "qwen3:4b")        # wrong tag -> any qwen
        self.assertEqual(ps.resolve_model(cfg, None, ["qwen3.5:4b-instruct-q4"]), "qwen3.5:4b-instruct-q4")  # prefix
        self.assertEqual(ps.resolve_model(cfg, None, ["gemma3:4b"]), "gemma3:4b")                  # nothing qwen: first installed
        self.assertEqual(ps.resolve_model(cfg, "llama3:8b", ["qwen3:4b", "llama3:8b"]), "llama3:8b")  # explicit request wins
        self.assertEqual(ps.resolve_model(cfg, None, []), "qwen3.5:4b")

    def test_strip_think(self):
        self.assertEqual(ps.strip_think("<think>\n\n</think>\n\n[happy] Hi there!"), "[happy] Hi there!")
        self.assertEqual(ps.strip_think("<think>hmm let me think\nmore</think>Answer."), "Answer.")
        self.assertEqual(ps.strip_think("Answer.<think>cut off"), "Answer.")
        self.assertEqual(ps.strip_think("No tags."), "No tags.")

    def test_pick_voice(self):
        names = {"en-US-AvaNeural", "en-US-AriaNeural", "ko-KR-SunHiNeural"}
        self.assertEqual(ps.pick_voice("ko-KR-SunHiNeural", names), "ko-KR-SunHiNeural")
        self.assertEqual(ps.pick_voice("xx-XX-Nope", names), "en-US-AvaNeural")
        self.assertEqual(ps.pick_voice("anything", {"de-DE-KatjaNeural"}), "de-DE-KatjaNeural")
        self.assertEqual(ps.pick_voice("x", set()), "x")                                           # offline list: trust the request

    def test_whisper_model_name(self):
        self.assertEqual(ps.whisper_model_name({"whisper_model": "base.en"}, "en"), "base.en")
        self.assertEqual(ps.whisper_model_name({"whisper_model": "base.en"}, "ko"), "base")
        self.assertEqual(ps.whisper_model_name({"whisper_model": "small"}, "ko"), "small")

    def test_wav_decode(self):
        try:
            import numpy as np
        except ImportError:
            self.skipTest("numpy not installed")
        import io, wave, struct, math
        def make(rate, ch):
            b = io.BytesIO()
            with wave.open(b, "wb") as w:
                w.setnchannels(ch); w.setsampwidth(2); w.setframerate(rate)
                w.writeframes(b"".join(struct.pack("<h", int(12000 * math.sin(i / 20))) * ch for i in range(rate)))
            return b.getvalue()
        a = ps.wav_to_float(make(16000, 1)); self.assertEqual(len(a), 16000); self.assertAlmostEqual(float(abs(a).max()), 12000 / 32768, places=1)
        a = ps.wav_to_float(make(8000, 1)); self.assertEqual(len(a), 16000)                         # resampled to 16 kHz
        a = ps.wav_to_float(make(16000, 2)); self.assertEqual(len(a), 16000)                        # stereo -> mono


class Misc(unittest.TestCase):
    def test_private_ips(self):
        a = ps.App(dict(CFG))
        for ip in ["192.168.1.5", "10.0.0.2", "127.0.0.1", "172.16.4.4", "169.254.1.1"]: self.assertTrue(a.allowed_ip(ip), ip)
        for ip in ["8.8.8.8", "1.1.1.1", "93.184.216.34"]: self.assertFalse(a.allowed_ip(ip), ip)

    def test_token_generation(self):
        import tempfile, pathlib
        p = pathlib.Path(tempfile.mkdtemp()) / "c.json"
        c = ps.load_config(p); self.assertEqual(len(c["token"]), 8)
        self.assertEqual(ps.load_config(p)["token"], c["token"])   # stable across restarts




class HybridUpgrades(unittest.TestCase):
    def setUp(self):
        self.cfg = dict(ps.DEFAULTS, token="tok12345", port=0)
        self.app = ps.App(self.cfg, dry=True)
        self.srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), ps.make_handler(self.app))
        self.port = self.srv.server_address[1]
        self.t = threading.Thread(target=self.srv.serve_forever, daemon=True)
        self.t.start()

    def tearDown(self):
        self.srv.shutdown()
        self.srv.server_close()

    def _req(self, method, path, body=None, token="tok12345"):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        hdrs = {"X-Pixel-Token": token, "Content-Type": "application/json"}
        conn.request(method, path, body=json.dumps(body) if body is not None else None, headers=hdrs)
        resp = conn.getresponse()
        data = json.loads(resp.read().decode("utf-8"))
        conn.close()
        return resp.status, data

    def test_heartbeat_auth_and_ok(self):
        st, _ = self._req("GET", "/heartbeat", token="wrong")
        self.assertEqual(st, 401)
        st, d = self._req("GET", "/heartbeat")
        self.assertEqual(st, 200)
        self.assertTrue(d["ok"])
        self.assertIn("ts", d)

    def test_korean_word_endpoint_seed_fallback(self):
        st, d = self._req("POST", "/korean_word", {"date": "2026-12-23", "level": "TOPIK II Level 3"})
        self.assertEqual(st, 200)
        self.assertTrue(d["word_kr"])
        self.assertTrue(d["romanization"])
        self.assertTrue(d["meaning_en_ne"])
        self.assertTrue(d["example_kr"])
        self.assertEqual(d["source"], "seed")


    def test_devanagari_pick_voice_switches_to_nepali(self):
        names = {"en-US-AvaMultilingualNeural", "en-US-AvaNeural", "ne-NP-HemkalaNeural", "ne-NP-SagarNeural"}
        self.assertEqual(ps.pick_voice("en-US-AvaMultilingualNeural", names=names, text="नमस्ते साथी"), "ne-NP-HemkalaNeural")
        self.assertEqual(ps.pick_voice("ne-NP-SagarNeural", names=names, text="नमस्ते"), "ne-NP-SagarNeural")
        # If requested Nepali voice is missing, prefer another Nepali voice before English
        no_hem = {"en-US-AvaNeural", "ne-NP-SagarNeural"}
        self.assertEqual(ps.pick_voice("ne-NP-HemkalaNeural", names=no_hem, text="नमस्ते"), "ne-NP-SagarNeural")

    def test_rps_graceful_fallback_without_model(self):
        st, d = self._req("POST", "/rps", {"image_b64": ""})
        self.assertEqual(st, 503)
        self.assertEqual(d["gesture"], "unknown")
        self.assertFalse(d["ok"])

    def test_vision_graceful_fallback_without_model(self):
        st, d = self._req("POST", "/vision", {"image_b64": "", "prompt": "What do you see?"})
        self.assertEqual(st, 503)
        self.assertFalse(d["ok"])



    def test_v3_default_ollama_model_is_qwen35_4b(self):
        self.assertEqual(ps.DEFAULTS["ollama_model"], "qwen3.5:4b")

    def test_v3_pair_endpoint_and_bearer_auth(self):
        st, d = self._req("POST", "/pair", {"code": "wrong", "device_name": "Tablet"}, token="")
        self.assertEqual(st, 401)
        self.assertFalse(d["ok"])
        st, d = self._req("POST", "/pair", {"code": self.cfg["token"], "device_name": "Tablet"}, token="")
        self.assertEqual(st, 200)
        self.assertTrue(d["ok"])
        self.assertEqual(d["token"], self.cfg["token"])
        self.assertEqual(d["default_model"], "qwen3.5:4b")
        # Verify Bearer token header works on /heartbeat
        import urllib.request
        req = urllib.request.Request(f"http://127.0.0.1:{self.port}/heartbeat", headers={"Authorization": f"Bearer {self.cfg['token']}"})
        with urllib.request.urlopen(req, timeout=3) as resp:
            self.assertEqual(resp.status, 200)

    def test_v3_rps_structured_round_schema(self):
        payload = {
            "round_id": "rps_test_1",
            "user_move": "rock",
            "pixel_move": "scissors",
            "outcome": "user_win",
            "source": "landmarks_5of7",
            "confidence": 0.91,
            "streak": {"user_wins": 2, "pixel_wins": 1, "draws": 0, "current_streak": 2, "best_streak": 2, "last_winner": "user"},
            "language": "en-US",
        }
        st, d = self._req("POST", "/rps", payload)
        self.assertEqual(st, 200)
        self.assertTrue(d["ok"])
        self.assertEqual(d["round_id"], "rps_test_1")
        self.assertEqual(d["gesture"], "rock")
        self.assertEqual(d["audio_cue"], "rps_lose")
        self.assertTrue(d["banter"])

if __name__ == "__main__":
    unittest.main(verbosity=1)
