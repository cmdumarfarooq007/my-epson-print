# MyPrint (`v11.0.0`)

A fast, lightweight Android printing & scanning utility tailored for **Epson EcoTank L6390** and **Epson EcoTank L6460** (works with other AirPrint / IPP / eSCL Wi-Fi printers too).

## Screens & Features

| Screen | What it does |
|---|---|
| **Home** | Option B **Dual-Printer Command Center** with side-by-side **L6460 / L6390** cards, inline **BK / C / M / Y** ink bars, Wi-Fi mode pill (Router vs Wi-Fi Direct), 2×2 Quick Actions (**Print Photo**, **Print Document**, **Scan**, **Ink & Maintain**), and inline **Reprint** rows. |
| **Print Photos** | Interactive drag/pinch/resize canvas backed by lightweight `PhotoItem` metadata (per-photo **rotation**, **placement**, **copies `1–99`**, and **left/right reordering** on the dark filmstrip). Prints each photo on its own page by default (2-up / 4-up available in Print Settings). |
| **Print Documents** | PDF viewer with left/right page arrows (`‹` / `›`), bold `X/Y` counter, password-protected PDF unlocking (e.g. Aadhaar cards), and **100% offline local conversion** for `.docx`, `.xlsx`, and `.pptx` files via `OfficeConverter` (with an honest `"Open in Another App"` fallback for legacy `.doc`/`.xls`/`.ppt` or unsupported layouts). |
| **Print Settings** | Inline live printer cards matching Home plus dynamic IPP capability detection (`PrinterCapabilities`): **hides unsupported rows** (duplex, color, paper source, media types/sizes, quality) per printer and saves settings separately for each printer. |
| **Scan & Scan Settings** | eSCL (AirScan) scanning from **Document Table (Flatbed)** or **ADF (Document Feeder)** with **2-Sided (Duplex) ADF** support when advertised by the scanner. Post-scan editing includes **interactive 4-corner Crop**, **Brightness / Contrast / Auto Enhance**, **rotate**, **delete**, **multi-page reorder** (disk-backed temp files), and a **Save** dialog for custom filename + PDF / JPEG format. |
| **Maintenance** | Shows **Printer Status**, **Remaining Ink/Toner** split gauge bars, **Maintenance Box Service Life** (IPP + SNMPv2c fallback), **Nozzle Check & Head Cleaning** (honest WebConfig probe + guided on-panel steps and 1-tap **Open Printer Web Page**), **Print Test Page (CMYK)**, and **Connection Diagnostics**. |

## Protocols & Reliability

- **IPP / IPPS (RFC 8010/8011)**:
  - Automatic `HTTP 426 → HTTPS/IPPS` upgrade (port `631` / `443`), `Connection: close` cleanup, streaming `image/pwg-raster` for hardware 2-sided PDFs on L6460/L6390.
  - **`Create-Job (0x0005)` + `Send-Document (0x0006)`**: Groups multi-page non-duplex photo/JPEG sequences when the printer advertises those operations in `operations-supported`, falling back cleanly to `Print-Job (0x0002)`.
  - **Dual-Bar Progress & Real Page Counts**: Monotonic `Total` bar + per-page step bar driven by `job-impressions-completed` from `Get-Job-Attributes (0x0009)`.
  - **Live Mid-Job Alerts**: Maps `printer-state-reasons` / `job-state-reasons` into clear amber warnings (**Ink Low / Empty**, **Maintenance Box Nearly Full**) and red blocking banners (**Paper Out**, **Paper Jam**, **Cover Open**, **Paper Size Mismatch**, **Maintenance Box Full**) inside the progress dialog.
  - **Immediate Cancellation**: Aborts the active HTTP socket immediately and confirms `Cancel-Job (0x0008)` state before dismissing `"Cancelling..."`.
- **eSCL (AirScan)**:
  - Reads `/ScannerCapabilities` (`Version`, `MaxWidth`/`MaxHeight`, `DocumentFormat`, `ColorMode`, `DiscreteResolutions`, `AdfDuplexInputCaps`), clears stale jobs from `/ScannerStatus`, sends `<scan:Duplex>true</scan:Duplex>` only when ADF duplex is supported and enabled, and always sends `HTTP DELETE` to free the scanner.
- **Offline Office Conversion (`OfficeConverter`)**:
  - Parses modern Open XML `.docx`, `.xlsx`, and `.pptx` locally on-device with zero cloud uploads and renders text/headings/tables/slides to Android `PdfDocument` pages.
- **Honest Hardware Maintenance (`EpsonMaintenanceClient`)**:
  - Probes Epson WebConfig maintenance endpoints without bypassing authentication or faking success. When firmware requires login or doesn't expose direct triggers, guides the user directly to the printer web page and on-panel steps.

## Dual Printer Setup (L6390 & L6460)

Both **Wi-Fi Direct** (`192.168.223.1`) and **Home/Office Wi-Fi router** setups are supported:

- Strict separation: on a router Wi-Fi network, the picker shows live mDNS printers only; outside router Wi-Fi, it scans live `DIRECT-*-EPSON*` SSIDs.
- Printers are keyed by **`IP + Wi-Fi SSID`**, so both printers can share `192.168.223.1` without overwriting each other.
- **"My Printers only"** filter keeps neighbor printers hidden by default (toggle **Show All Nearby Printers** inside `MANAGE SAVED`).

## Security

- **Android Keystore (`AES-256-GCM`)**: Wi-Fi Direct passwords are encrypted at rest via `KeystoreCrypto`.
- **TOFU Certificate Pinning**: `LanHttp` pins each private LAN printer's leaf TLS certificate SHA-256 fingerprint on first connection and rejects mismatches.
- **Cross-host redirect blocking**: Both `IppClient` and `EsclClient` reject redirects to any host other than the printer.
- **`android:allowBackup="false"`**: Prevents app data extraction via backups.
- **Thread-safe preferences**: `LocalPrefs` synchronizes all reads/writes and keeps background status checks from changing the active printer.
- **SHA-pinned GitHub Actions**: All workflow actions are pinned to 40-char commit SHAs.

## Hardware Validation Notes

- **Verified on physical L6460 & L6390 diagnostics**: Both advertise `image/pwg-raster`, `image/urf`, `image/jpeg`, `two-sided-long-edge`/`two-sided-short-edge`, and eSCL DPIs `[100, 200, 300, 600, 1200]`. Neither supports raw `application/pdf` over IPP.
- **Honest limitations**:
  - Direct app-triggered hardware **Nozzle Check / Head Cleaning** is not universally exposed over IPP on Epson EcoTank firmware; the app probes honestly and provides 1-tap WebConfig + on-panel instructions alongside the **Print Test Page (CMYK)** fallback.
  - Complex Office formatting (embedded charts/SmartArt/macros) and legacy binary `.doc`/`.xls`/`.ppt` files should be opened via the offered **"Open in Another App"** button.
  - **2-Sided ADF Scan** is shown only when the scanner's `/ScannerCapabilities` explicitly advertises `AdfDuplexInputCaps` or `Duplex`.

## Download & Install

1. Open the **Actions** tab in this repository and select the latest green **Build app** run.
2. Under **Artifacts**, download **`MyEpsonPrint-release-apk`** (if signing secrets are set) or **`MyEpsonPrint-debug-apk`**.
3. Unzip on your phone and install the APK.
