# Stratum — Windows 11 Local Wi-Fi Hotspot & Multi-Device Setup Guide

This guide explains how to run Stratum on a **Windows 11 laptop + 2 or more Android phones** over a private local Wi-Fi network **without any internet access**.

---

## Architecture Overview

```text
Android Phone 1 ──┐
                  │
Android Phone 2 ──┼── Windows 11 Mobile Hotspot (Private Local Wi-Fi) ── Laptop
                  │                                                       │
Android Phone 3 ──┘                                              FastAPI Gateway (:8000)
                                                                          │
                                                                    SQLite Database
                                                                          │
                                                                 Supervisor Dashboard
```

- All phones perform **MobileNetV3-Large TFLite inference**, **on-device LoRA adaptation**, and **encrypted SQLCipher Room storage** locally on-device.
- All inter-device communication (chat, voice-note audio attachments, defect reports, Emergency SOS alerts, and LoRA adapter checkpoints) relays through the laptop's FastAPI gateway over local Wi-Fi.
- Direct phone-to-phone Wi-Fi communication is **not** required or assumed.

---

## Step 1 — Enable Windows 11 Mobile Hotspot (Offline-Friendly)

1. Open **Settings → Network & internet → Mobile hotspot**.
2. Click **Properties → Edit** to set a clear network name and password (for example, `Stratum-Local` and a strong WPA2/WPA3 passphrase, **2.4 GHz** band recommended for maximum Android compatibility and range).
3. Toggle **Mobile hotspot** to **On**.
   - **Important Windows 11 Offline Note:** Windows 11 normally requires an active upstream interface (Wi-Fi or Ethernet) to turn Mobile Hotspot on initially. Once enabled, you can unplug Ethernet or disconnect from the upstream router's internet — or turn on Hotspot while connected to a local router/phone with no internet.
   - Do **not** assume Mobile Hotspot works without testing reachability from a connected phone (some corporate/university Wi-Fi adapters restrict Virtual Adapter AP isolation).

---

## Step 2 — Connect Two or More Android Phones

1. On **Phone 1** and **Phone 2** (and any additional phones), open Android **Settings → Wi-Fi** and connect to your Windows 11 Mobile Hotspot SSID.
2. Android will show **"Connected, no internet"** or a prompt asking whether to stay connected without internet:
   - Tap **"Keep" / "Stay connected"** (or **"Don't ask again for this network"**).
   - Stratum binds local gateway HTTP sockets directly to the active `TRANSPORT_WIFI` interface so mobile data does not hijack local LAN traffic, **however disabling Mobile Data during the demo is still recommended** on aggressive OEM Android builds to prevent OS-level Wi-Fi disconnection.
3. Verify on Windows **Settings → Network & internet → Mobile hotspot** that **Devices connected** shows `2` (or more) devices.

---

## Step 3 — Find the Laptop's Actual Local Hotspot IP

Do **not** guess or hardcode the IP address — always read the live IPv4 address assigned by Windows:

1. Open **PowerShell** or **Command Prompt** on the laptop and run:
   ```powershell
   ipconfig
   ```
2. Look for the virtual adapter created by Windows Mobile Hotspot (typically named **`Wireless LAN adapter Local Area Connection* 1`** or **`Local Area Connection* 2`**, or whichever adapter has an IPv4 address on the hotspot subnet, commonly `192.168.137.1` on Windows 11, or `192.168.x.x` if using a shared local router instead):
   ```text
   Wireless LAN adapter Local Area Connection* 2:
      IPv4 Address. . . . . . . . . . . : 192.168.137.1
      Subnet Mask . . . . . . . . . . . : 255.255.255.0
   ```
3. Record that exact **IPv4 Address** (for example `192.168.137.1`).

> **Quick PowerShell one-liner to inspect active IPv4 addresses:**
> ```powershell
> Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } | Select-Object InterfaceAlias, IPAddress
> ```

---

## Step 4 — Configure Windows Defender Firewall for Port 8000

By default, Windows Defender Firewall blocks unsolicited inbound TCP connections to port `8000` on Public/Private profiles, which prevents Android phones from reaching the laptop even when connected to the hotspot.

1. Open **PowerShell as Administrator** and add an inbound firewall rule scoped strictly to **Private** (and optionally the hotspot interface) for TCP port `8000`:
   ```powershell
   New-NetFirewallRule -DisplayName "Stratum Local Wi-Fi Gateway (TCP 8000)" `
       -Direction Inbound `
       -Protocol TCP `
       -LocalPort 8000 `
       -Action Allow `
       -Profile Private,Public
   ```
   *(If Windows assigns the Mobile Hotspot virtual adapter to the `Public` network category, including `Public` or changing the hotspot network profile to `Private` is required. After your college demo, you can remove the rule with `Remove-NetFirewallRule -DisplayName "Stratum Local Wi-Fi Gateway (TCP 8000)"`.)*
2. Verify the rule exists:
   ```powershell
   Get-NetFirewallRule -DisplayName "Stratum Local Wi-Fi Gateway (TCP 8000)" | Format-Table DisplayName, Enabled, Direction, Action, Profile
   ```

---

## Step 5 — Start the FastAPI Local Wi-Fi Gateway

From the repository root `C:\Stratum`:

```powershell
python server/app.py
```

Alternatively, with explicit `uvicorn` flags:
```powershell
python -m uvicorn server.app:app --host 0.0.0.0 --port 8000
```

- Binding to `0.0.0.0:8000` listens on the Windows Mobile Hotspot adapter as well as `127.0.0.1` for the local browser.
- Open the **Supervisor Command Console** on the laptop browser at:
  `http://127.0.0.1:8000` (works 100% offline — zero external CDNs).

---

## Step 6 — Verify Reachability Before Using the App

1. On **Phone 1**, open Chrome (or any browser) while connected to the hotspot and visit:
   `http://<LAPTOP_HOTSPOT_IP>:8000/api/health`
   (e.g., `http://192.168.137.1:8000/api/health`).
2. You should immediately see JSON containing `"status": "HEALTHY"` and `"gateway_id": "STRATUM-LOCAL-WIFI-GW"`.
3. If the browser times out:
   - Re-check `ipconfig` to confirm you used the **Mobile Hotspot virtual adapter's** IPv4 address (not the laptop's home Wi-Fi IP).
   - Confirm the Windows Firewall rule for TCP port `8000` is enabled for the hotspot adapter's profile.
   - Confirm `python server/app.py` is running and listening on `0.0.0.0:8000`.

---

## Step 7 — Configure Stratum on Each Android Phone

1. Install the built APK (`app/build/outputs/apk/debug/app-debug.apk`) on Phone 1 and Phone 2.
2. Open Stratum → tap the **SYNC** tab on the bottom navigation bar.
3. Under **GATEWAY CONFIGURATION**:
   - **LAPTOP IP ADDRESS:** enter the exact hotspot IPv4 from Step 3 (e.g., `192.168.137.1`).
   - **PORT:** `8000`.
   - **INSPECTOR DISPLAY NAME:** give each phone a distinct name (e.g., `Phone 1 - Alice` and `Phone 2 - Bob`).
4. Tap **TEST /api/health** → verify green **`REACHABLE (XXms) · STRATUM-LOCAL-WIFI-GW`**.
5. Tap **SAVE & CONNECT** on both phones.
6. Within ~3–4 seconds, both phones appear under **CONNECTED DEVICES** in the app and on the laptop's **Supervisor Console (`http://127.0.0.1:8000`)**.

---

## Security Notes (College Prototype)

- **Local HTTP Restriction:** Plaintext HTTP is used for zero-certificate local hotspot prototyping and is strictly enforced by `GatewayAddressValidator` to private RFC1918 / link-local / loopback addresses only (public IPs/domains are blocked over HTTP).
- **Do Not Expose Publicly:** Never port-forward port `8000` on an internet router. Keep the gateway strictly on the private local hotspot.
- **Authenticated Device Identity:** Each phone generates a hardware-backed ECDSA keypair in `AndroidKeyStore` (`IdentityManager`), registers its fingerprint with `/api/devices/register`, and authenticates sync/pull/ACK/attachment/checkpoint calls with per-device bearer tokens (`X-Device-Id`, `X-Device-Token`).
- **Private Message Isolation:** Workers cannot query another worker's pending messages (`403 Forbidden`) or download private attachments not addressed to them (`403 Forbidden`).
- **Encrypted On-Device Storage:** All local inspections, corrections, checkpoints, sync logs, and queued DTN outbox messages remain encrypted at rest in Room + SQLCipher (`stratum.db`).

---

## Step 8 — Final-Year Project Live Demonstration Script (5–7 Minutes)

1. **Setup Verification (30s):** Show laptop disconnected from internet, Windows Mobile Hotspot active, Supervisor Console open at `http://127.0.0.1:8000`, and both Android phones showing **WI-FI LIVE** on the **SYNC** tab.
2. **On-Device AI Inspection & Defect Sync (1 min):**
   - On **Phone 1**, open **INSPECT**, capture a surface image, show real-time MobileNetV3 detection + saliency heatmap + severity badge.
   - Tap **VERIFY DEFECT** → show the new defect report appear on the laptop's **Machinery Defect Registry** and in **Phone 2's** chat stream.
3. **Multi-Device Chat, Private DM & Voice Note (1.5 min):**
   - On **Phone 1**, open **CHAT**, send a team message (`TO: ALL DEVICES`) → watch it deliver (`✓ DELIVERED`) and arrive on **Phone 2**.
   - Tap `TO: ALL DEVICES` to switch to `DM: Phone 2`, send a private message → show **Phone 2** receives it (while a 3rd device cannot).
   - Tap the **Mic** icon, record a 3-second voice note, tap **SEND AUDIO** → play the real `.m4a` audio on **Phone 2** and on the laptop Supervisor Dashboard!
4. **Offline-First DTN Queueing & Auto-Recovery (1.5 min):**
   - Turn **Wi-Fi OFF** on **Phone 1** (simulating entering a steel bulkhead / dead zone).
   - Confirm **Phone 1** shows **OFFLINE**, camera AI still runs 100% locally, and sending a chat message + defect report marks them **`QUEUED OFFLINE`** (persisted in encrypted SQLCipher DB, queue count increments on **SYNC** / **HOME**).
   - Re-enable **Wi-Fi** on **Phone 1** → watch **StoreAndForwardEngine** automatically reconnect, flush the queued items in priority order, update status to **`✓ DELIVERED`**, and deliver to **Phone 2** with zero duplicates!
5. **Priority Emergency SOS Broadcast (1 min):**
   - On **Phone 1**, tap **BROADCAST** in **CHAT** (or trigger phone drop detection) → send **EMERGENCY SOS**.
   - Show **CRITICAL_SOS** preempting routine traffic, triggering alarm/vibration/banner on **Phone 2**, and lighting up the **CRITICAL SOS MONITOR** on the Supervisor Dashboard.
6. **LoRA Model Checkpoint Sync (1 min):**
   - On **Phone 1**, open **ADAPT**, tap **RETRAIN NOW** to produce a newer local LoRA adapter (`v1`).
   - Tap **SYNC CHECKPOINT & QUEUE NOW** on **Phone 1** (uploads verified weights to gateway), then tap **SYNC CHECKPOINT & QUEUE NOW** on **Phone 2** → show **Phone 2** verifying SHA-256 + binary header/weights and adopting `LoRA v1` automatically!
