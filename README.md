# My Epson Print (`v6.3.0`)

A fast, lightweight Android printing & scanning utility tailored for **Epson EcoTank L6390** and **Epson EcoTank L6460** (works with other AirPrint / IPP / eSCL Wi-Fi printers too).

## Screens & Features

| Screen | What it does |
|---|---|
| **Home** | Clean 2×2 dashboard (**Print Photo**, **Print Document**, **Scan**, **Ink & Maintain**), saved printer card with compact CMYK ink indicators, and tap-to-switch **Printers** dialog (`ENTER IP` · `MANAGE SAVED` · `CLOSE`). |
| **Print Photos** | GPU-accelerated drag, pinch, and corner-handle resize on an exact white paper sheet (A4 / Letter / 4×6 in). Dark filmstrip with `1/N` counter and `+` button. Multiple photos print on **separate pages by default** (2-up / 4-up available in Print Settings). Bottom bar: `CLEAR` · `ROTATE` · `PRINT`. |
| **Print Documents** | Clean PDF viewer with left/right edge arrows (`‹` / `›`), bold `X/Y` counter, and solid `PRINT` button. Appears in Android **Open with** (`ACTION_VIEW`) and **Share** (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) for images and PDFs. |
| **Print Settings** | Full-screen white settings list with `DONE`: **Printer** (live Free/Busy picker), **Copies**, **Printing Range** (`Print All` or `From–To` for PDFs), **Paper Size**, **Media Type**, **Layout** (Borders / Borderless), **Print Quality**, **Paper Source**, **Color / B&W**, **2-Sided Printing**, **Print Date**, **Auto Correct**, **Sharpness**, **Photos / Page**, and **Print Method** (Direct Wi-Fi IPP / Android Print Service). |
| **Scan & Scan Settings** | eSCL (AirScan) scanning from **Document Table (Flatbed)** or **ADF (Document Feeder)** with live `0–100%` progress bar, automatic stale-job cleanup (`DELETE /ScanJobs/<id>`), multi-page ADF PDF merging, and **Save to Downloads** / **Share** / **Print Copy** icons. |
| **Maintenance** | Shows **Printer Status**, **Remaining Ink/Toner** split gauge bars (**Black**, **Cyan**, **Magenta**, **Yellow**), **Maintenance Box Service Life**, **Head Cleaning** (opens printer Web Config), and **Nozzle Check** (CMYK test page). |

## Dual Printer Setup (L6390 & L6460)

Both **Wi-Fi Direct** (`192.168.223.1`) and **Home/Office Wi-Fi router** setups are supported:

1. Tap the printer card on **Home**.
2. Tap **`ENTER IP`** (or **`MANAGE SAVED → Edit IP / Wi-Fi Direct`**) to save each printer's:
   - **IP Address** (e.g. `192.168.223.1` for Wi-Fi Direct, or router IP)
   - **Model Name** (`EPSON L6390 Series` / `EPSON L6460 Series`)
   - **Wi-Fi Direct SSID & Password** *(optional; enables auto-switch & in-range detection)*
3. Printers are keyed by **`IP + Wi-Fi SSID`**, so both printers can share `192.168.223.1` without overwriting each other.
4. When you tap **`PRINT`**:
   - **Only 1 printer on/reachable** → prints directly to it automatically.
   - **Both printers on/in range** → shows the picker with live status (`● Free (Ready)`, `● Busy (Printing)`, `● Powered On`).
   - **Wi-Fi off / disconnected** → shows **`Connect to the printer.`** with **`OPEN WI-FI SETTINGS...`** and automatically resumes when you return.

> **Tip**: Enable **Location** permission in **App Info → Permissions → Location** so Android allows reading nearby Wi-Fi Direct SSIDs.

## Protocols & Reliability

- **IPP / IPPS (RFC 8010/8011)**: Automatic `HTTP 426 → HTTPS/IPPS` upgrade (port `631` / `443`), `Connection: close` cleanup, chunked upload progress, `0x0507` busy retry with backoff, `0x040B` minimal-attribute fallback, `Get-Job-Attributes` polling (reports `"Print complete!"` only on `job-state == completed`), and dedicated-thread `Cancel-Job` support.
- **True Hardware 2-Sided (Duplex) PDF Printing**: When a printer rejects raw `application/pdf` (`0x040A`), `PwgRasterEncoder` encodes selected pages into a single multi-page **`image/pwg-raster`** stream (PWG 5102.4) with `Duplex` / `Tumble` flags.
- **eSCL (AirScan)**: Auto-probes HTTP/HTTPS on ports `80`, `443`, `8080`, reads `Version` / `MaxWidth` / `MaxHeight` from `/ScannerCapabilities`, clears stale jobs from `/ScannerStatus`, tries progressive eSCL payloads on `HTTP 409`, and always sends `HTTP DELETE` on completion.

## Security

- **Android Keystore (`AES-256-GCM`)**: Wi-Fi Direct passwords are encrypted at rest via `KeystoreCrypto`.
- **TOFU Certificate Pinning**: `LanHttp` pins each private LAN printer's leaf TLS certificate SHA-256 fingerprint on first connection and rejects mismatches.
- **Cross-host redirect blocking**: Both `IppClient` and `EsclClient` reject redirects to any host other than the printer.
- **`android:allowBackup="false"`**: Prevents app data extraction via backups.
- **Thread-safe preferences**: `LocalPrefs` synchronizes all reads/writes and keeps background status checks from changing the active printer.
- **SHA-pinned GitHub Actions**: All workflow actions are pinned to 40-char commit SHAs.

## Download & Install

1. Open the **Actions** tab in this repository and select the latest green **Build app** run.
2. Under **Artifacts**, download **`MyEpsonPrint-release-apk`** (if signing secrets are set) or **`MyEpsonPrint-debug-apk`**.
3. Unzip on your phone and install the APK.

## Signed Release Build (GitHub Secrets)

To build a signed release APK in GitHub Actions, add these secrets under **Settings → Secrets and variables → Actions**:

| Secret | Description |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded contents of your `.jks` release keystore |
| `KEYSTORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Key alias inside the keystore |
| `KEY_PASSWORD` | Key password |

If `ANDROID_KEYSTORE_BASE64` is not set, the workflow automatically falls back to building a debug APK.

## Troubleshooting

- **Certificate mismatch after printer firmware update**: Delete the saved printer in **Manage Saved** (clears the pinned fingerprint) and re-add it.
- **`IPP error 0x507` (Busy)**: Printer is still finishing a job, waking up, or showing a paper/ink prompt. The app retries automatically; check the printer screen if it persists.
- **Scanning `HTTP 409`**: Confirm the scanner lid/document is ready and no other device is scanning. The error dialog shows the live `/ScannerStatus` state, URL, and response detail.
