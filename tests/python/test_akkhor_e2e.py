#!/usr/bin/env python3
"""Unit tests for scripts/akkhor_e2e.py XML layout card parser and key helpers."""
import importlib.util
import os
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPT_PATH = os.path.join(ROOT, "scripts", "akkhor_e2e.py")

_SPEC = importlib.util.spec_from_file_location("akkhor_e2e", SCRIPT_PATH)
akkhor_e2e = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(akkhor_e2e)


class AkkhorE2eHelperTests(unittest.TestCase):
    def test_parse_layout_card_states_checks_ancestor_and_card_selection(self):
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <hierarchy rotation="0">
          <node class="androidx.recyclerview.widget.RecyclerView" bounds="[0,400][1080,900]">
            <node class="android.widget.LinearLayout" selected="true" bounds="[30,420][350,860]">
              <node class="android.widget.ImageView" checked="true" bounds="[260,440][320,500]" />
              <node class="android.widget.TextView" text="Bangla" content-desc="" bounds="[50,760][330,820]" />
            </node>
            <node class="android.widget.LinearLayout" selected="false" bounds="[380,420][700,860]">
              <node class="android.widget.ImageView" checked="false" bounds="[610,440][670,500]" />
              <node class="android.widget.TextView" text="Akkhor" content-desc="" bounds="[400,760][680,820]" />
            </node>
          </node>
        </hierarchy>"""
        akkhor, bangla = akkhor_e2e.parse_layout_card_states(xml, screen_w=1080)
        self.assertIsNotNone(bangla)
        self.assertTrue(bangla["active"])
        self.assertIsNotNone(akkhor)
        self.assertFalse(akkhor["active"])
        self.assertEqual(akkhor["label"], "Akkhor")

    def test_collect_visible_chars_and_shift_finder(self):
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <hierarchy rotation="0">
          <node package="com.aidev2024.ramblerbangla" text="" content-desc="ধ" bounds="[0,1500][98,1620]" />
          <node package="com.aidev2024.ramblerbangla" text="" content-desc="ক" bounds="[686,1620][784,1740]" />
          <node package="com.aidev2024.ramblerbangla" text="" content-desc="য" bounds="[140,1740][230,1860]" />
          <node package="com.aidev2024.ramblerbangla" text="" content-desc="Shift" bounds="[0,1740][130,1860]" />
        </hierarchy>"""
        ns = akkhor_e2e.orb_e2e.parse_nodes(xml)
        chars = akkhor_e2e.collect_visible_chars(ns, ("ধ", "থ", "ক"))
        self.assertEqual(chars, ["ধ", "ক"])
        shift = akkhor_e2e.find_shift_node(ns)
        self.assertIsNotNone(shift)
        self.assertEqual(shift["cx"], 65)


if __name__ == "__main__":
    unittest.main()
