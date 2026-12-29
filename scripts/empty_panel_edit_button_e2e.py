#!/usr/bin/env python3
"""Android 15 E2E: hide the Access Points panel edit button when the panel is empty (#303)."""
import json
import os
import pathlib
import re
import shlex
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import adb_e2e_common as common  # noqa: E402
import patches_audit_e2e as pa  # noqa: E402

PKG = os.environ.get("PACKAGE_NAME", common.PKG)
OUT = os.path.abspath(os.environ.get("EMPTY_PANEL_ARTIFACTS_DIR", "empty-panel-artifacts"))
os.makedirs(OUT, exist_ok=True)
RESULTS = {
    "failures": [],
    "steps": {},
    "expected": {
        "keep_on": ["clipboard", "writing tools", "text editing"],
        "edit_button_description": "Customize feature menus",
    },
}
EDIT_BUTTON_RE = r"Customize feature menus"
MENU_OPEN_RE = r"^open features menu$"
MENU_CLOSE_RE = r"^close features menu$"
KEEP_ON = {"clipboard", "writing tools", "text editing"}
STEP = [0]


def log(*args):
    common.log(*args, out_dir=OUT)


def fail(why):
    RESULTS["failures"].append(why)
    log("RESULT FAIL:", why)
    finish(1)


def finish(code):
    if RESULTS["failures"] and code == 0:
        code = 1
    common.finish_run(
        code,
        out_dir=OUT,
        results=RESULTS,
        pkg=PKG,
        notice_title="empty panel edit button e2e results",
        log_tag="Issue303",
        log_filter="GboardPatches",
    )


def ui(name, shot=False):
    """Snapshot all windows: Gboard's IME lives outside the app's activity window."""
    STEP[0] += 1
    stem = f"{STEP[0]:03d}-{re.sub(r'[^A-Za-z0-9._-]+', '-', name)[:60]}"
    xml = common.dump_uiautomator_xml(remote="/sdcard/ep.xml")
    with open(os.path.join(OUT, stem + ".xml"), "w", encoding="utf-8") as fh:
        fh.write(xml)
    if shot:
        common.sh(f"adb exec-out screencap -p > {shlex.quote(os.path.join(OUT, stem + '.png'))}", timeout=25)
    return common.parse_nodes(xml, log_fn=log)


def wait_keyboard(timeout=25):
    deadline = time.time() + timeout
    ns = []
    for attempt in range(40):
        ns = ui(f"keyboard-probe-{attempt}")
        if common.find_node(ns, MENU_OPEN_RE, ("desc", "text"), PKG):
            return ns
        if time.time() >= deadline:
            break
        time.sleep(1.0)
    return ns


def open_keyboard():
    field = common.open_text_field(PKG, out_dir=OUT, snap_fn=lambda name: ui(name), log_fn=log)
    if field is None:
        fail("could not open a text field for Gboard")
    return wait_keyboard()


def restart_ime():
    common.adb(f"shell am force-stop {PKG}")
    time.sleep(1.5)
    if not common.wait_and_enable_ime(PKG):
        fail("IME not registered after restart")


def enable_redesigned_access_points_menu():
    pa.open_patches_home()
    node, _ = pa.locate_title("Layout & Toolbar", "find-layout-toolbar-style")
    if node is None:
        fail("'Layout & Toolbar' row not found while enabling Access Points menu style")
    pa.tap_node(node, wait=1.5)
    node, _ = pa.locate_title("Access Points menu style", "find-access-points-menu-style")
    if node is None:
        fail("'Access Points menu style' row not found")
    pa.tap_node(node, wait=1.5)
    ns = ui("access-points-menu-style")
    title = "Enable new Access Points menu style"
    node, ns = pa.locate_title(title, "find-enable-new-access-points-style")
    row = pa.row_switch(ns, title)
    if row is None:
        fail(f"'{title}' switch not found on Access Points menu style screen")
    if not row["checked"]:
        pa.tap_node(row["node"], wait=1.2)
        ns = ui("access-points-menu-style-enabled")
        row = pa.row_switch(ns, title)
        if row is None or not row["checked"]:
            fail("could not enable the new Access Points menu style")
    RESULTS["steps"]["menu_style_enabled"] = True
    log("Enabled new Access Points menu style")


def open_features_menu(label):
    ns = open_keyboard()
    button = common.find_node(ns, MENU_OPEN_RE, ("desc", "text"), PKG)
    if button is None:
        texts = [(n["pkg"], n["text"], n["desc"]) for n in ns if n["pkg"] == PKG][:20]
        fail(f"{label}: 'open features menu' button not found; nodes={texts!r}")
    common.tap(button["cx"], button["cy"], wait=1.5)
    ns = ui(f"{label}-features-menu", shot=True)
    if common.find_node(ns, MENU_CLOSE_RE, ("desc", "text"), PKG) is None:
        pkg_nodes = [(n["text"], n["desc"]) for n in ns if n["pkg"] == PKG][:30]
        fail(f"{label}: features menu did not open; nodes={pkg_nodes!r}")
    return ns


def edit_button(ns):
    return common.find_node(ns, EDIT_BUTTON_RE, ("desc", "text"), PKG)


def open_customize_toolbar_items():
    home = pa.open_patches_home()
    if not home or not [n for n in home if n["pkg"] == PKG]:
        fail("could not open Gboard settings -> Patches")
    node, _ = pa.locate_title("Layout & Toolbar", "find-layout-toolbar")
    if node is None:
        fail("'Layout & Toolbar' row not found in Patches")
    pa.tap_node(node, wait=1.5)
    ns = ui("layout-toolbar")
    node, _ = pa.locate_title("Customize toolbar items", "find-customize-toolbar")
    if node is None:
        fail("'Customize toolbar items' row not found under Layout & Toolbar")
    pa.tap_node(node, wait=1.5)
    ns = ui("customize-toolbar-items")
    if common.find_node(ns, r"Customize toolbar items", ("text",), PKG) is None:
        fail("Customize toolbar items page did not open")
    return ns


def configure_empty_panel_catalog():
    ns = open_customize_toolbar_items()
    ns = pa.scroll_to_top("customize-top")
    seen = {}
    for s in range(18):
        rows = pa.row_switches(ns)
        for row in rows:
            key = row["title"].strip().lower()
            if key in seen:
                continue
            seen[key] = {"title": row["title"], "before": bool(row["checked"])}
            wanted = key in KEEP_ON
            if row["checked"] == wanted:
                seen[key]["after"] = wanted
                continue
            pa.tap_node(row["node"], wait=1.0)
            ns_after = ui(f"customize-toggle-{len(seen)}")
            row_after = pa.row_switch(ns_after, row["title"])
            if row_after is None:
                _, ns_after = pa.locate_title(row["title"], f"customize-toggle-refind-{len(seen)}")
                row_after = pa.row_switch(ns_after, row["title"])
            if row_after is None:
                RESULTS["failures"].append(f"toggle row vanished: {row['title']}")
                continue
            if row_after["checked"] != wanted:
                pa.tap_node(row_after["node"], wait=1.0)
                ns_after = ui(f"customize-toggle-retry-{len(seen)}")
                row_after = pa.row_switch(ns_after, row["title"])
            if row_after is None or row_after["checked"] != wanted:
                RESULTS["failures"].append(f"could not set {row['title']!r} to {wanted}")
            else:
                seen[key]["after"] = wanted
            ns = ns_after
        before_scroll = pa.fingerprint(ns)
        pa.swipe_up(wait=0.8)
        ns = ui(f"customize-scan-{s + 1}")
        unseen_after_scroll = [r for r in pa.row_switches(ns) if r["title"].strip().lower() not in seen]
        if not unseen_after_scroll and pa.fingerprint(ns) == before_scroll:
            break
        if not unseen_after_scroll and s >= 2:
            # A final scroll can move the page without changing the visible row titles.
            continue
    RESULTS["toolbar_toggles"] = seen
    missing_keep = KEEP_ON - set(seen)
    if missing_keep:
        fail(f"pinned toolbar rows missing from settings: {sorted(missing_keep)}; seen={sorted(seen)}")
    wrong = [f"{v['title']}={v.get('after')}" for k, v in seen.items() if v.get("after") != (k in KEEP_ON)]
    if wrong:
        fail("toolbar visibility not configured: " + ", ".join(wrong))
    log("Configured toolbar rows:", json.dumps(seen, ensure_ascii=False))


def main():
    log("Starting issue #303 empty panel edit button E2E")
    common.adb("shell svc power stayon true", timeout=10)
    common.adb("shell settings put system screen_off_timeout 2147483647", timeout=10)
    common.ensure_adb_root(sleep_s=2.0)
    pa.wake_device()
    if not common.wait_and_enable_ime(PKG):
        fail("IME not registered")
    pa.OUT = OUT
    pa.W, pa.H = common.get_screen_size()
    pa.RESULTS = RESULTS
    pa.STEP = [0]
    pa.ui = ui

    enable_redesigned_access_points_menu()
    restart_ime()

    baseline = open_features_menu("baseline")
    baseline_edit = edit_button(baseline)
    RESULTS["steps"]["baseline_menu"] = {
        "edit_button_present": baseline_edit is not None,
        "edit_button": baseline_edit,
        "all_pkg_texts": [(n["text"], n["desc"]) for n in baseline if n["pkg"] == PKG][:40],
    }
    if baseline_edit is None:
        fail("baseline menu did not show the edit button")
    log("Baseline edit button:", json.dumps(baseline_edit, ensure_ascii=False))

    configure_empty_panel_catalog()
    restart_ime()

    empty = open_features_menu("empty-panel")
    empty_edit = edit_button(empty)
    RESULTS["steps"]["empty_panel_menu"] = {
        "edit_button_present": empty_edit is not None,
        "edit_button": empty_edit,
        "close_menu_present": common.find_node(empty, MENU_CLOSE_RE, ("desc", "text"), PKG) is not None,
        "all_pkg_texts": [(n["text"], n["desc"]) for n in empty if n["pkg"] == PKG][:40],
    }
    if empty_edit is not None:
        fail("edit button is still visible when the toolbar panel has no items: " + json.dumps(empty_edit, ensure_ascii=False))
    log("PASS: edit button hidden in the empty features menu")
    finish(0)


if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception as exc:
        log("DRIVER EXCEPTION", repr(exc))
        fail(f"driver exception: {exc!r}")
