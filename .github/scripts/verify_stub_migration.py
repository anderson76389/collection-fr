#!/usr/bin/env python3
"""Verify local stub provenance, host ABI, and unchanged extension metadata.

No signing secrets are needed. Candidate APKs/JARs are never published here.
The official Android Context class replaces the upstream dummy Context.java.
"""
import argparse
import io
import json
import re
import struct
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path

from catalogue import EXPECTED_COUNT

ROOT = Path(__file__).resolve().parents[2]
VENDOR = ROOT / "vendor/extensions-lib"
SOURCE_PREFIX = "library/src/main/"
CONTEXT = "java/android/content/Context.java"
STUB_NAMESPACES = ("androidx/preference/", "eu/kanade/tachiyomi/")
EXCLUDED = ("eu/kanade/tachiyomi/extensions/",)


def verify_sources():
    provenance = json.loads((VENDOR / "provenance.json").read_text())
    assert {item["api"] for item in provenance} == {"v14", "v16"}
    for item in provenance:
        directory = VENDOR / "stubs" / item["api"] / "src/main"
        expected = {}
        with tarfile.open(VENDOR / item["source_archive"], "r:gz") as archive:
            for member in archive.getmembers():
                if not member.isfile() or SOURCE_PREFIX not in member.name:
                    continue
                path = member.name.split(SOURCE_PREFIX, 1)[1]
                if path == CONTEXT:
                    continue
                assert path not in expected
                expected[path] = archive.extractfile(member).read()
        actual = {f.relative_to(directory).as_posix(): f.read_bytes()
                  for f in directory.rglob("*") if f.is_file()}
        assert len(expected) >= 25, "Incomplete source archive"
        assert expected.keys() == actual.keys(), (
            item["api"], sorted(expected.keys() - actual.keys()), sorted(actual.keys() - expected.keys())
        )
        for path, data in expected.items():
            assert actual[path] == data, f"Vendored source differs: {item['api']}/{path}"
        print(f"OK {item['api']}: {len(actual)} local source files match pinned archive")
    return provenance


def stub_classes(jar):
    with zipfile.ZipFile(jar) as archive:
        return {
            name[:-6].replace("/", ".") for name in archive.namelist()
            if name.endswith(".class") and name.startswith(STUB_NAMESPACES)
            and not name.startswith(EXCLUDED)
        }


def binary_api(jar, classes):
    output = subprocess.check_output(
        ["javap", "-protected", "-s", "-classpath", str(jar), *sorted(classes)],
        text=True,
    )
    result = {}
    current = None
    declaration = None
    for raw in output.splitlines():
        line = raw.strip()
        if raw and not raw[0].isspace() and line.endswith("{"):
            match = re.search(r"\b(?:class|interface|enum)\s+([^\s<{]+)", line)
            if match:
                current = match.group(1)
                result[current] = {("class", line)}
        elif line == "}":
            current = None
        elif current and line.endswith(";") and not line.startswith("descriptor:"):
            declaration = line[:-1]
        elif current and declaration and line.startswith("descriptor:"):
            name = declaration.split("(", 1)[0].split()[-1]
            access = "public" if declaration.startswith("public ") else "protected" if declaration.startswith("protected ") else ""
            result[current].add((access, "static" in declaration.split(), name, line))
            declaration = None
    assert classes <= result.keys(), f"javap did not inspect {classes - result.keys()}"
    return result


def verify_abi(provenance):
    all_stubs = set()
    with tempfile.TemporaryDirectory() as temp:
        temp = Path(temp)
        for item in provenance:
            api, revision = item["api"], item["revision"]
            old = VENDOR / "maven/com/github/keiyoushi/extensions-lib" / revision / f"extensions-lib-{revision}.aar"
            new = ROOT / "stub" / api / "build/outputs/aar" / f"{api}-release.aar"
            assert new.is_file(), f"Stub module was not compiled: {new}"
            jars = []
            for label, file in (("original", old), ("local", new)):
                jar = temp / f"{api}-{label}.jar"
                with zipfile.ZipFile(file) as aar:
                    jar.write_bytes(aar.read("classes.jar"))
                jars.append(jar)
            old_classes, new_classes = map(stub_classes, jars)
            assert old_classes <= new_classes, f"{api} missing classes: {old_classes - new_classes}"
            before = binary_api(jars[0], old_classes)
            after = binary_api(jars[1], old_classes)
            for name in sorted(old_classes):
                missing = before[name] - after[name]
                assert not missing, f"{api}: changed host ABI {name}: {missing}"
            all_stubs.update(old_classes | new_classes)
            print(f"OK {api}: {len(old_classes)} original classes and JVM APIs preserved")
    return {"L" + name.replace(".", "/") + ";" for name in all_stubs}


def dex_definitions(data):
    # The class_defs table contains actual definitions rather than references.
    assert data.startswith(b"dex\n")
    u32 = lambda offset: struct.unpack_from("<I", data, offset)[0]
    strings, types, classes = u32(60), u32(68), u32(100)
    for index in range(u32(96)):
        type_index = u32(classes + 32 * index)
        string_index = u32(types + 4 * type_index)
        position = u32(strings + 4 * string_index)
        while data[position] & 0x80:
            position += 1
        position += 1
        end = data.index(b"\0", position)
        yield data[position:end].decode("utf-8", errors="replace")


def verify_extensions(index_path, stubs):
    published = json.loads(index_path.read_text())["extensionList"]["extensions"]
    old = {item["packageName"]: item for item in published}
    files = sorted(ROOT.glob("src/*/*/build/keiyoushi-source-info.json"))
    new = {}
    assert len(old) == len(files) == EXPECTED_COUNT, f"Expected {EXPECTED_COUNT} published and candidate modules"
    for file in files:
        item = json.loads(file.read_text())
        pkg = item["packageName"]
        assert pkg not in new and pkg in old, f"Unexpected package {pkg}"
        new[pkg] = item
        baseline = old[pkg]
        for field in ("versionCode", "versionName", "extensionLib"):
            assert str(item[field]) == str(baseline[field]), f"{pkg}: {field} changed"
        actual_sources = {(str(s["id"]), s["name"], s["lang"], s["baseUrl"]) for s in item["sources"]}
        old_sources = {(str(s["id"]), s["name"], s["language"], s["homeUrl"]) for s in baseline["sources"]}
        assert actual_sources == old_sources, f"{pkg}: source metadata changed"
        module = file.parent.parent
        apks = list(module.glob("build/outputs/apk/release/*.apk"))
        jars = list(module.glob("build/outputs/jar/release/*.jar"))
        assert len(apks) == len(jars) == 1, f"{pkg}: missing or duplicate release output"
        with zipfile.ZipFile(apks[0]) as apk:
            defined = set()
            for name in apk.namelist():
                if re.fullmatch(r"classes\d*\.dex", name):
                    defined.update(dex_definitions(apk.read(name)))
            assert defined, f"{pkg}: no DEX classes"
            assert not (defined & stubs), f"{pkg}: host API leaked into APK"
        with zipfile.ZipFile(jars[0]) as jar:
            defined = {"L" + name[:-6] + ";" for name in jar.namelist() if name.endswith(".class")}
            assert not (defined & stubs), f"{pkg}: host API leaked into JAR"
    assert old.keys() == new.keys()
    print(f"OK: {EXPECTED_COUNT} packages, published versions, source identifiers, URLs and APK/JAR stub isolation unchanged")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--sources-only", action="store_true")
    parser.add_argument("--index", type=Path)
    args = parser.parse_args()
    provenance = verify_sources()
    if args.sources_only:
        return
    assert args.index is not None, "A published index is required for migration checks"
    stubs = verify_abi(provenance)
    verify_extensions(args.index, stubs)


if __name__ == "__main__":
    main()
