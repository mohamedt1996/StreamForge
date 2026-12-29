#!/usr/bin/env python3
"""Turns strings.tsv into the files the apps read. Run it after editing the table, then commit the result.

Android: assets/i18n/<language>.json, read by core/I18n.kt (keys in lower case).
Apple:   Resources/<language>.lproj/Localizable.strings, read by SwiftUI's Text and String(localized:).
Texts that are not in the table stay in English.
"""
import csv, itertools, json, pathlib, re, sys
sys.path.insert(0, str(pathlib.Path(__file__).parent))
root = pathlib.Path(__file__).resolve().parent.parent
rows = list(csv.reader(open(root / "Localization/strings.tsv", encoding="utf-8"), delimiter="\t", quoting=csv.QUOTE_NONE))
languages, rows = rows[0][1:], rows[1:]


def apple_variants(key, value):
    """Swift names a number %lld and a text %@ in the key; the table doesn't say which, so both are written."""
    n = key.count("%s")
    # A percent sign of its own is doubled only in texts that have placeholders.
    fix = lambda t: re.sub(r"%(?!s)", "%%", t) if n else t
    key, value = fix(key), fix(value)
    for kinds in itertools.product(["%@", "%lld"], repeat=n):
        k, v = key, value
        for kind in kinds:
            k, v = k.replace("%s", kind, 1), v.replace("%s", kind, 1)
        yield k, v


for i, lang in enumerate(languages, 1):
    for r in rows:
        assert r[0].count("%s") == r[i].count("%s"), f"placeholders differ: {r[0]} ({lang})"
    out = root / f"android/app/src/main/assets/i18n/{lang}.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    table = {r[0].lower(): r[i] for r in rows}
    out.write_text(json.dumps(table, ensure_ascii=False, indent=0, sort_keys=True) + "\n", encoding="utf-8")
    # Apple keys are case-sensitive and both spellings of a title occur ("Up Next", "Up next").
    keys = {}
    for r in rows:
        for spelling in {r[0], r[0][0] + r[0][1:].lower()}:
            for k, v in apple_variants(spelling, r[i]):
                keys.setdefault(k, v)
        for k, v in apple_variants(r[0], r[i]):
            keys[k] = v
    esc = lambda t: t.replace("\\", "\\\\").replace('"', '\\"')
    out = root / f"Resources/{lang}.lproj/Localizable.strings"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("/* Made by Localization/generate.py */\n" + "".join(f'"{esc(k)}" = "{esc(v)}";\n' for k, v in sorted(keys.items())), encoding="utf-8")

# Without this file iOS would treat the app as having no English, and could pick another of the person's languages.
out = root / "Resources/en.lproj/Localizable.strings"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text('/* Made by Localization/generate.py: English is the text in the code. */\n"OK" = "OK";\n', encoding="utf-8")
