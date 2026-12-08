#!/usr/bin/env python3
"""Apply the Vantage setting defaults in vantage/defaults.tsv to the YouTube settings.

Usage: apply-defaults.py [--check]

Upstream declares every YouTube setting in the Kotlin files under SETTINGS_DIR, as a
call that names its default before its key:

    val hidePlayables by
        toggle(
            default = false,
            key = "revanced_hide_playables",

For every row this rewrites that `default = <upstream default>` to the Vantage
default. A row must match exactly once: a miss (upstream renamed the key, changed
its default, reordered the arguments, or dropped the choice) exits non-zero and
lists every failing row. Only the YouTube settings are read, so a key YouTube Music
also uses (revanced_change_start_page) is left alone there.
--check validates without writing.
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
TABLE = ROOT / "vantage" / "defaults.tsv"
SETTINGS_DIR = ROOT / "apps/youtube/settings/src/main/kotlin/app/morphe/extension/youtube/settings"
DEFAULT = "default = "
DECLARATION = "\n    val "


def find_default(source: str, key: str, old: str, new: str):
    """Returns (start, end) of the default's value in source, or an error string."""
    key_at = source.find(f'key = "{key}"')
    start = source.rfind(DEFAULT, 0, key_at)
    declared = source.rfind(DECLARATION, 0, key_at)
    if start < 0 or start < declared or 'key = "' in source[start:key_at]:
        return "no `default =` before the key in its own declaration"
    start += len(DEFAULT)
    if not source.startswith(old + ",", start):
        found = source[start:source.find("\n", start)].rstrip(",")
        return f"upstream default is {found}, the table expects {old}"
    if new.startswith('"'):
        end = source.find(DECLARATION, key_at)
        if f"Choice({new}," not in source[declared:end if end >= 0 else len(source)]:
            return f"{new} is not one of the setting's choices"
    return start, start + len(old)


def main() -> int:
    check_only = "--check" in sys.argv[1:]
    sources = {path: path.read_text(encoding="utf-8") for path in sorted(SETTINGS_DIR.glob("*.kt"))}
    if not sources:
        print(f"Vantage defaults FAILED - no settings files in {SETTINGS_DIR}", file=sys.stderr)
        return 1
    errors = []
    changed = set()
    applied = 0
    seen = set()
    for number, line in enumerate(TABLE.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 3 or not all(p.strip() for p in parts):
            errors.append(f"defaults.tsv:{number}: expected 3 TAB separated columns")
            continue
        key, old, new = (p.strip() for p in parts)
        if key in seen:
            errors.append(f"defaults.tsv:{number}: duplicate key {key}")
            continue
        seen.add(key)
        needle = f'key = "{key}"'
        hits = [(path, text.count(needle)) for path, text in sources.items() if needle in text]
        if len(hits) != 1 or hits[0][1] != 1:
            total = sum(count for _, count in hits)
            errors.append(f"defaults.tsv:{number}: {needle} found {total} times in the YouTube settings, expected 1")
            continue
        path = hits[0][0]
        result = find_default(sources[path], key, old, new)
        if isinstance(result, str):
            errors.append(f"defaults.tsv:{number}: {key}: {result} ({path.name})")
            continue
        start, end = result
        sources[path] = sources[path][:start] + new + sources[path][end:]
        changed.add(path)
        applied += 1
        print(f"  {key}: {old} -> {new}")
    if errors:
        print("Vantage defaults FAILED - update vantage/defaults.tsv to match upstream:", file=sys.stderr)
        for error in errors:
            print(f"  {error}", file=sys.stderr)
        return 1
    if not check_only:
        for path in sorted(changed):
            path.write_text(sources[path], encoding="utf-8")
    print(f"Vantage defaults: {applied} {'validated' if check_only else 'applied'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
