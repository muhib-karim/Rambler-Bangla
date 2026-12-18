#!/usr/bin/env python3
"""Cloud Android 15 KVM E2E verification for Offline Voice v2 & On-Device Bangla AI (#191)."""
import argparse, os, pathlib, re, shlex, sys, time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adb_e2e_common as common  # noqa: E402
from adb_e2e_common import compute_crop_diff, parse_meminfo_total_pss_kb  # noqa: E402

PKG = os.environ.get("PACKAGE_NAME", common.PKG)
MAX_PSS_KB = 512_000
REMOVED_PACK_PAT = re.compile(r"Shobdo Sense|Parakeet|SenseVoice|Whisper Base", re.I)
OFFLINE_OVERLAY_RE = re.compile(r"Listening offline|Formatting locally|Cancel offline dictation|Download Model|Open Hex voice menu|Configure offline translation|Offline dictation", re.I)
MIC_ICON_DESC_RE = re.compile(r"^(Use voice typing|Voice input|Voice typing)$", re.I)

def find_nav_bar_top(nodes: list[dict], screen_h: int) -> int:
    min_y = int(screen_h * 0.85)
    tops = [n["b"][1] for n in nodes if n["b"][1] >= min_y and n["b"][3] > n["b"][1] and (n.get("pkg") or "") == "com.android.systemui"
            and ("navigation" in (r := n.get("res") or "") or "navbar" in r or r.endswith((":id/back", ":id/home", ":id/recent_apps")) or (n.get("desc") or "").lower() in ("back", "home", "overview", "recents"))]
    return min(tops) if tops else max(0, screen_h - 120)

def assert_no_navbar_overlap(nodes: list[dict], screen_h: int, pkg: str = PKG) -> tuple[int, list[dict]]:
    nav_top = find_nav_bar_top(nodes, screen_h)
    overlaps = [{"label": lbl, "bounds": list(n["b"]), "nav_top": nav_top} for n in nodes
                if n.get("pkg") == pkg and n.get("w", 0) > 0 and n.get("h", 0) > 0
                and OFFLINE_OVERLAY_RE.search(lbl := f"{n.get('text') or ''} {n.get('desc') or ''}".strip()) and n["b"][3] > nav_top + 4]
    return nav_top, overlaps

class OfflineVoiceAiDriver:
    def __init__(self, out_dir: str, pkg: str = PKG) -> None:
        self.out_dir, self.pkg, self.step = os.path.abspath(out_dir), pkg, 0
        self.screens_dir = os.path.join(self.out_dir, "screenshots")
        os.makedirs(self.screens_dir, exist_ok=True)
        self.results = {"package": pkg, "passed": False, "checks": {}, "screenshots": [], "errors": []}
        self.screen_w, self.screen_h = common.get_screen_size()

    def log(self, msg: str) -> None: common.log(msg, out_dir=self.out_dir, console_prefix="[offline-voice-ai-e2e] ")
    def adb(self, args: str, timeout: int = 45) -> str:
        rc, out, err = common.sh_raw(f"adb {args}", timeout=timeout)
        if rc != 0 and err.strip(): self.log(f"adb rc={rc}: {args} -> {err.strip()[:200]}")
        return out

    def snap(self, name: str) -> tuple[str, list[dict]]:
        self.step += 1; fname = f"{self.step:02d}-{name}.png"
        png = os.path.join(self.screens_dir, fname); common.sh_raw(f"adb exec-out screencap -p > {shlex.quote(png)}", timeout=25)
        self.results["screenshots"].append(fname)
        return png, common.parse_nodes(common.dump_uiautomator_xml(remote="/sdcard/ov_dump.xml", adb_fn=self.adb))

    def tap(self, x: int, y: int, wait: float = 1.1) -> None: common.tap(x, y, wait=wait, adb_fn=self.adb)
    def tap_node(self, node: dict, wait: float = 1.1) -> None: self.tap(node["cx"], node["cy"], wait=wait)
    def swipe(self, x1, y1, x2, y2, dur=320, wait=0.9) -> None: common.fast_drag(x1, y1, x2, y2, duration_ms=dur, wait=wait, adb_fn=self.adb)
    def press_back(self, wait: float = 1.0) -> None: common.press_back(wait=wait, adb_fn=self.adb)
    def fail(self, msg: str) -> None: self.results["errors"].append(msg); self.log(f"FAIL: {msg}"); raise RuntimeError(msg)

    def scroll_find(self, pattern: str, label: str, max_scrolls: int = 6, pkg: str | None = None):
        return common.scroll_find(lambda n, _a: self.snap(n)[1], lambda: self.swipe(self.screen_w // 2, int(self.screen_h * 0.78), self.screen_w // 2, int(self.screen_h * 0.28)),
                                  pattern, label, max_scrolls=max_scrolls, pkg=pkg)

    def enable_ime_and_grant_mic(self) -> str:
        ime_id = common.wait_and_enable_ime(self.pkg, retries=10, interval=2.0, clear_logcat=False) or self.fail(f"No IME registered for {self.pkg}")
        self.adb(f"shell pm grant {self.pkg} android.permission.RECORD_AUDIO")
        self.results["checks"].update({"ime_id": ime_id, "mic_permission_granted": True}); return ime_id

    def launch_gboard_home(self, snap_label: str = "gboard-home") -> list[dict]:
        return common.launch_gboard_home(self.pkg, lambda n, _a: self.snap(n)[1], label=snap_label, ready_re=r"^Voice typing$|^Languages$|^Patches$",
                                         onboard_re=r"^(Done|Skip|Get started|Continue|Allow|Next|While using the app)$", adb_fn=self.adb, tap_fn=lambda b, _l: self.tap_node(b, wait=1.5), sleep_s=2.4)

    def select_voice_mode(self, mode_regex: str, radio_name: str) -> list[dict]:
        self.launch_gboard_home("gboard-home")
        vt_row, _ = self.scroll_find(r"^Voice typing$", "find-voice-typing", max_scrolls=5)
        self.tap_node(vt_row or self.fail("'Voice typing' row missing in Gboard Settings"), wait=1.4)
        vt_nodes = self.snap("voice-typing-selector")[1]
        if common.find_node(vt_nodes, r"Coming soon"): self.fail("Unexpected 'Coming soon' text still shown inside Voice typing selector")
        self.tap_node(common.find_node(vt_nodes, mode_regex) or self.fail(f"Voice typing option {mode_regex!r} missing"), wait=1.0)
        after = self.snap(f"voice-mode-{radio_name}")[1]
        radio = next((n for n in after if n["cls"].endswith("RadioButton") and re.search(mode_regex, n["text"] or "", re.I)), None)
        if not radio or not radio.get("checked"): self.fail(f"RadioButton for {radio_name} did not become checked after tap: {radio!r}")
        return after

    def launch_rambler_hub(self, snap_label: str = "rambler-hub") -> list[dict]:
        out, ns = common.launch_rambler_hub(self.pkg, lambda n, _a: self.snap(n)[1], label=snap_label, adb_fn=self.adb, sleep_s=2.2)
        if "SecurityException" in out or "Permission Denial" in out:
            for pat, lbl, w in ((r"^Patches$", "fallback-find-patches", 1.4), (r"Rambler & Voice", "fallback-rambler-voice", 1.4), (r"Rambler Bangla & Voice", "fallback-rambler-hub", 1.8)):
                if not (row := self.scroll_find(pat, lbl, max_scrolls=5)[0]): break
                self.tap_node(row, wait=w)
            ns = self.snap(snap_label)[1]
        return ns

    def open_hub_section(self, pattern: str, label: str, *, wait: float = 1.4, reject_coming_soon: bool = False) -> tuple[dict, list[dict]]:
        self.launch_rambler_hub(f"hub-{label}")
        row, hub_nodes = self.scroll_find(pattern, f"find-{label}", max_scrolls=5, pkg=self.pkg)
        if not row: self.fail(f"{pattern!r} row missing on Rambler Hub")
        if reject_coming_soon and common.find_node(hub_nodes, r"Coming soon", pkg=self.pkg): self.fail(f"{pattern!r} row still shows 'Coming soon'")
        self.tap_node(row, wait=wait); return row, self.snap(label)[1]

    def inflate_normal_keyboard(self, label: str) -> tuple[str, list[dict], dict]:
        for _ in range(2):
            cur = self.snap(f"{label}-precheck")[1]
            if (tb := common.find_node(cur, common.TOOLBAR_DESC_RE, ("desc",), self.pkg)):
                self.tap(*common.toolbar_button_center(tb["b"], tb["h"] > tb["w"], "keyboard"), wait=1.1)
            elif (orb := common.find_node(cur, common.ORB_DESC_RE, ("desc",), self.pkg)):
                common.radial_wheel_gesture(orb["cx"], orb["cy"], orb["cx"], orb["cy"] + max(160, int(round(orb["w"] * 1.15))), hold_secs=0.45); time.sleep(1.2)
            else: break
        if not common.open_text_field(pkg=self.pkg, attempts=8, sleep_s=2.2, clear_task=True, tap_wait=1.8, snap_fn=lambda n: self.snap(f"{label}-{n}")[1]):
            self.fail("Could not locate EditText field to inflate IME")
        png, kb_nodes = self.snap(label)
        if (keys := common.count_qwerty_keys(kb_nodes, pkg=self.pkg)) < 15: self.fail(f"Expected full keyboard (>=15 QWERTY keys) for {label}, got {keys}")
        mic_btn = common.find_node(kb_nodes, MIC_ICON_DESC_RE.pattern, ("desc", "text"), self.pkg)
        if not mic_btn:
            cands = [n for n in kb_nodes if n["pkg"] == self.pkg and n.get("clickable") and n["w"] > 20 and n["h"] > 20 and n["b"][0] >= int(self.screen_w * 0.78) and n["b"][1] <= int(self.screen_h * 0.72)]
            mic_btn = max(cands, key=lambda n: (n["cx"], -n["cy"])) if cands else None
        return png, kb_nodes, (mic_btn or self.fail(f"Could not find keyboard voice mic button on {label}"))

    def verify_offline_studio_and_download_shobdo(self) -> None:
        _, top_nodes = self.open_hub_section(r"^Offline Voice Studio$", "offline-studio-top", wait=2.2, reject_coming_soon=True)
        texts: list[str] = []
        for idx in range(4):
            cur = top_nodes if idx == 0 else self.snap(f"offline-studio-scroll-{idx}")[1]
            texts.extend(t for n in cur if n["pkg"] == self.pkg and (t := (n["text"] or n["desc"] or "").strip()))
            if common.find_node(cur, r"Offline translation packs", pkg=self.pkg): break
            self.swipe(self.screen_w // 2, int(self.screen_h * 0.76), self.screen_w // 2, int(self.screen_h * 0.34))
        joined = "\n".join(texts)
        for bad, msg in (("Voice typing mode", "Redundant 'Voice typing mode' 3-way selector reappeared in Offline Voice Studio"),
                         ("ortVersion", "Raw JSON 'Offline Native Runtime Status' dialog text appeared in Studio"), ("nativeLoaded", "Raw JSON 'Offline Native Runtime Status' dialog text appeared in Studio")):
            if bad in joined: self.fail(msg)
        for req, msg in ((("Native runtime ready", "Yes"), "Offline Studio Readiness card missing 'Native runtime ready: Yes'"),
                         (("Granted",), "Offline Studio Readiness card did not show Microphone permission Granted"),
                         (("Shobdo Ear FC22", "Whisper Tiny INT8"), "Expected 2 visible ASR packs (Shobdo Ear FC22 + Whisper Tiny INT8) in Studio")):
            if any(r not in joined for r in req): self.fail(msg)
        if REMOVED_PACK_PAT.search(joined): self.fail(f"Removed legacy model packs still visible in Studio: {REMOVED_PACK_PAT.findall(joined)}")
        self.results["checks"].update({"studio_clean_2_pack_catalog": True, "native_runtime_ready": True})

        shobdo_row, st_nodes = self.scroll_find(r"Shobdo Ear FC22", "find-shobdo-get", max_scrolls=3, pkg=self.pkg)
        if not shobdo_row:
            self.open_hub_section(r"^Offline Voice Studio$", "offline-studio-retry", wait=1.8)
            shobdo_row, st_nodes = self.scroll_find(r"Shobdo Ear FC22", "find-shobdo-get2", max_scrolls=3, pkg=self.pkg)
        shobdo_row = shobdo_row or self.fail("Shobdo Ear FC22 row not found for download")
        if not common.find_node(st_nodes, r"Installed \(1\)|Shobdo Ear FC22, installed", ("text", "desc"), pkg=self.pkg):
            self.log("Starting Shobdo Ear FC22 (23.3 MB) download in Offline Voice Studio...")
            self.tap_node(shobdo_row, wait=2.0); deadline = time.time() + 180.0
            while time.time() < deadline:
                if common.find_node(self.snap("studio-download-poll")[1], r"Installed \(1\)|Shobdo Ear FC22, installed|1 of 2 ASR pack\(s\) ready", ("text", "desc"), pkg=self.pkg): break
                time.sleep(4.0)
            else: self.fail("Shobdo Ear FC22 did not reach Installed state within 180s")
        self.snap("offline-studio-shobdo-installed"); self.results["checks"]["shobdo_ear_downloaded"] = True

    def verify_offline_normal_and_floating_ui(self) -> None:
        _, _, mic_btn = self.inflate_normal_keyboard("offline-normal-ready"); time.sleep(1.5)
        self.tap_node(mic_btn, wait=1.1); listen_nodes = self.snap("offline-normal-listening")[1]
        nav_top, overlaps = assert_no_navbar_overlap(listen_nodes, self.screen_h, self.pkg)
        self.results["checks"].update({"nav_bar_top_px": nav_top, "offline_navbar_overlaps": overlaps})
        if overlaps: self.fail(f"Offline voice overlay overlapped bottom nav bar: {overlaps}")
        header_hit = common.find_node(listen_nodes, OFFLINE_OVERLAY_RE.pattern, ("text", "desc"), self.pkg)
        self.results["checks"]["offline_header_host_rendered"] = bool(header_hit)
        if not header_hit: self.fail("Normal keyboard Offline Voice header host did not render after tapping mic")
        self.results["checks"]["offline_voice_process_seen"] = (f"{self.pkg}:offline_voice" in self.adb("shell ps -A"))
        self.tap_node(common.find_node(listen_nodes, r"Cancel offline dictation", ("desc",), self.pkg) or mic_btn, wait=0.9)
        more_btn = common.find_node(self.snap("before-features-menu")[1], r"open features menu", ("desc", "text"), self.pkg) or self.fail("'open features menu' not found")
        self.tap_node(more_btn, wait=1.2)
        vt_ap = common.find_node(self.snap("features-menu-offline")[1], r"^Voice Toolbar$", pkg=self.pkg)
        for _ in range(3):
            if vt_ap: break
            self.swipe(self.screen_w // 2, int(self.screen_h * 0.85), self.screen_w // 2, int(self.screen_h * 0.62), 300, 0.9)
            vt_ap = common.find_node(self.snap("features-menu-offline-scroll")[1], r"^Voice Toolbar$", pkg=self.pkg)
        self.tap_node(vt_ap or self.fail("'Voice Toolbar' access point not found in 4-square menu"), wait=1.4)
        toolbar = common.find_node(self.snap("offline-floating-toolbar")[1], common.TOOLBAR_DESC_RE, ("desc",), self.pkg) or self.fail("Floating Voice Toolbar did not appear in Offline mode")
        tb_vert = toolbar["h"] > toolbar["w"]; mx, my = common.toolbar_button_center(toolbar["b"], tb_vert, "mic")
        self.tap(mx, my, wait=0.9); self.snap("offline-floating-toolbar-listening"); self.tap(mx, my, wait=0.8)
        self.tap(*common.toolbar_button_center(toolbar["b"], tb_vert, "shrink"), wait=0.8)
        orb = common.find_node(self.snap("offline-circular-orb")[1], common.ORB_DESC_RE, ("desc",), self.pkg) or self.fail("Circular Rambler+ Orb did not appear")
        self.tap_node(orb, wait=0.9); self.snap("offline-orb-listening"); self.tap_node(orb, wait=0.8)
        common.radial_wheel_gesture(orb["cx"], orb["cy"], orb["cx"], orb["cy"] + max(160, int(round(orb["w"] * 1.15))), hold_secs=0.45)
        time.sleep(1.3); self.snap("offline-restored-full-keyboard"); self.results["checks"]["offline_floating_and_orb_verified"] = True

    def verify_bangla_ai_section(self) -> None:
        _, ai_nodes = self.open_hub_section(r"^On-Device Bangla AI$", "bangla-ai-default-off", wait=1.4)
        if not common.find_node(ai_nodes, r"100% Local On-Device Bangla AI", pkg=self.pkg): self.fail("Bangla AI privacy header card missing")
        if (checked := [n for n in ai_nodes if n["pkg"] == self.pkg and n["cls"].endswith("Switch") and n.get("checked")]):
            self.fail(f"Expected all Bangla AI toggles OFF by default, found {len(checked)} checked")
        if common.find_node(ai_nodes, r"Offline Bangla Rewrite & Summarize", pkg=self.pkg):
            self.open_hub_section(r"^On-Device Bangla AI$", "bangla-ai-reopen", wait=1.2)
            if (rw := common.find_node(self.snap("bangla-ai-reopen-2")[1], r"Offline Bangla Rewrite & Summarize", pkg=self.pkg)): self.tap_node(rw, wait=1.0)
        sl_row, _ = self.scroll_find(r"Personal Writing-Style Learning", "find-style-learning-toggle", max_scrolls=4, pkg=self.pkg)
        self.tap_node(sl_row or self.fail("'Personal Writing-Style Learning' toggle missing"), wait=1.0); self.snap("bangla-ai-enabled")
        view_btn, _ = self.scroll_find(r"View & remove phrases", "find-view-phrases", max_scrolls=3, pkg=self.pkg)
        self.tap_node(view_btn or self.fail("'View & remove phrases' button missing in Bangla AI section"), wait=1.0)
        dlg_nodes = self.snap("bangla-ai-phrases-dialog")[1]
        if not common.find_node(dlg_nodes, r"Learned phrases|No promoted phrases"): self.fail("Learned phrases inspector dialog did not open")
        self.tap_node(c, wait=0.8) if (c := common.find_node(dlg_nodes, r"^Close$")) else self.press_back()
        self.open_hub_section(r"^On-Device Bangla AI$", "bangla-ai-cleanup", wait=1.2)
        if (rb := self.scroll_find(r"Reset writing profile", "find-reset-profile", max_scrolls=4, pkg=self.pkg)[0]):
            self.tap_node(rb, wait=1.0)
            if (confirm := common.find_node(self.snap("bangla-ai-reset-confirm")[1], r"^Reset$")): self.tap_node(confirm, wait=0.9)
        self.results["checks"]["bangla_ai_default_off_and_inspector_ok"] = True

    def run(self) -> int:
        try:
            self.adb("logcat -c"); self.enable_ime_and_grant_mic(); self.select_voice_mode(r"^Offline$", "offline")
            off_png, _, off_mic = self.inflate_normal_keyboard("ime-offline-mic-icon")
            self.results["checks"]["offline_mic_bounds"] = list(off_mic["b"])
            self.verify_offline_studio_and_download_shobdo(); self.verify_offline_normal_and_floating_ui(); self.verify_bangla_ai_section()
            self.select_voice_mode(r"^Rambler(?:\+)?$", "rambler-plus")
            rp_png, _, rp_mic = self.inflate_normal_keyboard("ime-rambler-plus-mic-icon")
            self.results["checks"]["rambler_plus_mic_bounds"] = list(rp_mic["b"])
            box = (min(off_mic["b"][0], rp_mic["b"][0]), min(off_mic["b"][1], rp_mic["b"][1]), max(off_mic["b"][2], rp_mic["b"][2]), max(off_mic["b"][3], rp_mic["b"][3]))
            self.results["checks"]["mic_icon_pixel_diff"] = diff = compute_crop_diff(off_png, rp_png, box)
            if diff["changed_pixels"] <= 0 or diff["mean_abs_delta"] < 1.5: self.fail(f"Keyboard mic icon did not visibly change between Offline and Rambler+: {diff}")
            mem = self.adb(f"shell dumpsys meminfo {self.pkg}"); pathlib.Path(self.out_dir, "meminfo.txt").write_text(mem, encoding="utf-8")
            self.results["checks"]["total_pss_kb"] = pss = parse_meminfo_total_pss_kb(mem)
            if pss is None or pss > MAX_PSS_KB: self.fail(f"TOTAL PSS {pss} KB invalid or exceeds {MAX_PSS_KB} KB")
            self.results["passed"] = True
        except Exception as exc:
            self.log(f"E2E error: {exc!r}")
            if str(exc) not in self.results["errors"]: self.results["errors"].append(str(exc))
        finally:
            lc = self.adb("logcat -d -t 8000 -v threadtime", timeout=30); pathlib.Path(self.out_dir, "logcat.txt").write_text(lc, encoding="utf-8")
            self.results["logcat"] = scan = common.scan_logcat_errors(lc, self.pkg)
            if scan["fatal"] or scan["anr"] or scan["art_errors"]: self.results["passed"] = False; self.results["errors"].append(f"Logcat errors detected: {scan}")
            common.write_json(os.path.join(self.out_dir, "report.json"), self.results)
            self.log(f"Finished: passed={self.results['passed']} checks={self.results['checks']}")
        return 0 if self.results["passed"] else 1

def main() -> int:
    ap = argparse.ArgumentParser(description="Run Offline Voice v2 & Bangla AI Android 15 KVM E2E.")
    ap.add_argument("--out-dir", default="offline-voice-ai-artifacts"); ap.add_argument("--package", default=os.environ.get("PACKAGE_NAME", PKG))
    args = ap.parse_args(); return OfflineVoiceAiDriver(args.out_dir, pkg=args.package).run()

if __name__ == "__main__":
    raise SystemExit(main())
