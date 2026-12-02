#!/usr/bin/env python3
"""Tests for build_content_pack.py (stdlib unittest, no pytest).

    python3 -I tools/test_build_content_pack.py

Builds a pack from the synthetic mini library in tools/fixtures/library_min/ (dummy media bytes, no real content)
into a temporary directory and checks counts, hashes and the manifest's schema keys (which must match
:content's Models.kt).
"""
import hashlib
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "build_content_pack.py")
FIXTURE = os.path.join(HERE, "fixtures", "library_min")

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("build_content_pack", SCRIPT)
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)

EXERCISE_KEYS = {"id", "name", "category", "pattern", "muscles", "equipment", "locations", "level", "impact",
                 "kneeFriendly", "backFriendly", "wristFriendly", "cues", "media", "station"}
MEAL_KEYS = {"id", "name", "meal", "kcal", "proteinG", "carbsG", "fatG", "tags", "prepMin"}
# Optional meal keys: written only when present (the app reads packs with or without them).
MEAL_OPTIONAL_KEYS = {"portionGrams", "diet"}
MEDIA_KEYS = {"loop", "still", "bytes", "sha256", "stillBytes", "stillSha256"}
PACK_KEYS = {"version", "createdAt", "exercises", "programs", "meals", "storefront", "equipment", "cardioProgrammes"}


def sha(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


class BuildTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.out = os.path.join(cls.tmp.name, "pack")
        r = subprocess.run([sys.executable, "-I", SCRIPT, "--library", FIXTURE, "--out", cls.out, "--version", "7",
                            "--created-at", "2026-11-21T00:00:00Z"], capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        with open(os.path.join(cls.out, "manifest.json")) as f:
            cls.m = json.load(f)
        cls.by_id = {e["id"]: e for e in cls.m["exercises"]}

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_schema_keys(self):
        self.assertEqual(PACK_KEYS, set(self.m))
        self.assertEqual(7, self.m["version"])
        self.assertEqual("2026-11-21T00:00:00Z", self.m["createdAt"])
        for e in self.m["exercises"]:
            self.assertEqual(EXERCISE_KEYS, set(e))
            for g, ref in e["media"].items():
                self.assertIn(g, {"female", "male"})
                self.assertEqual(MEDIA_KEYS, set(ref))
        for p in self.m["programs"]:
            self.assertEqual({"id", "name", "goal", "weeks", "minDays", "maxDays", "sessions"}, set(p))
            for s in p["sessions"]:
                for slot in s["slots"]:
                    self.assertEqual({"pattern", "sets", "reps", "restSec"}, set(slot))
        for meal in self.m["meals"]:
            self.assertTrue(MEAL_KEYS <= set(meal) <= MEAL_KEYS | MEAL_OPTIONAL_KEYS, meal["id"])
        for s in self.m["storefront"]:
            self.assertEqual({"id", "title", "subtitle", "deviceKind", "url", "tier"}, set(s))

    def test_counts(self):
        self.assertEqual(3, len(self.m["exercises"]))
        self.assertEqual(6, len(self.m["programs"]))
        self.assertEqual(40, len(self.m["meals"]))
        self.assertEqual(3, len(self.m["storefront"]))
        kinds = {meal["meal"] for meal in self.m["meals"]}
        self.assertEqual({"breakfast", "lunch", "dinner", "snack"}, kinds)
        tags = set().union(*(set(meal["tags"]) for meal in self.m["meals"]))
        self.assertTrue({"vegetarian", "no_pork", "high_protein", "quick"} <= tags)
        tiers = sorted(s["tier"] for s in self.m["storefront"])
        self.assertEqual([1, 2, 2], tiers)
        # Only the catalogue's media, jpg stills, nothing for unknown ids or pngs; a loop without a still is dropped.
        self.assertEqual(["alpha_squat__female.jpg", "alpha_squat__female.mp4", "alpha_squat__male.jpg", "beta_row__female.jpg"],
                         sorted(os.listdir(os.path.join(self.out, "media"))))

    def test_media_refs_and_hashes(self):
        a = self.by_id["alpha_squat"]["media"]
        f = a["female"]
        self.assertEqual("media/alpha_squat__female.mp4", f["loop"])
        self.assertEqual("media/alpha_squat__female.jpg", f["still"])
        src = os.path.join(FIXTURE, "final", "alpha_squat__female.mp4")
        self.assertEqual(sha(src), f["sha256"])
        self.assertEqual(os.path.getsize(src), f["bytes"])
        self.assertEqual(sha(os.path.join(self.out, f["still"])), f["stillSha256"])
        self.assertEqual(os.path.getsize(os.path.join(self.out, f["still"])), f["stillBytes"])
        m = a["male"]
        self.assertIsNone(m["loop"])
        self.assertEqual(0, m["bytes"])
        self.assertEqual("", m["sha256"])
        self.assertEqual({"female"}, set(self.by_id["beta_row"]["media"]))
        self.assertEqual({}, self.by_id["gamma_plank"]["media"])

    def test_tags_mapped(self):
        b = self.by_id["beta_row"]
        self.assertEqual("intermediate", b["level"])
        self.assertEqual(["bench", "dumbbell"], b["equipment"])
        self.assertFalse(b["backFriendly"])
        self.assertEqual("high", self.by_id["gamma_plank"]["impact"])

    def test_cues_plain_english(self):
        cues = self.by_id["alpha_squat"]["cues"]
        self.assertEqual(3, len(cues))
        self.assertEqual("Start standing tall, feet shoulder-width, arms extended forward.", cues[0])
        self.assertEqual("Lower into a deep squat, keeping both arms straight out in front.", cues[1])
        self.assertEqual("Then stand all the way back up.", cues[2])
        for e in self.m["exercises"]:
            self.assertEqual(3, len(e["cues"]))
            for c in e["cues"]:
                self.assertTrue(c[0].isupper() and c.endswith("."), c)
                self.assertNotIn("(", c)
                self.assertNotIn("seen from", c)

    def test_deterministic(self):
        out2 = os.path.join(self.tmp.name, "pack2")
        subprocess.run([sys.executable, "-I", SCRIPT, "--library", FIXTURE, "--out", out2, "--version", "7",
                        "--created-at", "2026-11-21T00:00:00Z"], check=True, capture_output=True)
        self.assertEqual(sha(os.path.join(self.out, "manifest.json")), sha(os.path.join(out2, "manifest.json")))

    def test_refuses_output_inside_library(self):
        r = subprocess.run([sys.executable, "-I", SCRIPT, "--library", FIXTURE, "--out", os.path.join(FIXTURE, "pack"),
                            "--version", "1"], capture_output=True, text=True)
        self.assertNotEqual(0, r.returncode)
        self.assertFalse(os.path.exists(os.path.join(FIXTURE, "pack")))


    def test_version_is_required(self):
        out = os.path.join(self.tmp.name, "nover")
        r = subprocess.run([sys.executable, "-I", SCRIPT, "--library", FIXTURE, "--out", out], capture_output=True, text=True)
        self.assertNotEqual(0, r.returncode)
        self.assertFalse(os.path.exists(out))

    def test_rejects_unsafe_exercise_ids(self):
        for bad in ["../evil", "Evil", "a/b", "", "x" * 65]:
            lib = os.path.join(self.tmp.name, "badlib")
            os.makedirs(lib, exist_ok=True)
            with open(os.path.join(FIXTURE, "catalogue.json")) as f:
                cat = json.load(f)
            cat["exercises"][0]["id"] = bad
            with open(os.path.join(lib, "catalogue.json"), "w") as f:
                json.dump(cat, f)
            out = os.path.join(self.tmp.name, "badout")
            r = subprocess.run([sys.executable, "-I", SCRIPT, "--library", lib, "--out", out, "--version", "1"],
                               capture_output=True, text=True)
            self.assertNotEqual(0, r.returncode, bad)
            self.assertFalse(os.path.exists(os.path.join(out, "manifest.json")), bad)
            self.assertFalse(os.path.exists(os.path.join(self.tmp.name, "evil__female.jpg")))


class HelpersTest(unittest.TestCase):
    def test_imperative(self):
        for third, imp in [("lowers", "lower"), ("presses", "press"), ("carries", "carry"), ("pushes", "push"),
                           ("marches", "march"), ("rises", "rise"), ("breathes", "breathe"), ("holds", "hold")]:
            self.assertEqual(imp, builder.imperative(third))

    def test_clause_to_imperative(self):
        self.assertEqual("gently pedal the heels down", builder.clause_to_imperative("gently pedals the heels down"))
        self.assertEqual("stay put: push back to standing", builder.clause_to_imperative("stays put: pushes back to standing"))
        self.assertEqual("lift the hips, hold briefly, lower", builder.clause_to_imperative("lifts the hips, holds briefly, lowers"))
        self.assertEqual("hold, gently pressing the knees out", builder.clause_to_imperative("holds, gently pressing the knees out"))
        self.assertEqual("lift hands, feet and hips", builder.clause_to_imperative("lifts hands, feet and hips"))

    def test_station_by_id_keyword_for_machines_and_cables(self):
        def st(id_, *equipment):
            return builder.station({"id": id_, "equipment": list(equipment)})
        self.assertEqual("leg_press", st("leg_press", "machine"))
        self.assertEqual("leg_curl", st("seated_leg_curl", "machine"))
        self.assertEqual("leg_extension", st("leg_extension", "machine"))
        self.assertEqual("lat_pulldown", st("lat_pulldown", "machine"))
        self.assertEqual("chest_press", st("machine_chest_press", "machine"))
        self.assertEqual("seated_row", st("seated_row", "machine"))
        self.assertEqual("cable_stack", st("cable_tricep_pushdown", "cable"))
        self.assertEqual("cable_stack", st("seated_cable_row", "cable"))
        self.assertEqual("cable_stack", st("face_pull", "cable"))
        self.assertEqual("machine:rowing_machine", st("rowing_machine", "machine"))
        self.assertEqual("machine:treadmill_walk", st("treadmill_walk", "machine"))

    def test_station_for_free_weights(self):
        def st(id_, *equipment):
            return builder.station({"id": id_, "equipment": list(equipment)})
        self.assertEqual("rack", st("back_squat", "barbell", "rack"))
        self.assertEqual("rack", st("bb_bench_press", "barbell", "bench", "rack"))
        self.assertEqual("bench", st("hip_thrust", "barbell", "bench"))
        self.assertEqual("bench", st("db_row", "bench", "dumbbell"))
        self.assertEqual("free", st("deadlift", "barbell"))
        self.assertEqual("free", st("band_chest_press", "band"))  # "chest_press" only names a machine station
        self.assertEqual("free", st("bodyweight_squat", "none"))
        self.assertEqual("free", st("plank"))

    def test_station_from_library_wins(self):
        self.assertEqual("smith", builder.station({"id": "smith_squat", "equipment": ["machine"], "station": "smith"}))
        # An unsafe library value is ignored and derived instead.
        self.assertEqual("machine:x", builder.station({"id": "x", "equipment": ["machine"], "station": "../Bad"}))

    def test_fixture_stations(self):
        by_id = {e["id"]: e for e in self._pack()["exercises"]}
        self.assertEqual("free", by_id["alpha_squat"]["station"])
        self.assertEqual("bench", by_id["beta_row"]["station"])
        self.assertEqual("free", by_id["gamma_plank"]["station"])

    def _pack(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        return builder.build(FIXTURE, os.path.join(tmp.name, "p"), 1, "2026-11-21T00:00:00Z")

    def test_meal_portion_and_diet_pass_through(self):
        m = builder.meal("x", "X", "lunch", 10, 10, 10, {"vegetarian"}, 5, portion_grams=250, diet={"vegan", "no_beef"})
        self.assertEqual(250, m["portionGrams"])
        self.assertEqual(["no_beef", "vegan"], m["diet"])
        plain = builder.meal("y", "Y", "lunch", 10, 10, 10, set(), 5)
        self.assertNotIn("portionGrams", plain)
        self.assertNotIn("diet", plain)

    def test_meal_diet_tags(self):
        by_id = {m["id"]: m for m in builder.MEALS}
        for m in builder.MEALS:
            self.assertTrue(set(m.get("diet", [])) <= {"vegetarian", "vegan", "no_pork", "no_beef"}, m["id"])
        for beef in ("beef_chilli", "jerky"):
            self.assertNotIn("no_beef", by_id[beef].get("diet", []))
        self.assertIn("no_beef", by_id["chicken_salad"]["diet"])
        for m in builder.MEALS:
            if "vegan" in m.get("diet", []):
                self.assertIn("vegetarian", m["tags"], m["id"])

    def test_equipment_copied_into_the_pack(self):
        items = self._pack()["equipment"]
        self.assertEqual(builder.equipment(), items)
        ids = {e["id"] for e in items}
        self.assertTrue({"none", "mat", "dumbbell", "kettlebell", "treadmill", "leg_press", "rower", "bike"} <= ids)
        for e in items:
            self.assertEqual({"id", "name", "group", "synonyms", "popularAt", "order"}, set(e))

    def test_starter_pack_carries_the_equipment(self):
        with open(os.path.join(HERE, "..", "app", "src", "main", "assets", "content", "starter.json")) as f:
            self.assertEqual(builder.equipment(), json.load(f)["equipment"])

    def test_cardio_programmes(self):
        progs = self._pack()["cardioProgrammes"]
        self.assertEqual(["steady_walk_20", "brisk_intervals_25", "progressive_build_30", "fat_burn_walk_30",
                          "recovery_walk_15", "pyramid_24"], [p["id"] for p in progs])
        for p in progs:
            self.assertEqual({"id", "name", "kind", "segments", "minutes"}, set(p))
            self.assertEqual("treadmill", p["kind"])
            self.assertEqual(p["minutes"] * 60, sum(s["durationSec"] for s in p["segments"]), p["id"])
            for s in p["segments"]:
                self.assertEqual({"durationSec", "speedKmh", "label"}, set(s))
                self.assertTrue(1.0 <= s["speedKmh"] <= 6.0 and (s["speedKmh"] * 2) % 1 == 0, p["id"])
        self.assertEqual([20, 25, 30, 30, 15, 24], [p["minutes"] for p in progs])

    def test_cardio_minutes_round_a_half_minute_up_like_kotlin(self):
        self.assertEqual(2, builder.cardio("x", "X", builder.seg(1.5, 3.0, "Walk"))["minutes"])
        self.assertEqual(3, builder.cardio("x", "X", builder.seg(2.5, 3.0, "Walk"))["minutes"])
        self.assertEqual(2, builder.cardio("x", "X", builder.seg(2.4, 3.0, "Walk"))["minutes"])

    def test_starter_pack_carries_the_cardio_programmes(self):
        with open(os.path.join(HERE, "..", "app", "src", "main", "assets", "content", "starter.json")) as f:
            self.assertEqual(builder.CARDIO_PROGRAMMES, json.load(f)["cardioProgrammes"])

    def test_meal_kcal_matches_macros(self):
        for meal in builder.MEALS:
            kcal = 4 * meal["proteinG"] + 4 * meal["carbsG"] + 9 * meal["fatG"]
            self.assertLessEqual(abs(kcal - meal["kcal"]), 10, meal["id"])


if __name__ == "__main__":
    unittest.main(verbosity=1)
