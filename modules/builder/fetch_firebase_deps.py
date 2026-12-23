#!/usr/bin/env python3
"""
fetch_firebase_deps.py - Downloads and extracts official Firebase Crashlytics
Android SDK dependencies (AARs & JARs) for Gradle-free builds with javac/D8/aapt.

Outputs under <dest> (default: cache/firebase_deps):
  - jars/        All JARs and extracted AAR classes.jar (deduplicated)
  - res/         Extracted AAR res/ directories (for aapt -S overlay)
  - manifests/   Extracted AAR AndroidManifest.xml files (for manifest merging)
  - jni/         Extracted arm64-v8a native libs (if any)
  - assets/      Extracted AAR assets/ (if any)
  - r_txt/       Extracted AAR R.txt files (if any)
  - manifest_summary.json  Discovered services, providers, receivers, meta-data, permissions
  - deps.json    Resolved artifact coordinates and versions
"""
import json
import os
import shutil
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from collections import deque

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_ROOT = os.path.dirname(os.path.dirname(SCRIPT_DIR))
DEFAULT_DEST = os.path.join(PROJECT_ROOT, "cache", "firebase_deps")

REPOS = [
    "https://dl.google.com/dl/android/maven2",
    "https://repo1.maven.org/maven2",
]

ROOT_DEPS = [
    ("com.google.firebase", "firebase-crashlytics", "21.1.1", "aar"),
]

# Pure KMP metadata/common artifacts that duplicate JVM artifacts or contain no bytecode.
SKIP_ARTIFACTS = {
    ("org.jetbrains.kotlin", "kotlin-stdlib-common"),
    ("androidx.annotation", "annotation"),  # annotation-jvm carries the classes
    ("androidx.datastore", "datastore"),
    ("androidx.datastore", "datastore-core"),
    ("androidx.datastore", "datastore-core-jvm"),  # datastore-core-android carries Android + common classes
    ("androidx.datastore", "datastore-core-okio"),
    ("androidx.datastore", "datastore-preferences"),
    ("androidx.datastore", "datastore-preferences-core"),
    ("com.squareup.okio", "okio"),
    ("org.jetbrains.kotlinx", "atomicfu"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-core"),
    ("org.jetbrains.kotlinx", "kotlinx-serialization-core"),
    ("org.jetbrains.kotlinx", "kotlinx-serialization-json"),
    ("org.jetbrains.kotlinx", "kotlinx-serialization-protobuf"),
}

# Pin exact aligned versions where transitive deps disagree across BOM versions.
VERSION_OVERRIDES = {
    ("org.jetbrains.kotlinx", "kotlinx-serialization-core-jvm"): "1.8.1",
    ("org.jetbrains.kotlinx", "kotlinx-serialization-json-jvm"): "1.8.1",
    ("org.jetbrains.kotlinx", "kotlinx-serialization-protobuf-jvm"): "1.7.3",
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm"): "1.10.2",
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-play-services"): "1.10.2",
}

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def strip_ns(tag):
    return tag.split("}", 1)[-1] if "}" in tag else tag


def version_tuple(s):
    out = []
    for p in s.replace("-", ".").split("."):
        try:
            out.append((0, int(p)))
        except ValueError:
            out.append((1, p))
    return out


def fetch_url(url, timeout=30):
    req = urllib.request.Request(url, headers={"User-Agent": "agy-firebase-fetcher/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def fetch_pom(g, a, v, cache):
    key = (g, a, v)
    if key in cache:
        return cache[key]
    rel = f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom"
    for r in REPOS:
        try:
            data = fetch_url(f"{r}/{rel}", timeout=20)
            cache[key] = (data, r)
            return data, r
        except Exception:
            continue
    cache[key] = (None, None)
    return None, None


def get_pom_info(g, a, v, cache):
    data, repo = fetch_pom(g, a, v, cache)
    if not data:
        return [], "jar", None
    root = ET.fromstring(data)
    packaging = "jar"
    props = {}
    dep_mgmt = {}
    deps = []
    for ch in root:
        t = strip_ns(ch.tag)
        if t == "packaging":
            packaging = (ch.text or "jar").strip()
        elif t == "properties":
            for p in ch:
                props[strip_ns(p.tag)] = (p.text or "").strip()
        elif t == "dependencyManagement":
            for dm in ch:
                if strip_ns(dm.tag) == "dependencies":
                    for d in dm:
                        if strip_ns(d.tag) == "dependency":
                            info = {strip_ns(x.tag): (x.text or "").strip() for x in d}
                            dep_mgmt[(info.get("groupId"), info.get("artifactId"))] = info.get("version", "")
        elif t == "dependencies":
            for d in ch:
                if strip_ns(d.tag) == "dependency":
                    info = {strip_ns(x.tag): (x.text or "").strip() for x in d}
                    scope = info.get("scope", "compile")
                    opt = info.get("optional", "false")
                    if scope in ("compile", "runtime") and opt != "true":
                        dg, da = info.get("groupId"), info.get("artifactId")
                        dv = info.get("version") or dep_mgmt.get((dg, da), "")
                        for k, val in props.items():
                            dv = dv.replace(f"${{{k}}}", val)
                        if dv.startswith("[") and dv.endswith("]"):
                            dv = dv[1:-1].split(",")[0]
                        dt = info.get("type", "jar")
                        deps.append((dg, da, dv, dt))
    return deps, packaging, repo


def resolve_all():
    pom_cache = {}
    chosen = {}
    q = deque(ROOT_DEPS)
    while q:
        g, a, v, t = q.popleft()
        if (g, a) in VERSION_OVERRIDES:
            v = VERSION_OVERRIDES[(g, a)]
        if not v or "${" in v:
            continue
        key = (g, a)
        if key in chosen:
            if version_tuple(v) <= version_tuple(chosen[key][0]):
                continue
        deps, pkg, repo = get_pom_info(g, a, v, pom_cache)
        if not repo:
            continue
        chosen[key] = (v, pkg if pkg in ("aar", "jar") else t, repo)
        for dg, da, dv, dt in deps:
            if (dg, da) == ("org.jetbrains.kotlin", "kotlin-stdlib-common"):
                continue
            q.append((dg, da, dv, dt))
    return chosen


def parse_manifest_components(manifest_path, artifact_name):
    result = {
        "artifact": artifact_name,
        "package": "",
        "permissions": [],
        "services": [],
        "providers": [],
        "receivers": [],
        "activities": [],
        "meta_data": [],
    }
    try:
        tree = ET.parse(manifest_path)
        root = tree.getroot()
    except Exception:
        return result
    result["package"] = root.attrib.get("package", "")
    for el in root:
        tag = strip_ns(el.tag)
        if tag == "uses-permission":
            name = el.attrib.get(ANDROID_NS + "name")
            if name:
                result["permissions"].append(name)
        elif tag == "application":
            for child in el:
                ctag = strip_ns(child.tag)
                raw = ET.tostring(child, encoding="unicode")
                if ctag == "service":
                    result["services"].append(raw)
                elif ctag == "provider":
                    result["providers"].append(raw)
                elif ctag == "receiver":
                    result["receivers"].append(raw)
                elif ctag == "activity":
                    result["activities"].append(raw)
                elif ctag == "meta-data":
                    result["meta_data"].append(raw)
    return result


def main():
    dest = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_DEST
    raw_dir = os.path.join(dest, "raw")
    jars_dir = os.path.join(dest, "jars")
    res_dir = os.path.join(dest, "res")
    manifests_dir = os.path.join(dest, "manifests")
    jni_dir = os.path.join(dest, "jni")
    assets_dir = os.path.join(dest, "assets")
    r_txt_dir = os.path.join(dest, "r_txt")

    for d in (raw_dir, jars_dir, res_dir, manifests_dir, jni_dir, assets_dir, r_txt_dir):
        os.makedirs(d, exist_ok=True)

    # If already fetched, skip network.
    deps_json = os.path.join(dest, "deps.json")
    if os.path.isfile(deps_json) and "--force" not in sys.argv:
        print(f"[OK] [fetch_firebase_deps] Using cached dependencies in {dest}")
        return

    print("[*] [fetch_firebase_deps] Resolving Firebase Crashlytics dependency tree...")
    chosen = resolve_all()
    print(f"[*] [fetch_firebase_deps] Resolved {len(chosen)} artifacts.")

    # Clear extracted dirs on fresh fetch
    for d in (jars_dir, res_dir, manifests_dir, jni_dir, assets_dir, r_txt_dir):
        shutil.rmtree(d, ignore_errors=True)
        os.makedirs(d, exist_ok=True)

    manifest_summary = []
    deps_records = []

    for (g, a), (v, pkg, repo) in sorted(chosen.items()):
        if (g, a) in SKIP_ARTIFACTS:
            continue
        fname = f"{g}.{a}-{v}.{pkg}"
        rel = f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.{pkg}"
        url = f"{repo}/{rel}"
        out_path = os.path.join(raw_dir, fname)
        if not os.path.isfile(out_path):
            print(f"    downloading {g}:{a}:{v} [{pkg}]")
            try:
                data = fetch_url(url, timeout=60)
            except Exception as exc:
                print(f"    [SKIP] {g}:{a}:{v} ({exc})")
                continue
            with open(out_path, "wb") as f:
                f.write(data)

        deps_records.append({"group": g, "artifact": a, "version": v, "type": pkg, "file": fname})

        if pkg == "jar":
            # Only copy jars that actually contain .class files
            try:
                with zipfile.ZipFile(out_path, "r") as z:
                    has_class = any(n.endswith(".class") for n in z.namelist())
                if has_class:
                    shutil.copy2(out_path, os.path.join(jars_dir, fname))
            except Exception:
                pass
        elif pkg == "aar":
            art_key = f"{g}.{a}-{v}"
            try:
                with zipfile.ZipFile(out_path, "r") as z:
                    names = z.namelist()
                    if "classes.jar" in names:
                        jar_out = os.path.join(jars_dir, f"{art_key}.jar")
                        with z.open("classes.jar") as src, open(jar_out, "wb") as dst:
                            shutil.copyfileobj(src, dst)
                    # Extract nested libs/*.jar if present
                    for n in names:
                        if n.startswith("libs/") and n.endswith(".jar"):
                            lib_name = os.path.basename(n)
                            jar_out = os.path.join(jars_dir, f"{art_key}.{lib_name}")
                            with z.open(n) as src, open(jar_out, "wb") as dst:
                                shutil.copyfileobj(src, dst)
                    if "AndroidManifest.xml" in names:
                        m_out = os.path.join(manifests_dir, f"{art_key}.xml")
                        with z.open("AndroidManifest.xml") as src, open(m_out, "wb") as dst:
                            shutil.copyfileobj(src, dst)
                        manifest_summary.append(parse_manifest_components(m_out, art_key))
                    if "R.txt" in names:
                        r_out = os.path.join(r_txt_dir, f"{art_key}.txt")
                        with z.open("R.txt") as src, open(r_out, "wb") as dst:
                            shutil.copyfileobj(src, dst)
                    # Extract res/
                    res_entries = [n for n in names if n.startswith("res/") and not n.endswith("/")]
                    if res_entries:
                        a_res = os.path.join(res_dir, art_key)
                        for n in res_entries:
                            target = os.path.join(a_res, n[4:])
                            os.makedirs(os.path.dirname(target), exist_ok=True)
                            with z.open(n) as src, open(target, "wb") as dst:
                                shutil.copyfileobj(src, dst)
                    # Extract jni/arm64-v8a/
                    for n in names:
                        if n.startswith("jni/arm64-v8a/") and n.endswith(".so"):
                            target = os.path.join(jni_dir, "arm64-v8a", os.path.basename(n))
                            os.makedirs(os.path.dirname(target), exist_ok=True)
                            with z.open(n) as src, open(target, "wb") as dst:
                                shutil.copyfileobj(src, dst)
                    # Extract assets/
                    for n in names:
                        if n.startswith("assets/") and not n.endswith("/"):
                            target = os.path.join(assets_dir, n[7:])
                            os.makedirs(os.path.dirname(target), exist_ok=True)
                            with z.open(n) as src, open(target, "wb") as dst:
                                shutil.copyfileobj(src, dst)
            except Exception as exc:
                print(f"    [WARN] failed extracting {fname}: {exc}")

    with open(os.path.join(dest, "manifest_summary.json"), "w", encoding="utf-8") as f:
        json.dump(manifest_summary, f, indent=2)
    with open(deps_json, "w", encoding="utf-8") as f:
        json.dump(deps_records, f, indent=2)

    jar_count = len([x for x in os.listdir(jars_dir) if x.endswith(".jar")])
    print(f"[OK] [fetch_firebase_deps] Extracted {jar_count} JARs into {jars_dir}")


if __name__ == "__main__":
    main()
