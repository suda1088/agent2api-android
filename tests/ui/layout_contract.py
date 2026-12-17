#!/usr/bin/env python3
"""Structural and behavior contracts for the redesigned local gateway console."""
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"
LAYOUTS = [ROOT / "app/src/main/res/layout/activity_main.xml", ROOT / "app/src/main/res/layout/activity_main_fallback.xml"]
REQUIRED = {"homeContent", "settingsContent", "bottomNav", "btnNavHome", "btnNavSettings", "btnToggle", "btnOpenApp", "btnOpenBrowser", "btnStopExit", "urlLocal", "urlApi", "urlLan", "tvErrorDetail", "glassLan", "glassKeepalive", "glassDiag"}
IDS = []
for path in LAYOUTS:
    tree = ET.parse(path)
    root = tree.getroot()
    ids = [node.get(ANDROID + "id") for node in root.iter() if node.get(ANDROID + "id")]
    assert len(ids) == len(set(ids)), f"duplicate IDs in {path.name}"
    ids = set(ids)
    missing = {"@+id/" + name for name in REQUIRED} - ids
    assert not missing, f"{path.name} missing IDs: {sorted(missing)}"
    assert "@+id/btnNavExit" not in ids, "destructive exit must not be a one-tap bottom-nav item"
    assert "@+id/btnSettings" not in ids, "legacy expandable-settings button remains"
    assert root.find(".//*[@" + ANDROID + "id='@+id/homeContent']") is not None
    if path.name == "activity_main.xml":
        node = root.find(".//*[@" + ANDROID + "id='@+id/glassStatus']")
        assert node is not None and node.tag.endswith("LiquidGlassView"), "gateway hero must instantiate the glass renderer"
        assert node.get("{http://schemas.android.com/apk/res-auto}backdropSourceId") == "@id/backdrop", "hero must use the shared backdrop"
        header = root.find(".//*[@" + ANDROID + "id='@+id/glassHeader']")
        assert header is not None and header.tag.endswith("LinearLayout"), "brand header should remain a compact flat row"
    if path.name == "activity_main_fallback.xml":
        hero = root.find(".//*[@" + ANDROID + "id='@+id/glassStatus']")
        assert hero is not None and hero.tag.endswith("FrameLayout"), "fallback hero must use static renderer"
    IDS.append(ids)
    print(f"PASS {path.name}: {len(ids)} unique IDs, dashboard/settings/nav and status contracts")
assert IDS[0] == IDS[1], "glass and fallback layouts must share identical ID contracts"
for path in LAYOUTS:
    text = path.read_text()
    assert "tunnel" not in text.lower() and "公网" not in text, f"tunnel UI remains in {path.name}"
    ids = {node.get(ANDROID + "id") for node in ET.parse(path).getroot().iter() if node.get(ANDROID + "id")}
    assert "@+id/urlTunnel" not in ids and "@+id/tvTunnelState" not in ids, f"tunnel status fields remain in {path.name}"

for path in LAYOUTS:
    root = ET.parse(path).getroot()
    for name in ("glassLan", "glassKeepalive", "glassDiag"):
        node = root.find(".//*[@" + ANDROID + "id='@+id/" + name + "']")
        assert node is not None and node.tag.endswith("LinearLayout"), f"{name} must use a light settings surface"
    assert len(root.findall(".//*[@" + ANDROID + "id='@+id/glassStatus']")) == 1
    nav = root.find(".//*[@" + ANDROID + "id='@+id/btnNavHome']")
    assert nav is not None and nav.get(ANDROID + "drawableTop") == "@drawable/ic_home", "home nav icon missing"

activity = (ROOT / "app/src/main/java/com/suda1088/agent2api/MainActivity.java").read_text()
assert "setSupportMultipleWindows(true)" in activity and "onCreateWindow(" in activity, "WebView popup login handling missing"
assert "showAppDialog(" in activity and "showLogsSheet(" in activity, "custom app dialog surfaces missing"
assert "MaterialAlertDialogBuilder" not in activity, "stock default dialogs must not return"
build_script = (ROOT / "scripts/build-native.sh").read_text()
assert "Android Wasm Pulley 兼容保护缺失" in build_script, "Android native build must fail closed without the Pulley guard"
assert "apply_pulley_target(config)?;" in (ROOT / "upstream/patches/android-wasm-pulley.patch").read_text(), "Pulley patch must select interpreter target"
staging = (ROOT / "scripts/stage-assets.sh").read_text()
assert 'rm -rf "$DEST_ASSETS/ui/m" "$DEST_ASSETS/ui/m.html"' in staging
print("PASS separate mobile panel exclusion, light settings surfaces, custom dialogs, and browser popup bridge")
