#!/usr/bin/env python3
"""Source guardrails for the VPN surface: reported state must come from evidence.

Phormi packages an OpenVPN engine and derives status from Android and the engine, never a stored
connection flag. This audit also checks consent, profile filtering, and the native engine wiring.
"""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/uong/phormi"
TEST = ROOT / "app/src/test/java/com/uong/phormi"
RES = ROOT / "app/src/main/res"
MANIFEST = ROOT / "app/src/main/AndroidManifest.xml"
DOC = ROOT / "docs/NETWORKS_DATA_VPN.md"
errors = []


def read(path):
    try:
        return path.read_text()
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""


def code(text):
    """Source without its comments, so a docstring quoting a retired shape is not read as code.

    A `//` inside a string literal is not a comment - every URL here starts with one, and stripping
    them silently disabled the HTTPS-only checks this guard exists to make. A `//` preceded by `:`
    is therefore kept.
    """
    without_blocks = re.sub(r"/\*.*?\*/", "", text, flags=re.DOTALL)
    return re.sub(r"(?<!:)//[^\n]*", "", without_blocks)


policy = read(SRC / "PhormiVpnStatePolicy.kt")
sources = read(SRC / "PhormiVpnSourcePolicy.kt")
controller = read(SRC / "OpenVpnController.kt")
monitor = read(SRC / "PhormiVpnMonitor.kt")
notification = read(SRC / "PhormiVpnNotification.kt")
activity = read(SRC / "VpnActivity.kt")
application = read(SRC / "PhormiRepairApplication.kt")
channels = read(SRC / "PhormiNotificationManager.kt")
menu = read(SRC / "MenuActivity.kt")
doc = read(DOC)

# --- the pieces exist, and the decisions live in the pieces that can be tested -----------------
for name in (
    "PhormiVpnStatePolicy.kt", "PhormiVpnSourcePolicy.kt", "PhormiVpnMonitor.kt",
    "OpenVpnController.kt", "PhormiVpnNotification.kt", "VpnActivity.kt",
):
    if not (SRC / name).is_file():
        errors.append(f"missing source: {name}")
for name in ("PhormiVpnStatePolicyTest.kt", "PhormiVpnSourcePolicyTest.kt"):
    if not (TEST / name).is_file():
        errors.append(f"missing unit test: {name}")

# --- no persisted "connected" flag -------------------------------------------------------------
# The old build wrote vpn_requested when a request left the app and read it back as a
# connection, which disabled Connect forever, kept an unswipeable "Connected" notification
# alive and turned the reconnect menu row into a no-op.
for path, text in ((SRC / "VpnActivity.kt", activity), (SRC / "PhormiVpnNotification.kt", notification)):
    if "vpn_requested" in code(text):
        errors.append(f"{path.name} must not keep a persisted connection flag")
if 'getBoolean("vpn_requested"' in code(monitor):
    errors.append("the monitor must not read the legacy connection flag as state")
if 'remove("vpn_requested")' not in monitor:
    errors.append("the monitor must clear the legacy connection flag left by older builds")
if "KEY_PENDING_SINCE" not in monitor or "getLong(" not in monitor:
    errors.append("an open request must be a timestamp that can expire, not a boolean")
if "REQUEST_TIMEOUT_MS" not in policy or "requestExpired" not in policy:
    errors.append("an unanswered request must expire")

# --- evidence, in both directions --------------------------------------------------------------
if "ConnectivityManager" not in monitor or "registerDefaultNetworkCallback" not in monitor:
    errors.append("the monitor must watch the operating system's default network")
if "TRANSPORT_VPN" not in monitor:
    errors.append("a tunnel must be recognised by its VPN transport, not by a stored claim")
if "hasTransport" not in monitor:
    errors.append("the VPN transport must actually be tested on the network capabilities")
if "VpnStatus.addStateListener" not in controller:
    errors.append("the embedded engine's status listener must be registered")
if "VpnService.prepare(context)" not in controller:
    errors.append("Android VPN consent must be requested")
if "EmbeddedVpnProfilePolicy.rejection" not in controller:
    errors.append("downloaded profiles must pass the embedded profile safety filter")
if "VPNLaunchHelper.startOpenVpn" not in controller:
    errors.append("the embedded engine must be started")
if "PhormiVpnMonitor.start(this)" not in application:
    errors.append("the monitor must start with the process, not with the VPN screen")
ghost_block = application.find("if (!ghostProcess) {")
if ghost_block < 0 or application.find("PhormiVpnMonitor.start(this)") < ghost_block:
    errors.append("the monitor must start inside the non-ghost process block")

# --- a bind that never delivers a binder must not hang -----------------------------------------
# Checked against code, not comments: the class docstring names both callbacks, so a deleted
# override has to be caught by the declaration, not by the word appearing somewhere.
for token in ("override fun onNullBinding", "override fun onBindingDied"):
    if token not in code(controller):
        errors.append(f"the engine bind must handle {token.removeprefix('override fun ')}")
if "STOP_TIMEOUT_MS" not in code(controller) or "postDelayed" not in code(controller):
    errors.append("a bind that never delivers a binder must time out")
if "onResult: (Boolean, String) -> Unit" in code(controller):
    errors.append("a request result must not be a boolean; nothing about a request proves a tunnel")
for outcome in ("Sent", "ConsentNeeded", "Unreachable", "Refused"):
    if f"data class {outcome}(" not in controller:
        errors.append(f"the controller must report {outcome} as its own outcome")
if "fun disconnect(onOutcome:" not in controller or "service.stopVPN(false)" not in controller:
    errors.append("disconnect must bind to and stop the embedded engine")

# --- the shade entry follows the verdict, and cannot post and cancel itself --------------------
if re.search(r"fun \w+\([^)]*connected: Boolean", code(notification)):
    errors.append("the notification must take a verdict, not a boolean the caller invented")
if "verdict.notice" not in notification:
    errors.append("the notification must publish what the policy decided")
if re.search(r"notify\([^)]*\)\s*\n\s*if \(!connected\)", code(notification)):
    errors.append("the notification must not be posted and cancelled in the same call")
if "canPost" not in notification:
    errors.append("a notification must not be posted without the permission to post it")
if "PhormiVpnNotification.CHANNEL_ID" not in channels:
    errors.append("the VPN channel must be created with the rest at process start")
if "fun update(context: Context, verdict:" not in notification:
    errors.append("the notification must be updated from a verdict")

# --- the policy, not the screen, decides what may be claimed ------------------------------------
for token in ("fun verdict(", "Tunnel", "Engine", "fun canReconnect", "reconnectBlockedReason"):
    if token not in policy:
        errors.append(f"the state policy must own {token}")
if "Tunnel.ACTIVE" not in policy.split("fun verdict(")[1][:2000]:
    errors.append("the operating system's tunnel must outrank everything else in the verdict")
if "CONTRADICTED" not in policy:
    errors.append("an engine that claims a tunnel the device does not have must be called out")
for claim in ("Nothing is protected", "not confirmed"):
    if claim not in policy:
        errors.append(f"the policy must keep saying '{claim}'")
if "PhormiVpnStatePolicy.verdict(" not in monitor:
    errors.append("the monitor must ask the policy for the verdict")
if "verdict.statusText()" not in activity or "PhormiVpnStatePolicy" not in activity:
    errors.append("the screen must print the policy's verdict rather than invent its own")
if "reconnectBlockedReason" not in activity:
    errors.append("a reconnect that cannot run must say why instead of returning quietly")
if "PhormiVpnStatePolicy.menuLabel" not in menu or "PhormiVpnStatePolicy.reconnectHint" not in menu:
    errors.append("the menu rows must summarise the derived state")

# --- the screen must not keep its own copy of the truth -----------------------------------------
if "getSharedPreferences(\"phormi_vpn\"" in activity:
    errors.append("the VPN screen must not keep its own copy of the selection or the state")
for token in ("HttpURLConnection", "line.split(\",\")", "Base64.decode("):
    if token in code(activity):
        errors.append(f"the VPN screen must not parse the feed itself ({token})")
for token in ("PhormiVpnSourcePolicy.parseCsv", "PhormiVpnSourcePolicy.profileOrNull",
              "PhormiVpnSourcePolicy.merge", "choiceMode"):
    if token not in activity:
        errors.append(f"the VPN screen must use {token}")
if "cacheIsFresh" not in activity or "CACHE_FILE" not in activity:
    errors.append("a megabyte-sized feed must not be re-downloaded on every open")
if "PhormiDataSaver.settings(" not in activity:
    errors.append("the list download must respect the data saver the user chose")
for token in ("describeFailure", "sourceReport", "listReport"):
    if token not in activity and token not in sources:
        errors.append(f"a failed source must be reported per source ({token})")

# --- the feed parsing keeps its promises --------------------------------------------------------
for token in ("OpenVPN_ConfigData_Base64", "splitCsvLine", "fun isProfile", "fun logRetention",
              "fun privacy", "as measured by the operator"):
    if token not in sources:
        errors.append(f"the source policy must keep {token}")
if "fun decodeCache" not in sources or "fun encodeCache" not in sources:
    errors.append("the cached list must round-trip through the policy")
if re.search(r'"http://', code(sources)):
    errors.append("the server list must only ever be fetched over HTTPS")
if "MAX_ROWS" not in sources:
    errors.append("a mirror must not be able to grow the list without bound")

# --- what the user can see ----------------------------------------------------------------------
ns = "{http://schemas.android.com/apk/res/android}"
vpn_layout = ET.parse(RES / "layout/activity_vpn.xml")
ids = {e.get(ns + "id", "").removeprefix("@+id/") for e in vpn_layout.iter() if e.get(ns + "id")}
for wanted in ("vpn_status", "vpn_selection", "vpn_list_status", "vpn_connect", "vpn_disconnect"):
    if wanted not in ids:
        errors.append(f"activity_vpn.xml must keep {wanted}: one line per fact")
item_layout = read(RES / "layout/item_vpn.xml")
if "vpn_item_privacy" not in item_layout:
    errors.append("a server row must say who runs the exit node and what they log")
if "bg_vpn_item" not in item_layout:
    errors.append("the saved server must stay visible in the list")
for name in ("bg_primary_button.xml", "bg_secondary_button.xml"):
    drawable = read(RES / "drawable" / name)
    if "<selector" not in drawable or 'state_enabled="false"' not in drawable:
        errors.append(f"{name} must show a disabled state; an inert control must look inert")
if not (RES / "drawable/bg_vpn_item.xml").is_file():
    errors.append("missing drawable: bg_vpn_item.xml")

# --- bundled service, native source and per-profile safeguards ---------------------------------
engine_manifest = ET.parse(ROOT / "embedded-openvpn/src/main/AndroidManifest.xml")
services = list(engine_manifest.iter("service"))
vpn = next((e for e in services if e.get(ns + "name") == "de.blinkt.openvpn.core.OpenVPNService"), None)
if vpn is None or vpn.get(ns + "permission") != "android.permission.BIND_VPN_SERVICE":
    errors.append("the embedded VPN service must require BIND_VPN_SERVICE")
if "ownerUid" not in monitor or "UNVERIFIED" not in policy or "OTHER" not in policy:
    errors.append("VPN ownership must not be inferred from a different app's tunnel")
if "de.blinkt.openvpn" in {e.get(ns + "name") for e in ET.parse(MANIFEST).iter("package")}:
    errors.append("an external OpenVPN app must not be required")
if not (ROOT / "embedded-openvpn/build.gradle.kts").is_file():
    errors.append("missing embedded engine module")

# --- and the documentation says what the code does ----------------------------------------------
for claim in ("TRANSPORT_VPN", "not confirmed", "expires", "ics-openvpn"):
    if claim not in doc:
        errors.append(f"docs/NETWORKS_DATA_VPN.md must explain {claim}")
if "supports all three declared client packages" in doc:
    errors.append("the docs must not claim three clients work when only one exposes the API")
if "vpn_requested" in doc:
    errors.append("the docs must not describe the retired connection flag")

if errors:
    print("PHORMI VPN AUDIT: FAIL")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print(
    "PHORMI VPN AUDIT: PASS (state derived from the OS and the engine, no stored connection flag, "
    "a bind that cannot hang, honest notifications, header-driven feed parsing, per-source reports, "
    "a cached list, inert-looking buttons, exit-node privacy on every row)"
)
