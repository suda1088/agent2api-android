#!/usr/bin/env python3
"""Static contracts for home/settings navigation and its non-glass fallback."""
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
        for name in ("glassHeader", "glassStatus", "glassLan", "glassKeepalive", "glassDiag"):
            node = root.find(".//*[@" + ANDROID + "id='@+id/" + name + "']")
            assert node is not None and node.tag.endswith("LiquidGlassView"), f"{name} must instantiate the glass renderer"
            assert node.get("{http://schemas.android.com/apk/res-auto}backdropSourceId") == "@id/backdrop", f"{name} must use the shared backdrop"
    if path.name == "activity_main_fallback.xml":
        for name in ("glassLan", "glassKeepalive", "glassDiag"):
            node = root.find(".//*[@" + ANDROID + "id='@+id/" + name + "']")
            assert node is not None and node.tag.endswith("LinearLayout"), f"fallback {name} must not instantiate glass renderer"
    IDS.append(ids)
    print(f"PASS {path.name}: {len(ids)} unique IDs, home/settings/nav and status contracts")
assert IDS[0] == IDS[1], "glass and fallback layouts must share identical ID contracts"
for path in LAYOUTS:
    text = path.read_text()
    assert "tunnel" not in text.lower() and "公网" not in text, f"tunnel UI remains in {path.name}"
    ids = {node.get(ANDROID + "id") for node in ET.parse(path).getroot().iter() if node.get(ANDROID + "id")}
    assert "@+id/urlTunnel" not in ids and "@+id/tvTunnelState" not in ids, f"tunnel status fields remain in {path.name}"

staging = (ROOT / "scripts/stage-assets.sh").read_text()
assert 'rm -rf "$DEST_ASSETS/ui/m" "$DEST_ASSETS/ui/m.html"' in staging
print("PASS separate official mobile panel is explicitly excluded")
