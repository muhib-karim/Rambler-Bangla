#!/usr/bin/env python3
"""Toolbar item visibility end-to-end check (emulator only).

Hides Web Search from Patches -> Layout & Toolbar -> Customize toolbar items,
then verifies it no longer appears in the keyboard's four-dot features menu,
and restores it again.
"""
import json
import os
import pathlib
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import adb_e2e_common as common  # noqa: E402
from adb_e2e_common import find_node as find  # noqa: E402
import patches_audit_e2e as audit  # noqa: E402

PKG = os.environ.get("PACKAGE_NAME", common.PKG)
OUT = "toolbar-artifacts"
audit.OUT = OUT
audit.STEP = [0]
audit.RESULTS = {"failures": []}
RESULTS = {}


def log(*args): common.log(*args, out_dir=OUT)


def ui(name, shot=True): return audit.ui(name, shot=shot)


def tap_node(node, wait=1.0): audit.tap_node(node, wait=wait)


def finish(code):
    common.finish_run(code, out_dir=OUT, results=RESULTS, pkg=PKG,
                      notice_title="toolbar-visibility-e2e results", log_tag="ToolbarVisibility",
                      log_filter="GboardPatches")


def fail(code, why):
    log("RESULT FAIL:", why)
    RESULTS["failure"] = why
    finish(code)


def dismiss_anr(label):
    ns = ui(label)
    for attempt in range(3):
        if not common.find_node(ns, r"isn't responding"): break
        common.dismiss_system_dialogs(ns, prefix=f"{label}-{attempt}", max_attempts=2, snap_fn=lambda name: ui(name))
        ns = ui(f"{label}-after-{attempt}")
    return ns


def open_toolbar_items_screen(label):
    dismiss_anr(f"{label}-start")
    home = audit.open_patches_home()
    if not home or audit.looks_like_patches_root(home) is False:
        # open_patches_home already returns the Patches landing page
        pass
    if not any(n["pkg"] == PKG for n in home or []): fail(2, "could not open Patches home")
    group, _ = audit.locate_title("Layout & Toolbar", f"{label}-layout")
    if group is None: fail(2, "Layout & Toolbar entry not found")
    tap_node(group, wait=1.4)
    ns = ui(f"{label}-layout-open")
    item, _ = audit.locate_title("Customize toolbar items", f"{label}-customize")
    if item is None: fail(2, "Customize toolbar items entry not found")
    tap_node(item, wait=1.3)
    return ui(f"{label}-customize-open")


def set_sticker_visible(visible, label):
    ns = open_toolbar_items_screen(label)
    row = audit.row_switch(ns, "Sticker")
    if row is None:
        fail(2, "Sticker visibility switch not found on Customize toolbar items: " +
             repr([(n["cls"].split(".")[-1], n["text"], n["desc"]) for n in ns if n["pkg"] == PKG and (n["text"] or n["desc"])][:60]))
    before = row["checked"]
    if before != visible:
        tap_node(row["node"], wait=1.0)
        ns2 = ui(f"{label}-toggled")
        after = audit.row_switch(ns2, "Sticker")
        if after is None or after["checked"] == before: fail(2, f"Sticker switch did not change (wanted {visible})")
    return before


def open_features_menu():
    dismiss_anr("before-menu")
    field = common.open_text_field(pkg=PKG, out_dir=OUT, step_ref=audit.STEP, log_fn=log, attempts=8, sleep_s=2.0)
    if field is None: fail(2, "could not open sample text field")
    ns = []
    for attempt in range(8):
        time.sleep(1.0)
        ns = ui(f"keyboard-{attempt}")
        if any(n["pkg"] == PKG for n in ns): break
        if field: common.tap(field["cx"], field["cy"], wait=1.2)
    if not any(n["pkg"] == PKG for n in ns): fail(2, "patched keyboard not visible")
    menu = find(ns, r"open features menu", fields=("desc",), pkg=PKG) or find(ns, r"features menu", fields=("desc",), pkg=PKG)
    if menu is None: fail(2, "features menu button not found: " + repr([(n['text'], n['desc']) for n in ns if n['pkg'] == PKG and n['desc']][:40]))
    tap_node(menu, wait=1.4)
    return ui("features-menu")


def main():
    os.makedirs(OUT, exist_ok=True)
    if not common.wait_and_enable_ime(PKG): fail(2, "IME not registered")
    dismiss_anr("startup")
    common.open_text_field(pkg=PKG, out_dir=OUT, step_ref=audit.STEP, log_fn=log, attempts=4, sleep_s=1.5)

    before = set_sticker_visible(False, "hide")
    RESULTS["sticker_checked_before"] = before
    ns = open_features_menu()
    RESULTS["menu_nodes"] = [(n["text"], n["desc"]) for n in ns if n["pkg"] == PKG and (n["text"] or n["desc"])]
    hidden_ok = not find(ns, r"^Sticker$", fields=("text",), pkg=PKG)
    other_ok = bool(find(ns, r"^Theme$", fields=("text",), pkg=PKG))
    RESULTS["sticker_hidden_from_menu"] = hidden_ok
    RESULTS["other_menu_item_present"] = other_ok
    if not hidden_ok: fail(1, "Sticker still appears in the features menu after hiding it")
    if not other_ok: fail(1, "Features menu did not open properly (Theme missing)")
    common.press_back(wait=0.8)

    set_sticker_visible(True, "restore")
    ns = open_features_menu()
    RESULTS["menu_nodes_after_restore"] = [(n["text"], n["desc"]) for n in ns if n["pkg"] == PKG and (n["text"] or n["desc"])]
    restored_ok = bool(find(ns, r"^Sticker$", fields=("text",), pkg=PKG))
    RESULTS["sticker_visible_after_restore"] = restored_ok
    if not restored_ok: fail(1, "Sticker did not come back in the features menu after re-enabling it")
    log("RESULT PASS")
    finish(0)


if __name__ == "__main__":
    common.run_e2e_main(main, fail, log)
