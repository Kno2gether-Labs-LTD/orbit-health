#!/usr/bin/env python3
"""Build an Orbit Health content pack from the exercise library (Python 3 stdlib only).

    python3 -I tools/build_content_pack.py --library <exercise-library> --out <dir> --version N [--created-at ISO]

Reads <library>/catalogue.json and, for each exercise and athlete, copies <library>/final/<id>__<gender>.mp4 (the
loop) and <library>/stills/<id>__<gender>.jpg (the still) that exist into <out>/media/, then writes
<out>/manifest.json in the shape of :content's ContentPack (Models.kt): exercises with tags, three plain-English cues,
media paths, sizes and sha256; the programme templates, meal templates, storefront and cardio programmes defined below.

The library is only ever read: the output directory may not be inside it. A loop without a still is skipped (the
app always needs a still to fall back on). The manifest holds no user data. Output is deterministic for the same
inputs, --version and --created-at.

The app's starter pack (app/src/main/assets/content/starter.json) is this manifest with the media left out.
"""
import argparse
import datetime
import hashlib
import json
import os
import re
import shutil
import sys

GENDERS = ("female", "male")
# Exercise ids become file names (media/<id>__<gender>.mp4), so they are checked before any path is built.
ID_RE = re.compile(r"[a-z0-9_]{1,64}")

# --- Programmes -----------------------------------------------------------------------------------------------------
# Slots name catalogue patterns; :coach-engine fills each with an eligible exercise (with pattern fallbacks when the
# user's kit has nothing for one). reps: "8-12" (a range), "10" (fixed) or "30s" (a hold or timed interval).


def slot(pattern, sets, reps, rest):
    return {"pattern": pattern, "sets": sets, "reps": reps, "restSec": rest}


def session(name, *slots):
    return {"name": name, "slots": list(slots)}


PROGRAMS = [
    {
        "id": "lean_and_strong", "name": "Lean and strong", "goal": "lose_fat", "weeks": 12, "minDays": 3, "maxDays": 4,
        "sessions": [
            session("Full body A", slot("squat", 3, "8-12", 75), slot("push", 3, "8-12", 75), slot("hinge", 3, "8-12", 75),
                    slot("pull", 3, "8-12", 75), slot("core", 3, "30s", 45), slot("cardio", 4, "40s", 20)),
            session("Full body B", slot("lunge", 3, "8-12", 75), slot("pull", 3, "8-12", 75), slot("hinge", 3, "10-15", 60),
                    slot("push", 3, "8-12", 75), slot("rotation", 3, "12", 45), slot("cardio", 4, "40s", 20)),
            session("Conditioning", slot("cardio", 5, "45s", 15), slot("squat", 3, "15", 45), slot("push", 3, "10-15", 45),
                    slot("core", 3, "30s", 30), slot("mobility", 2, "45s", 15)),
        ],
    },
    {
        "id": "beginner_full_body", "name": "Beginner full body", "goal": "maintain", "weeks": 8, "minDays": 2, "maxDays": 3,
        "sessions": [
            session("Full body A", slot("squat", 2, "10-12", 60), slot("push", 2, "8-12", 60), slot("pull", 2, "10-12", 60),
                    slot("core", 2, "20s", 45), slot("mobility", 1, "45s", 15)),
            session("Full body B", slot("hinge", 2, "10-12", 60), slot("lunge", 2, "8-10", 60), slot("pull", 2, "10-12", 60),
                    slot("core", 2, "20s", 45), slot("stretch", 1, "45s", 15)),
        ],
    },
    {
        "id": "home_no_kit", "name": "Home no-kit", "goal": "maintain", "weeks": 6, "minDays": 2, "maxDays": 4,
        "sessions": [
            session("Home A", slot("squat", 3, "12-15", 45), slot("push", 3, "8-15", 60), slot("hinge", 3, "12-15", 45),
                    slot("core", 3, "30s", 30), slot("cardio", 3, "40s", 20)),
            session("Home B", slot("lunge", 3, "10-12", 45), slot("pull", 3, "12-15", 45), slot("push", 3, "8-15", 60),
                    slot("core", 3, "30s", 30), slot("mobility", 2, "45s", 15)),
        ],
    },
    {
        "id": "gym_strength", "name": "Gym strength", "goal": "build_muscle", "weeks": 12, "minDays": 3, "maxDays": 4,
        "sessions": [
            session("Upper A", slot("push", 4, "5-8", 120), slot("pull", 4, "5-8", 120), slot("push", 3, "8-12", 90),
                    slot("pull", 3, "8-12", 90), slot("isolation", 3, "10-15", 60)),
            session("Lower A", slot("squat", 4, "5-8", 150), slot("hinge", 3, "6-10", 120), slot("lunge", 3, "8-12", 90),
                    slot("calf", 3, "12-15", 60), slot("core", 3, "30s", 45)),
            session("Upper B", slot("pull", 4, "6-10", 120), slot("push", 4, "6-10", 120), slot("isolation", 3, "10-15", 60),
                    slot("isolation", 3, "10-15", 60), slot("carry", 3, "30s", 60)),
            session("Lower B", slot("hinge", 4, "5-8", 150), slot("squat", 3, "8-12", 120), slot("lunge", 3, "8-12", 90),
                    slot("core", 3, "10-12", 45), slot("anti_rotation", 3, "10", 45)),
        ],
    },
    {
        "id": "mobility_and_core", "name": "Mobility and core", "goal": "move_more", "weeks": 4, "minDays": 2, "maxDays": 5,
        "sessions": [
            session("Flow A", slot("mobility", 2, "45s", 15), slot("stretch", 2, "45s", 15), slot("core", 3, "30s", 30),
                    slot("hinge", 2, "12", 45), slot("breathing", 1, "120s", 0)),
            session("Flow B", slot("mobility", 2, "45s", 15), slot("core", 3, "30s", 30), slot("rotation", 2, "12", 30),
                    slot("stretch", 2, "45s", 15), slot("recovery", 1, "60s", 0)),
        ],
    },
    {
        "id": "run_ready", "name": "Run-ready conditioning", "goal": "move_more", "weeks": 6, "minDays": 3, "maxDays": 4,
        "sessions": [
            session("Engine", slot("cardio", 6, "60s", 30), slot("lunge", 3, "10", 45), slot("calf", 3, "15", 30),
                    slot("core", 3, "30s", 30)),
            session("Legs and hips", slot("squat", 3, "10-12", 60), slot("hinge", 3, "10-12", 60), slot("lunge", 3, "10", 45),
                    slot("calf", 3, "15", 30), slot("mobility", 2, "45s", 15)),
            session("Intervals", slot("cardio", 8, "30s", 30), slot("core", 3, "30s", 30), slot("stretch", 2, "45s", 15)),
        ],
    },
]

# --- Meals ------------------------------------------------------------------------------------------------------------
# Rough per-serving estimates (labelled as estimates in the app). kcal is derived from the macros.
V, NP, HP, Q = "vegetarian", "no_pork", "high_protein", "quick"


def meal(id_, name, kind, p, c, f, tags, prep, portion_grams=None, diet=None):
    """[portion_grams] and [diet] are optional and only written when present (MealTemplate.portionGrams / .diet)."""
    kcal = int(round((4 * p + 4 * c + 9 * f) / 10.0)) * 10
    out = {"id": id_, "name": name, "meal": kind, "kcal": kcal, "proteinG": p, "carbsG": c, "fatG": f,
           "tags": sorted(tags), "prepMin": prep}
    if portion_grams is not None:
        out["portionGrams"] = int(portion_grams)
    if diet:
        out["diet"] = sorted(diet)
    return out


MEALS = [
    # Breakfast
    meal("overnight_oats", "Overnight oats with berries", "breakfast", 18, 60, 10, {V, NP, Q}, 5),
    meal("greek_yoghurt_bowl", "Greek yoghurt, honey and walnuts", "breakfast", 24, 35, 14, {V, NP, HP, Q}, 3),
    meal("eggs_on_toast", "Two eggs on wholemeal toast", "breakfast", 20, 30, 14, {V, NP, Q}, 8),
    meal("veggie_omelette", "Three-egg veggie omelette", "breakfast", 22, 6, 18, {V, NP, HP, Q}, 10),
    meal("protein_porridge", "Protein porridge with banana", "breakfast", 30, 65, 9, {V, NP, HP}, 10),
    meal("smoked_salmon_bagel", "Smoked salmon and cream cheese bagel", "breakfast", 24, 48, 13, {NP, HP}, 5),
    meal("turkey_bacon_wrap", "Turkey rasher and egg wrap", "breakfast", 30, 32, 14, {NP, HP, Q}, 10),
    meal("avocado_toast", "Avocado toast with chilli", "breakfast", 9, 34, 18, {V, NP, Q}, 5),
    meal("cottage_cheese_fruit", "Cottage cheese with pineapple", "breakfast", 26, 22, 5, {V, NP, HP, Q}, 3),
    meal("full_english_light", "Lighter full English (bacon, egg, beans)", "breakfast", 32, 35, 22, {HP}, 20),
    # Lunch
    meal("chicken_salad", "Grilled chicken salad", "lunch", 38, 15, 14, {NP, HP}, 15),
    meal("lentil_soup", "Red lentil soup with bread", "lunch", 20, 62, 8, {V, NP}, 30),
    meal("tuna_wrap", "Tuna and sweetcorn wrap", "lunch", 30, 40, 10, {NP, HP, Q}, 5),
    meal("halloumi_grain_bowl", "Halloumi and grain bowl", "lunch", 25, 55, 22, {V, NP}, 20),
    meal("falafel_pitta", "Falafel pitta with hummus", "lunch", 17, 65, 20, {V, NP}, 10),
    meal("chicken_rice_box", "Chicken, rice and greens box", "lunch", 42, 60, 10, {NP, HP}, 20),
    meal("ham_cheese_sandwich", "Ham and cheese sandwich", "lunch", 26, 40, 15, {Q}, 5),
    meal("prawn_noodle_salad", "Prawn noodle salad", "lunch", 28, 50, 9, {NP, HP}, 15),
    meal("egg_mayo_jacket", "Jacket potato with egg mayo", "lunch", 18, 70, 16, {V, NP}, 10),
    meal("bean_chilli_bowl", "Three-bean chilli bowl", "lunch", 20, 58, 8, {V, NP}, 25),
    # Dinner
    meal("salmon_veg_traybake", "Salmon and veg traybake", "dinner", 36, 30, 22, {NP, HP}, 30),
    meal("chicken_stir_fry", "Chicken stir-fry with noodles", "dinner", 40, 60, 14, {NP, HP}, 20),
    meal("veggie_curry", "Chickpea and spinach curry with rice", "dinner", 18, 80, 14, {V, NP}, 30),
    meal("beef_chilli", "Lean beef chilli with rice", "dinner", 38, 65, 15, {NP, HP}, 35),
    meal("tofu_teriyaki", "Tofu teriyaki with greens", "dinner", 26, 55, 15, {V, NP}, 20),
    meal("turkey_meatballs", "Turkey meatballs with pasta", "dinner", 40, 70, 14, {NP, HP}, 30),
    meal("pork_chop_mash", "Pork chop, mash and greens", "dinner", 38, 45, 20, {HP}, 30),
    meal("cod_potatoes", "Baked cod, new potatoes and peas", "dinner", 34, 48, 8, {NP, HP}, 25),
    meal("bean_burrito", "Black bean burrito bowl", "dinner", 22, 75, 16, {V, NP}, 20),
    meal("lamb_kofta", "Lamb kofta with salad and pitta", "dinner", 32, 45, 24, {NP, HP}, 25),
    # Snacks
    meal("apple_peanut_butter", "Apple with peanut butter", "snack", 7, 28, 16, {V, NP, Q}, 2),
    meal("protein_shake", "Protein shake with milk", "snack", 32, 15, 5, {V, NP, HP, Q}, 2),
    meal("boiled_eggs", "Two boiled eggs", "snack", 13, 1, 10, {V, NP, HP, Q}, 10),
    meal("hummus_veg", "Hummus with veg sticks", "snack", 6, 15, 10, {V, NP, Q}, 5),
    meal("skyr_pot", "Skyr pot", "snack", 17, 12, 0, {V, NP, HP, Q}, 1),
    meal("mixed_nuts", "Handful of mixed nuts", "snack", 6, 6, 16, {V, NP, Q}, 1),
    meal("rice_cakes_cottage", "Rice cakes with cottage cheese", "snack", 12, 22, 3, {V, NP, Q}, 3),
    meal("banana", "Banana", "snack", 1, 27, 0, {V, NP, Q}, 1),
    meal("edamame", "Edamame beans", "snack", 11, 9, 5, {V, NP, HP, Q}, 5),
    meal("jerky", "Beef jerky", "snack", 15, 5, 2, {NP, HP, Q}, 1),
]

# Diet tags (MealTemplate.diet) the app's hard filters use alongside `tags`: vegetarian and vegan imply no pork and no
# beef, so only meat and fish meals without beef need "no_beef". "vegan" is only claimed for plainly plant-only meals.
# Halal, kosher and allergies are never claimed by tags (the app shows "check ingredients" instead).
NO_BEEF = {"smoked_salmon_bagel", "turkey_bacon_wrap", "full_english_light", "chicken_salad", "tuna_wrap",
           "chicken_rice_box", "ham_cheese_sandwich", "prawn_noodle_salad", "salmon_veg_traybake", "chicken_stir_fry",
           "turkey_meatballs", "pork_chop_mash", "cod_potatoes", "lamb_kofta"}
VEGAN = {"bean_chilli_bowl", "apple_peanut_butter", "hummus_veg", "mixed_nuts", "banana", "edamame"}
for _m in MEALS:
    _diet = ({"no_beef"} if _m["id"] in NO_BEEF else set()) | ({"vegan"} if _m["id"] in VEGAN else set())
    if _diet:
        _m["diet"] = sorted(_diet)

STOREFRONT = [
    {"id": "orbit_ring", "title": "Orbit Ring", "subtitle": "Sleep, heart and steps, synced to your phone only",
     "deviceKind": "ring", "url": "https://orbitapps.space/orbit-health/devices#orbit-ring", "tier": 2},
    {"id": "orbit_scale", "title": "Orbit Scale", "subtitle": "Weight and body-composition estimates",
     "deviceKind": "scale", "url": "https://orbitapps.space/orbit-health/devices#orbit-scale", "tier": 2},
    {"id": "works_with_orbit", "title": "Works with Orbit", "subtitle": "Open and partner devices we support",
     "deviceKind": "partner", "url": "https://orbitapps.space/orbit-health/devices#works-with-orbit", "tier": 1},
]

# --- Cardio programmes -----------------------------------------------------------------------------------------------
# Guided treadmill sessions (CardioProgramme in Models.kt): timed segments the app suggests one at a time, each needing
# the user's Accept. All within 1-6 km/h on 0.5 km/h steps, so they suit a walking pad as well as a full treadmill.


def seg(minutes, kmh, label):
    return {"durationSec": int(minutes * 60), "speedKmh": kmh, "label": label}


def cardio(pid, name, *segments):
    total = sum(s["durationSec"] for s in segments)
    # (total + 30) // 60: a half minute rounds up, as CardioProgramme.minutesOf does (Python's round() rounds half to even).
    return {"id": pid, "name": name, "kind": "treadmill", "segments": list(segments), "minutes": (total + 30) // 60}


CARDIO_PROGRAMMES = [
    cardio("steady_walk_20", "Steady walk", seg(3, 2.5, "Warm-up"), seg(14, 4.0, "Steady"), seg(3, 2.5, "Cool-down")),
    cardio("brisk_intervals_25", "Brisk intervals", seg(3, 3.0, "Warm-up"),
           *[s for _ in range(5) for s in (seg(2, 5.5, "Brisk"), seg(2, 3.5, "Easy"))], seg(2, 2.5, "Cool-down")),
    cardio("progressive_build_30", "Progressive build", seg(5, 3.0, "Easy"), seg(5, 3.5, "Steady"), seg(5, 4.0, "Steady"),
           seg(5, 4.5, "Brisk"), seg(5, 5.0, "Strong"), seg(5, 2.5, "Cool-down")),
    cardio("fat_burn_walk_30", "Fat-burn walk", seg(4, 2.5, "Warm-up"), seg(22, 4.5, "Brisk"), seg(4, 2.5, "Cool-down")),
    cardio("recovery_walk_15", "Recovery walk", seg(3, 2.0, "Easy"), seg(9, 3.0, "Gentle"), seg(3, 2.0, "Cool-down")),
    cardio("pyramid_24", "Pyramid", seg(3, 2.5, "Warm-up"), seg(3, 3.5, "Build"), seg(3, 4.5, "Build"), seg(3, 5.5, "Peak"),
           seg(3, 4.5, "Down"), seg(3, 3.5, "Down"), seg(6, 2.5, "Cool-down")),
]

# --- Cues -------------------------------------------------------------------------------------------------------------

GENERIC_LAST_CUE = {
    "strength": "Move with control and keep breathing.",
    "core": "Brace your middle and breathe steadily.",
    "cardio": "Keep a steady rhythm you could talk through.",
    "plyometric": "Land softly and reset between reps.",
    "mobility": "Ease in slowly and never force the range.",
}


def imperative(word):
    """'lowers' -> 'lower', 'presses' -> 'press', 'carries' -> 'carry' (trailing punctuation kept)."""
    m = re.match(r"^(.*?)([,.:;]*)$", word)
    return _imperative(m.group(1)) + m.group(2)


# Third-person verbs that also follow a comma or "and" in the library's motions ("lifts the hips, holds, lowers").
FOLLOW_VERBS = {"holds", "lowers", "lifts", "rises", "returns", "jumps", "lands", "kicks", "eases", "steps", "pushes",
                "presses", "pulls", "stands", "drops", "rotates", "reaches", "brings", "extends", "lets"}


def _imperative(w):
    w = w.lower()
    if w.endswith("ies") and len(w) > 4:
        return w[:-3] + "y"
    if re.search(r"(ss|sh|ch|x|z)es$", w):
        return w[:-2]
    if w.endswith("s") and not w.endswith("ss"):
        return w[:-1]
    return w


def clean(text):
    """Drops the library's prompt-only bits: parentheticals, camera notes and SHOUTED emphasis."""
    t = re.sub(r"\s*\([^)]*\)", "", text)
    t = re.sub(r",?\s*seen from the (side|front|back)", "", t)
    t = re.sub(r"\b[A-Z]{2,}\b", lambda m: m.group(0).lower(), t)
    t = re.sub(r"\s+", " ", t).strip(" ,")
    return t


def sentence(text):
    text = text.strip(" ,.")
    return text[0].upper() + text[1:] + "."


def clause_to_imperative(clause):
    clause = clause.strip(" ,")
    if ": " in clause:
        return ": ".join(clause_to_imperative(c) for c in clause.split(": "))
    words = clause.split(" ")
    if words[0].lower().endswith("ly") and len(words) > 1:
        return words[0].lower() + " " + clause_to_imperative(" ".join(words[1:]))
    if words[0].endswith("ing") and ", " in clause:
        lead, rest = clause.split(", ", 1)
        return clause_to_imperative(rest) + ", " + lead
    out = " ".join([imperative(words[0])] + words[1:])
    return re.sub(r"(, | and )(" + "|".join(sorted(FOLLOW_VERBS)) + r")\b", lambda m: m.group(1) + imperative(m.group(2)), out)


def start_cue(pose):
    first = pose.split(" ")[0].lower()
    if first in ("set",):
        return sentence(pose)
    if first in ("feet", "hands", "one", "both", "arms"):
        return sentence("start with " + pose)
    return sentence("start " + pose)


def cues(ex):
    pose = clean(ex.get("start_pose", "")) or "in a comfortable position"
    motion = clean(ex.get("motion", ""))
    parts = [p for p in re.split(r",?\s+then\s+", motion, maxsplit=1) if p.strip()] if motion else []
    out = [start_cue(pose)]
    if parts:
        out.append(sentence(clause_to_imperative(parts[0])))
    if len(parts) > 1:
        out.append(sentence("then " + clause_to_imperative(parts[1])))
    while len(out) < 3:
        out.append(GENERIC_LAST_CUE.get(ex.get("category"), GENERIC_LAST_CUE["strength"]))
    return out


# --- Build ------------------------------------------------------------------------------------------------------------


def file_info(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return os.path.getsize(path), h.hexdigest()


def media_for(ex_id, library, media_out):
    media = {}
    for g in GENDERS:
        name = f"{ex_id}__{g}"
        still_src = os.path.join(library, "stills", name + ".jpg")
        loop_src = os.path.join(library, "final", name + ".mp4")
        if not os.path.isfile(still_src):
            if os.path.isfile(loop_src):
                print(f"warning: {name}.mp4 has no still; skipped", file=sys.stderr)
            continue
        shutil.copyfile(still_src, os.path.join(media_out, name + ".jpg"))
        still_bytes, still_sha = file_info(still_src)
        ref = {"loop": None, "still": f"media/{name}.jpg", "bytes": 0, "sha256": "",
               "stillBytes": still_bytes, "stillSha256": still_sha}
        if os.path.isfile(loop_src):
            shutil.copyfile(loop_src, os.path.join(media_out, name + ".mp4"))
            ref["bytes"], ref["sha256"] = file_info(loop_src)
            ref["loop"] = f"media/{name}.mp4"
        media[g] = ref
    return media


# --- Stations ---------------------------------------------------------------------------------------------------------
# Where in a gym an exercise is done (ExerciseDef.station), so the app can group same-station work and learn which
# stations are busy. Machine and cable exercises map by id keyword; any other machine is "machine:<id>".
MACHINE_KEYWORDS = ("leg_press", "leg_curl", "leg_extension", "lat_pulldown", "chest_press", "seated_row")
STATION_RE = re.compile(r"[a-z0-9_:]{1,80}")


def station(ex):
    """The library's own station when it has a valid one, else derived from the id and equipment."""
    own = ex.get("station")
    if isinstance(own, str) and STATION_RE.fullmatch(own):
        return own
    ex_id, equipment = ex["id"], set(ex.get("equipment", []))
    if equipment & {"machine", "cable"}:
        for k in MACHINE_KEYWORDS:
            if k in ex_id:
                return k
        if "cable" in equipment or "cable_" in ex_id:
            return "cable_stack"
        return "machine:" + ex_id
    if "barbell" in equipment and "rack" in equipment:
        return "rack"
    if "bench" in equipment:
        return "bench"
    return "free"


def exercise(ex, library, media_out):
    return {
        "id": ex["id"], "name": ex["name"], "category": ex["category"], "pattern": ex["pattern"],
        "muscles": list(ex.get("muscles", [])), "equipment": sorted(set(ex.get("equipment", []))),
        "locations": sorted(set(ex.get("locations", []))), "level": ex["level"], "impact": ex["impact"],
        "kneeFriendly": bool(ex.get("knee_friendly")), "backFriendly": bool(ex.get("back_friendly")),
        "wristFriendly": bool(ex.get("wrist_friendly")), "cues": cues(ex),
        "media": media_for(ex["id"], library, media_out), "station": station(ex),
    }


# --- Equipment --------------------------------------------------------------------------------------------------------
# The kit pickers' catalogue (EquipmentDef), curated by hand in tools/equipment.json and copied into every pack.
EQUIPMENT_JSON = os.path.join(os.path.dirname(os.path.abspath(__file__)), "equipment.json")
EQUIPMENT_ID_RE = re.compile(r"[a-z0-9_]{1,40}")
EQUIPMENT_GROUPS = ("Free weights", "Machines", "Cardio", "Bodyweight & bars", "Small kit", "Recovery")


def equipment(path=EQUIPMENT_JSON):
    """The curated equipment list, checked: safe unique ids, known groups and place kinds."""
    with open(path) as f:
        items = json.load(f)["equipment"]
    seen = set()
    out = []
    for e in items:
        if not isinstance(e.get("id"), str) or not EQUIPMENT_ID_RE.fullmatch(e["id"]) or e["id"] in seen:
            raise SystemExit(f"error: equipment id {str(e.get('id'))[:40]!r} must be unique and match [a-z0-9_]{{1,40}}")
        if e.get("group") not in EQUIPMENT_GROUPS or not set(e.get("popularAt", [])) <= {"gym", "home", "outdoor"}:
            raise SystemExit(f"error: equipment {e['id']}: bad group or popularAt")
        seen.add(e["id"])
        out.append({"id": e["id"], "name": e["name"], "group": e["group"], "synonyms": list(e.get("synonyms", [])),
                    "popularAt": sorted(set(e.get("popularAt", []))), "order": int(e.get("order", 0))})
    return out


def inside(child, parent):
    child, parent = os.path.realpath(child), os.path.realpath(parent)
    return os.path.commonpath([child, parent]) == parent


def build(library, out, version, created_at):
    if inside(out, library):
        raise SystemExit("error: --out must not be inside the library (it is read-only)")
    with open(os.path.join(library, "catalogue.json")) as f:
        catalogue = json.load(f)
    entries = catalogue["exercises"] if isinstance(catalogue, dict) else catalogue
    for e in entries:
        if not isinstance(e.get("id"), str) or not ID_RE.fullmatch(e["id"]):
            raise SystemExit(f"error: exercise id {str(e.get('id'))[:40]!r} must match [a-z0-9_]{{1,64}}")
    ids = [e["id"] for e in entries]
    if len(ids) != len(set(ids)):
        raise SystemExit("error: duplicate exercise ids in catalogue.json")
    for e in entries:
        if e.get("level") not in ("beginner", "intermediate", "advanced") or e.get("impact") not in ("low", "high"):
            raise SystemExit(f"error: {e['id']}: bad level or impact")
    media_out = os.path.join(out, "media")
    os.makedirs(media_out, exist_ok=True)
    exercises = [exercise(e, library, media_out) for e in entries]
    patterns = {e["pattern"] for e in exercises}
    for p in PROGRAMS:
        for s in p["sessions"]:
            for sl in s["slots"]:
                if sl["pattern"] not in patterns:
                    print(f"note: {p['id']}/{s['name']}: no '{sl['pattern']}' exercise; the engine falls back", file=sys.stderr)
    manifest = {"version": version, "createdAt": created_at, "exercises": exercises, "programs": PROGRAMS,
                "meals": MEALS, "storefront": STOREFRONT, "equipment": equipment(), "cardioProgrammes": CARDIO_PROGRAMMES}
    tmp = os.path.join(out, ".manifest.json.tmp")
    with open(tmp, "w") as f:
        json.dump(manifest, f, indent=1, ensure_ascii=False, sort_keys=False)
        f.write("\n")
    os.replace(tmp, os.path.join(out, "manifest.json"))
    return manifest


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--library", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--version", type=int, required=True, help="pack version; must be above the installed one")
    ap.add_argument("--created-at", default=None, help="ISO time for the manifest (default: now, UTC)")
    a = ap.parse_args(argv)
    if a.version < 1:
        raise SystemExit("error: --version must be at least 1")
    created = a.created_at or datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    m = build(a.library, a.out, a.version, created)
    loops = sum(1 for e in m["exercises"] for r in e["media"].values() if r["loop"])
    stills = sum(len(e["media"]) for e in m["exercises"])
    print(f"pack v{m['version']}: {len(m['exercises'])} exercises, {stills} stills, {loops} loops, "
          f"{len(m['programs'])} programmes, {len(m['meals'])} meals, {len(m['equipment'])} kit items, "
          f"{len(m['cardioProgrammes'])} cardio programmes -> {a.out}")


if __name__ == "__main__":
    main()
