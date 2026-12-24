#!/usr/bin/env python3
"""Install/upgrade and black-box smoke verification for the signed Prologue 1.7.1 APK."""
from __future__ import annotations

import argparse
import hashlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.void.prologue"
REPORT: list[str] = []


def log(message: str) -> None:
    print(message, flush=True)
    REPORT.append(message)


def run(args: list[str], timeout: int = 180, check: bool = True) -> subprocess.CompletedProcess:
    proc = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=timeout, errors="replace")
    if check and proc.returncode != 0:
        raise RuntimeError(f"command failed ({proc.returncode}): {' '.join(args)}\n{proc.stdout}")
    return proc


def adb(*args: str, timeout: int = 180, check: bool = True) -> subprocess.CompletedProcess:
    return run(["adb", *args], timeout=timeout, check=check)


def shell(command: str, timeout: int = 120, check: bool = True) -> str:
    return adb("shell", command, timeout=timeout, check=check).stdout


def find_sdk_tool(name: str) -> str:
    import os
    import shutil
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk"
    for candidate in sorted(Path(sdk, "build-tools").glob(f"*/{name}"), reverse=True):
        if candidate.is_file():
            return str(candidate)
    found = shutil.which(name)
    if not found:
        raise RuntimeError(f"SDK tool not found: {name}")
    return found


def cert_sha256(apk: Path) -> str:
    proc = subprocess.run(
        [find_sdk_tool("apksigner"), "verify", "--print-certs", str(apk)],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=180, errors="replace",
    )
    output = proc.stdout
    match = re.search(r"(?:V3\.0 Signer:|Signer #\d+|Signer:)[^\n]*certificate SHA-256 digest: ([0-9a-f]{64})", output)
    if proc.returncode != 0 or not match or "DOES NOT VERIFY" in output:
        raise RuntimeError(f"APK signature verification failed for {apk}:\n{output}")
    return match.group(1)


def badging(apk: Path) -> tuple[str, str, str]:
    output = run([find_sdk_tool("aapt2"), "dump", "badging", str(apk)]).stdout
    match = re.search(r"package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", output)
    if not match:
        raise RuntimeError(f"cannot parse package metadata from {apk}")
    return match.groups()  # type: ignore[return-value]


def install(apk: Path) -> None:
    result = adb("install", "-r", str(apk), timeout=240)
    text = result.stdout
    log(f"adb install -r {apk.name}: {text.strip()}")
    if "Success" not in text:
        raise RuntimeError(f"install failed for {apk.name}: {text}")


def package_info() -> dict[str, str]:
    text = shell(f"dumpsys package {PACKAGE}")
    info: dict[str, str] = {}
    for key in ("versionCode", "versionName", "firstInstallTime", "lastUpdateTime"):
        match = re.search(rf"{key}=([^\s]+)", text)
        if match:
            info[key] = match.group(1)
    return info


def ui_dump(report_dir: Path, label: str) -> ET.Element:
    for attempt in range(8):
        adb("shell", "uiautomator", "dump", "/sdcard/release_ui.xml", timeout=60, check=False)
        xml = adb("exec-out", "cat", "/sdcard/release_ui.xml", timeout=60, check=False).stdout
        if "<hierarchy" in xml:
            path = report_dir / f"ui-{label}.xml"
            path.write_text(xml, encoding="utf-8")
            return ET.fromstring(xml)
        time.sleep(1.5)
    raise RuntimeError(f"uiautomator dump failed for {label}")


def texts(root: ET.Element) -> list[str]:
    result: list[str] = []
    for node in root.iter("node"):
        for key in ("text", "content-desc"):
            value = (node.attrib.get(key) or "").strip()
            if value and value not in result:
                result.append(value)
    return result


def find_node(root: ET.Element, label: str) -> ET.Element | None:
    for node in root.iter("node"):
        values = [(node.attrib.get("text") or "").strip(), (node.attrib.get("content-desc") or "").strip()]
        if label in values:
            return node
    return None


def tap(root: ET.Element, label: str) -> None:
    node = find_node(root, label)
    if node is None:
        raise RuntimeError(f"UI element not found: {label}; visible={texts(root)[:40]}")
    match = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not match:
        raise RuntimeError(f"bad bounds for {label}: {node.attrib.get('bounds')}")
    x1, y1, x2, y2 = map(int, match.groups())
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(1.2)


def tap_if_present(root: ET.Element, label: str) -> bool:
    node = find_node(root, label)
    if node is None:
        return False
    match = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not match:
        return False
    x1, y1, x2, y2 = map(int, match.groups())
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(1.2)
    return True


def screenshot(report_dir: Path, name: str) -> None:
    proc = subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60)
    if proc.returncode != 0 or not proc.stdout.startswith(b"\x89PNG"):
        log(f"WARN screenshot failed: {name}")
        return
    (report_dir / f"{name}.png").write_bytes(proc.stdout)
    log(f"screenshot saved: {name}.png ({len(proc.stdout)} bytes)")


def wait_for_text(label: str, timeout: int = 20) -> ET.Element:
    deadline = time.time() + timeout
    last: ET.Element | None = None
    while time.time() < deadline:
        last = ui_dump(REPORT_DIR, "wait")
        if label in texts(last):
            return last
        time.sleep(1.2)
    raise RuntimeError(f"timed out waiting for UI text {label!r}; visible={texts(last)[:40] if last is not None else []}")


def handle_system_dialogs(report_dir: Path, root: ET.Element | None = None) -> ET.Element:
    root = root if root is not None else ui_dump(report_dir, "system")
    for attempt in range(5):
        visible = texts(root)
        if not any("isn't responding" in item for item in visible):
            return root
        if find_node(root, "Wait") is not None:
            tap(root, "Wait")
            log("dismissed system ANR dialog with Wait")
        elif find_node(root, "Close app") is not None:
            tap(root, "Close app")
            log("dismissed system ANR dialog with Close app")
        time.sleep(2.5)
        root = ui_dump(report_dir, f"system-{attempt}")
    return root


def complete_onboarding_if_needed(report_dir: Path) -> ET.Element:
    priority = (
        "Enter 序", "进入序", "Skip anyway", "仍然跳过", "还是跳过", "Not now", "暂不", "稍后", "Skip", "跳过",
        "Continue anyway", "仍然继续",
        "I have read and agree", "我已阅读并同意",
        "Continue", "继续",
    )
    root = ui_dump(report_dir, "flow-0")
    for index in range(45):
        visible = texts(root)
        if any("isn't responding" in item for item in visible):
            root = handle_system_dialogs(report_dir, root)
            # Bring the app back to foreground after dismissing the launcher ANR.
            launch_app()
            root = ui_dump(report_dir, f"flow-{index + 1}")
            continue
        if any("身心" == item or "角色状态中心" in item for item in visible):
            log("onboarding not needed; status center already visible")
            return root
        clicked = False
        for label in priority:
            if find_node(root, label) is not None:
                tap(root, label)
                log(f"onboarding action: {label}")
                clicked = True
                break
        if clicked:
            time.sleep(1.0)
            root = ui_dump(report_dir, f"flow-{index + 1}")
            continue
        if any(("Please read" in item or "请阅读" in item or "Reading" in item) for item in visible):
            time.sleep(2.0)
            root = ui_dump(report_dir, f"flow-{index + 1}")
            continue
        onboarding_markers = (
            "Welcome to Prologue", "Step 1 of 3", "Step 2 of 3", "Step 3 of 3",
            "Look & feel", "Privacy", "Choose language", "You are all set",
            "Final confirmation", "Playback notifications are recommended",
        )
        if any(marker in item for item in visible for marker in onboarding_markers):
            # Page transition, privacy countdown, or a permission confirmation can
            # briefly expose no actionable button; wait for the next frame instead of
            # mistaking onboarding for the app home.
            time.sleep(1.5)
            root = ui_dump(report_dir, f"flow-{index + 1}")
            continue
        # No known onboarding control left: assume we are on the app surface.
        log(f"onboarding loop ended; visible={visible[:50]}")
        return root
    log(f"onboarding loop exhausted; visible={texts(root)[:50]}")
    return root


def launch_app() -> None:
    resolved = shell(f"cmd package resolve-activity --brief {PACKAGE}").strip().splitlines()
    component = resolved[-1].strip() if resolved else ""
    if "/" not in component:
        raise RuntimeError(f"cannot resolve launcher activity: {resolved}")
    log(f"launcher_component={component}")
    out = adb("shell", "am", "start", "-W", "-n", component, timeout=90).stdout
    log(out.strip())
    time.sleep(3)


def verify_sequence(apk_old: Path, apk_new: Path, label: str) -> None:
    log(f"=== upgrade sequence {label}: {apk_old.name} -> {apk_new.name} ===")
    adb("uninstall", PACKAGE, check=False)
    install(apk_old)
    old_info = package_info()
    log(f"old package info: {old_info}")
    install(apk_new)
    new_info = package_info()
    log(f"new package info: {new_info}")
    if new_info.get("versionCode") != "10701" or new_info.get("versionName") != "1.7.1":
        raise RuntimeError(f"unexpected installed version after upgrade: {new_info}")
    if old_info.get("firstInstallTime") != new_info.get("firstInstallTime"):
        raise RuntimeError(f"firstInstallTime changed during upgrade, package may have been reinstalled: {old_info} -> {new_info}")
    log(f"upgrade {label} preserved firstInstallTime")


def main() -> None:
    global REPORT_DIR
    parser = argparse.ArgumentParser()
    parser.add_argument("--input-dir", type=Path, required=True)
    parser.add_argument("--report-dir", type=Path, required=True)
    args = parser.parse_args()
    REPORT_DIR = args.report_dir
    REPORT_DIR.mkdir(parents=True, exist_ok=True)
    input_dir = args.input_dir
    new_apk = input_dir / "NeriPlayer-1.7.1.apk"
    old15 = input_dir / "Prologue-1.5.0-official.apk"
    old16 = input_dir / "NeriPlayer-1.6.0.apk"
    for path in (new_apk, old15, old16):
        if not path.is_file():
            raise SystemExit(f"missing release input: {path}")
    try:
        # Static signature/identity checks before installing anything.
        for path, expected in ((new_apk, ("com.void.prologue", "10701", "1.7.1")), (old15, ("com.void.prologue", "10500", "1.5.0")), (old16, ("com.void.prologue", "10600", "1.6.0"))):
            name, code, version = badging(path)
            cert = cert_sha256(path)
            log(f"apk[{path.name}] package={name} versionCode={code} versionName={version} sha256={hashlib.sha256(path.read_bytes()).hexdigest()} signer_sha256={cert}")
            if (name, code, version) != expected:
                raise RuntimeError(f"APK metadata mismatch for {path.name}: {(name, code, version)} != {expected}")
        cert15 = cert_sha256(old15)
        cert16 = cert_sha256(old16)
        cert17 = cert_sha256(new_apk)
        if not (cert15 == cert16 == cert17):
            raise RuntimeError(f"signing certificate mismatch: 1.5.0={cert15} 1.6.0={cert16} 1.7.1={cert17}")
        log(f"signature_compatibility=OK signer_sha256={cert17}")

        # Wait for emulator boot & unlock.
        adb("wait-for-device", timeout=120)
        deadline = time.time() + 120
        while time.time() < deadline:
            if shell("getprop sys.boot_completed", check=False).strip() == "1":
                break
            time.sleep(2)
        adb("shell", "input", "keyevent", "82")
        adb("shell", "wm", "dismiss-keyguard", check=False)
        for command in (
            "settings put global window_animation_scale 0",
            "settings put global transition_animation_scale 0",
            "settings put global animator_duration_scale 0",
        ):
            adb("shell", command, check=False)

        verify_sequence(old15, new_apk, "1.5.0 -> 1.7.1")
        verify_sequence(old16, new_apk, "1.6.0 -> 1.7.1")

        # Clean install of the signed 1.7.1 APK after both upgrade paths.
        adb("uninstall", PACKAGE, check=False)
        install(new_apk)
        fresh_info = package_info()
        log(f"fresh install package info: {fresh_info}")
        if fresh_info.get("versionCode") != "10701" or fresh_info.get("versionName") != "1.7.1":
            raise RuntimeError(f"unexpected fresh installed version: {fresh_info}")
        log("fresh install 1.7.1 succeeded")

        adb("logcat", "-c", check=False)
        adb("shell", "am", "force-stop", "com.google.android.apps.nexuslauncher", check=False)
        adb("shell", "am", "force-stop", "com.google.android.googlesdksetup", check=False)
        time.sleep(1.0)
        launch_app()
        root = handle_system_dialogs(REPORT_DIR)
        root = ui_dump(REPORT_DIR, "launch")
        log(f"launch_visible={texts(root)[:60]}")
        screenshot(REPORT_DIR, "01-launch")
        root = complete_onboarding_if_needed(REPORT_DIR)
        root = ui_dump(REPORT_DIR, "home-after-onboarding")
        log(f"home_visible={texts(root)[:80]}")
        screenshot(REPORT_DIR, "01b-home")

        # The global bottom bar opens the Prologue surface via Destinations.Her
        # (English label "Her", Chinese label "她"); the inner Prologue dock then
        # opens the unified role status center via "角色".
        for entry_label in ("Her", "她"):
            if find_node(root, entry_label) is not None:
                tap(root, entry_label)
                log(f"opened global Her destination via {entry_label}")
                root = wait_for_text("角色", timeout=25)
                break
        if find_node(root, "角色") is not None:
            tap(root, "角色")
            root = wait_for_text("身心", timeout=25)
            log("role status center opened")
            visible_health = texts(root)
            if any("无权查看" in item or item == "不可访问" for item in visible_health):
                raise RuntimeError(f"fresh status center still reports denied access: {visible_health[:40]}")
            screenshot(REPORT_DIR, "02-status-health")
            for tab, marker, shot in (
                ("脑区", "还没有认知状态记录", "03-status-brain"),
                ("自我", "还没有自我状态记录", "04-status-self"),
                ("记忆", "记忆库", "05-status-memory"),
                ("内部世界", "持续兴趣", "05b-status-inner-world"),
            ):
                tap(root, tab)
                root = wait_for_text(marker, timeout=20)
                visible = texts(root)
                if any("无权查看" in item or item == "不可访问" for item in visible):
                    raise RuntimeError(f"fresh status tab {tab} reports denied access: {visible[:40]}")
                screenshot(REPORT_DIR, shot)
                log(f"status tab verified: {tab} ({marker})")
            # Verify her settings / data portability surface renders without crashing.
            if find_node(root, "设定") is not None or "设定" in texts(root):
                tap(root, "设定")
                root = ui_dump(REPORT_DIR, "her-settings")
                setting_texts = texts(root)
                log(f"her_settings_visible={setting_texts[:80]}")
                (REPORT_DIR / "her-settings.txt").write_text("\n".join(setting_texts), encoding="utf-8")
                screenshot(REPORT_DIR, "06-her-settings")
                for _ in range(4):
                    if any("导出全部资料" in item or "数据" in item for item in texts(root)):
                        break
                    adb("shell", "input", "swipe", "540", "1700", "540", "600", "300")
                    time.sleep(1.0)
                    root = ui_dump(REPORT_DIR, "her-settings-scrolled")
                    log(f"her_settings_scrolled={texts(root)[:80]}")
                    screenshot(REPORT_DIR, "06b-her-settings-scrolled")
            # Restart the app to prove the first-launch identity and encrypted state
            # survive process restart under R8 without being regenerated.
            adb("shell", "am", "force-stop", PACKAGE)
            time.sleep(1.5)
            launch_app()
            root = ui_dump(REPORT_DIR, "after-restart")
            root = handle_system_dialogs(REPORT_DIR, root)
            root = complete_onboarding_if_needed(REPORT_DIR)
            log(f"restart_visible={texts(root)[:60]}")
            for entry_label in ("Her", "她"):
                if find_node(root, entry_label) is not None:
                    tap(root, entry_label)
                    root = wait_for_text("角色", timeout=25)
                    break
            if find_node(root, "角色") is not None:
                tap(root, "角色")
                root = wait_for_text("身心", timeout=25)
                visible_restart = texts(root)
                if any("无权查看" in item or item == "不可访问" for item in visible_restart):
                    raise RuntimeError(f"status center denied after restart: {visible_restart[:40]}")
                screenshot(REPORT_DIR, "07-status-after-restart")
                tap(root, "内部世界")
                root = wait_for_text("持续兴趣", timeout=20)
                restart_inner = texts(root)
                if any("无权查看" in item or item == "不可访问" for item in restart_inner):
                    raise RuntimeError(f"inner world denied after restart: {restart_inner[:40]}")
                screenshot(REPORT_DIR, "07b-inner-world-after-restart")
                log("restart persisted inner world access verified")
                tap(root, "记忆")
                root = wait_for_text("记忆库", timeout=20)
                visible_memory = texts(root)
                if any("无权查看" in item or item == "不可访问" for item in visible_memory):
                    raise RuntimeError(f"memory denied after restart: {visible_memory[:40]}")
                screenshot(REPORT_DIR, "08-memory-after-restart")
                log("restart persisted local identity and status/memory access verified")
            log("black-box role status center smoke PASS")
        else:
            log("role entry not present on default launch surface; launch smoke only")
            if find_node(root, "对话") is not None or "对话" in texts(root):
                tap(root, "对话")
                root = ui_dump(REPORT_DIR, "after-chat")
                log(f"chat_visible={texts(root)[:60]}")

        logcat = adb("logcat", "-d", "-v", "brief", timeout=90, check=False).stdout
        (REPORT_DIR / "logcat.txt").write_text(logcat, encoding="utf-8")
        fatal = [line for line in logcat.splitlines() if "FATAL EXCEPTION" in line or "AndroidRuntime: Process: com.void.prologue" in line]
        if fatal:
            raise RuntimeError("crash detected in release logcat: " + " | ".join(fatal[:10]))
        log("no FATAL EXCEPTION observed")
        log("release install/upgrade/launch verification PASS")
    except Exception as exc:
        log(f"release verification failed: {exc}")
        try:
            (REPORT_DIR / "logcat-failure.txt").write_text(adb("logcat", "-d", "-v", "brief", check=False).stdout, encoding="utf-8")
        except Exception:
            pass
        raise
    finally:
        (REPORT_DIR / "verification.txt").write_text("\n".join(REPORT) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
