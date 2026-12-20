"""Сверка файлов сборки GitHub с подписанным APK из релиза."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile


CERTIFICATE = "c940d08287ffc73aecf908d1f06c011c69d8b4e3e419000c233ed39ab7fde016"
SIGNATURE_FILES = {"META-INF/MANIFEST.MF", "META-INF/SHM-HUB.RSA", "META-INF/SHM-HUB.SF"}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def contents(path):
    result = {}
    with zipfile.ZipFile(path) as apk:
        for entry in apk.infolist():
            require(entry.filename not in result, "Повторяющееся имя файла в APK")
            with apk.open(entry) as f:
                digest = hashlib.sha256()
                for block in iter(lambda: f.read(1024 * 1024), b""):
                    digest.update(block)
            result[entry.filename] = digest.hexdigest()
    require({"AndroidManifest.xml", "classes.dex", "resources.arsc"} <= result.keys(),
            "Не хватает обязательных файлов приложения")
    return result


def compare(unsigned, signed, apksigner):
    check = subprocess.run([apksigner, "verify", "--verbose", "--print-certs", str(signed)],
                           check=True, capture_output=True, text=True)
    lines = check.stdout.splitlines()
    require("Number of signers: 1" in lines and
            "Signer #1 certificate SHA-256 digest: " + CERTIFICATE in lines,
            "Сертификат подписанта отличается от сертификата SHM Hub")
    for v in ("2", "3"):
        require(f"Verified using v{v} scheme (APK Signature Scheme v{v}): true" in lines,
                f"Не подтверждена подпись v{v}")
    original = contents(unsigned)
    release = contents(signed)
    require(not original.keys() & SIGNATURE_FILES, "Ожидался неподписанный APK")
    require(release.keys() - original.keys() == SIGNATURE_FILES,
            "Неожиданный состав добавленных файлов")
    changed = sorted(name for name, digest in original.items() if release.get(name) != digest)
    require(not changed, f"Различаются файлы ({len(changed)}): {changed[:15]!r}")
    return {"files": len(original), "unsigned_sha256": sha(unsigned),
            "release_sha256": sha(signed), "certificate_sha256": CERTIFICATE}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("unsigned", type=Path)
    parser.add_argument("signed", type=Path)
    parser.add_argument("--apksigner", default="apksigner")
    args = parser.parse_args()
    print(json.dumps(compare(args.unsigned, args.signed, args.apksigner), indent=2))
