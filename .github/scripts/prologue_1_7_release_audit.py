#!/usr/bin/env python3
"""Static audit for the Prologue 1.7.0 R8 release artifact."""
from __future__ import annotations

import argparse
import os
import re
import shutil
import zipfile
import subprocess
from pathlib import Path


def find_tool(name: str) -> str:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk"
    candidates = sorted(Path(sdk, "build-tools").glob(f"*/{name}"), reverse=True)
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    found = shutil.which(name)
    if found:
        return found
    raise SystemExit(f"tool not found: {name}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--mapping-dir", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    lines: list[str] = []
    errors: list[str] = []

    def log(message: str) -> None:
        print(message)
        lines.append(message)

    badging = subprocess.check_output([find_tool("aapt2"), "dump", "badging", str(args.apk)], text=True, errors="replace")
    package = re.search(r"package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", badging)
    if not package:
        errors.append("unable to parse APK package metadata")
    else:
        name, code, version = package.groups()
        log(f"package={name} versionCode={code} versionName={version}")
        if (name, code, version) != ("com.void.prologue", "10700", "1.7.0"):
            errors.append(f"unexpected package/version: {(name, code, version)}")
    for line in badging.splitlines():
        if line.startswith(("sdkVersion:", "targetSdkVersion:", "application-label:", "native-code:")):
            log(line)
    if "sdkVersion:'28'" not in badging and "minSdkVersion:'28'" not in badging:
        errors.append("minSdk is not 28")
    if "targetSdkVersion:'36'" not in badging:
        errors.append("targetSdk is not 36")

    mapping = args.mapping_dir / "mapping.txt"
    seeds = args.mapping_dir / "seeds.txt"
    usage = args.mapping_dir / "usage.txt"
    configuration = args.mapping_dir / "configuration.txt"
    for path in (mapping, seeds, usage):
        if not path.is_file() or path.stat().st_size == 0:
            errors.append(f"missing or empty R8 output: {path}")
    log(f"mapping={mapping.stat().st_size if mapping.is_file() else 0} bytes")
    log(f"seeds={seeds.stat().st_size if seeds.is_file() else 0} bytes")
    log(f"usage={usage.stat().st_size if usage.is_file() else 0} bytes")
    log(f"configuration={configuration.stat().st_size if configuration.is_file() else 0} bytes")
    if mapping.is_file():
        text = mapping.read_text(encoding="utf-8", errors="replace")
        class_lines = [line for line in text.splitlines() if line and not line.startswith((" ", "#")) and " -> " in line and line.endswith(":")]
        renamed = []
        for line in class_lines:
            left, right = line[:-1].split(" -> ", 1)
            if left != right:
                renamed.append((left, right))
        her_classes = [(left, right) for left, right in renamed if left.startswith("com.dsh.unzip.ui.her.")]
        app_classes = [(left, right) for left, right in renamed if left.startswith(("moe.ouom.neriplayer.", "com.dsh.unzip."))]
        log(f"mapped_classes={len(class_lines)} renamed_classes={len(renamed)} renamed_app_classes={len(app_classes)} renamed_her_classes={len(her_classes)}")
        if not her_classes:
            errors.append("R8 did not rename any Prologue Her classes; minification may not be active")
        # The Gson boundary must retain field names and constructors for the Her state model.
        for class_name in ("com.dsh.unzip.ui.her.HerState", "com.dsh.unzip.ui.her.HerSecrets", "com.dsh.unzip.ui.her.HerPersona", "com.dsh.unzip.ui.her.HerMemory"):
            match = re.search(rf"^{re.escape(class_name)} -> ([^:]+):$", text, re.M)
            if not match:
                errors.append(f"mapping missing Gson model class: {class_name}")
                continue
            log(f"gson_model_mapping: {class_name} -> {match.group(1)}")
            for field in ("scopeId", "memories", "content", "portraitBase64", "updatedAt"):
                if re.search(rf"^    [^\n]*\b{field}\b -> {field}$", text, re.M):
                    log(f"  kept_field={field}")
        log(f"her_mapping_sample={her_classes[:5]}")
    # R8 mapping omits identity members, so also verify the Gson field names survive in DEX.
    with zipfile.ZipFile(args.apk) as archive:
        dex_blob = b"".join(archive.read(name) for name in archive.namelist() if re.fullmatch(r"classes\d*\.dex", name))
    for field_name in ("memories", "messages", "portraitBase64", "content", "schemaVersion"):
        present = field_name.encode() in dex_blob
        log(f"dex_gson_field[{field_name}]={present}")
        if not present:
            errors.append(f"Gson field name missing from release DEX: {field_name}")
    resource_dump = subprocess.check_output([find_tool("aapt2"), "dump", "resources", str(args.apk)], text=True, errors="replace")
    for needle in ("mipmap/ic_launcher", "mipmap/ic_launcher_round"):
        present = needle in resource_dump
        log(f"resource[{needle}]={present}")
        if not present:
            errors.append(f"dynamic launcher resource missing: {needle}")
    log(f"apk_size={args.apk.stat().st_size}")

    args.out.parent.mkdir(parents=True, exist_ok=True)
    with args.out.open("w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")
        handle.write(f"errors={errors}\n")
    if errors:
        for error in errors:
            print(f"ERROR: {error}")
        raise SystemExit(1)
    print("release audit OK")


if __name__ == "__main__":
    main()
