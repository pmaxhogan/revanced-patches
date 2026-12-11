#!/usr/bin/env python3
"""Check a built bundle before it is published or uploaded.

Usage: check-bundle.py <bundle-list.json> <expected signer public key> <expected version>

The JSON is the output of `reseam bundle list --json --trust <key> <bundle>`. Fails
unless the bundle is signed by the expected key, carries the expected version, and
holds the patches the Vantage builder cannot build without.
"""
import json
import sys

# One patch per app the Vantage builder patches, plus the four Vantage-only ones.
REQUIRED = (
    "Settings for YouTube",
    "Settings for YouTube Music",
    "GmsCore support",
    # Vantage-only YouTube Music patches (apps/vantage-music/patch).
    "Keep playback on activity destroy",
    "Play videos Music marks unavailable",
    "Seek buttons for long tracks",
    # Vantage-only YouTube patch (apps/vantage-youtube/patch).
    "AI titles for DeArrow",
)


def main() -> int:
    listing = json.load(open(sys.argv[1], encoding="utf-8"))
    want, version = sys.argv[2], sys.argv[3]
    bundles = listing["bundles"]
    if len(bundles) != 1:
        print(f"bundle check FAILED: expected one bundle, the listing has {len(bundles)}", file=sys.stderr)
        return 1
    bundle = bundles[0]
    print({key: value for key, value in bundle.items() if not isinstance(value, (list, dict))})
    problems = []
    if bundle.get("public_key") != want:
        problems.append(f"signed by {bundle.get('public_key')}, vantage/bundle-pubkey.txt says {want}")
    if bundle.get("trusted") is not True:
        problems.append("the listing does not report the signer as trusted")
    if bundle.get("problem"):
        problems.append(f"the bundle reports a problem: {bundle['problem']}")
    if bundle.get("version") != version:
        problems.append(f"bundle version is {bundle.get('version')}, expected {version}")
    names = {patch["name"] for patch in listing["patches"]}
    problems += [f"patch {name!r} is missing from the bundle" for name in REQUIRED if name not in names]
    print(f"{len(listing['patches'])} patches")
    if problems:
        print("bundle check FAILED: " + "; ".join(problems), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
