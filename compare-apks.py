"""Compare APK contents after separately verifying the publisher signature."""
from hashlib import sha256
import re
import sys
from zipfile import ZipFile


def payload(path):
    entries = {}
    with ZipFile(path) as archive:
        for entry in archive.infolist():
            name = entry.filename
            if re.fullmatch(r"META-INF/(MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", name):
                continue
            if name in entries:
                raise SystemExit("Duplicate APK entry: " + name)
            entries[name] = sha256(archive.read(entry)).digest()
    if not {"AndroidManifest.xml", "classes.dex", "resources.arsc"} <= entries.keys():
        raise SystemExit("Incomplete APK")
    return entries


if len(sys.argv) != 3:
    raise SystemExit("Usage: python3 compare-apks.py official.apk local.apk")
a, b = map(payload, sys.argv[1:])
diff = sorted(name for name in a.keys() | b.keys() if a.get(name) != b.get(name))
if diff:
    raise SystemExit("Different or missing entries: " + ", ".join(diff))
print(f"All {len(a)} APK payload entries match.")
