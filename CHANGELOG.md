# Changelog

All notable changes to **My Epson Print** are documented in this file.

## v6.3.0
- Fixed duplicate-IP conflict for dual Wi-Fi Direct printers (`192.168.223.1`) by keying saved printers on `IP + Wi-Fi SSID`.
- Added nearby Wi-Fi Direct SSID detection (`PrinterWifiHelper.getVisibleSsids`) so `PRINT` prints straight to the single online printer and shows the picker only when both are on.

## v6.2.1
- Added `/eSCL/ScannerCapabilities` parsing (`Version`, `MaxWidth`, `MaxHeight`) and progressive `ScanSettings` fallbacks for `HTTP 409`.
- Added `%PDF` magic-byte check to safely wrap JPEG fallbacks into PDFs.
- Replaced disappearing scan error toast with a readable dialog showing live `/ScannerStatus` state and URL.

## v6.2.0
- Rebuilt **Maintenance** screen (`Printer`, `Printer Status`, `Remaining Ink/Toner` split gauge bars, `Maintenance Box Service Life`, `Head Cleaning`, `Nozzle Check`).

## v6.1.0
- Added `PwgRasterEncoder` (`image/pwg-raster`, PWG 5102.4) for true hardware 2-sided (duplex) PDF printing when printers reject raw `application/pdf` (`0x040A`).
- Added eSCL `/ScannerStatus` stale-job cleanup and minimal XML retry on `HTTP 409`.

## v6.0.0
- Dedicated `cancelExecutor` and upload/retry cancellation support in `IppClient`.
- Strict completion reporting (`job-state == completed`).
- Thread-safe `LocalPrefs` with `updatePrinterMetadata()` so background checks never change the active printer.
- Print all sheets for 2-up and 4-up layouts.
- Preserved explicit page-1-only (`1–1`) range when previewing PDFs.
- Removed unused Gamma scan setting; added warning dialog before dropping duplex on JPEG fallback.
- Removed `text/plain` intent filters.
- Added TOFU SHA-256 certificate pinning (`LanHttp`) and cross-host redirect blocking.
- Encrypted Wi-Fi Direct passwords with Android Keystore AES-256-GCM (`KeystoreCrypto`) and set `allowBackup="false"`.
- Added signed release signing config via GitHub Secrets and pinned all GitHub Actions to commit SHAs.

## v5.0.0 – v5.6.0
- Added live Free/Busy printer picker, 0–100% progress bars, IPP job polling/cancel, eSCL `DELETE` job cleanup, and `Connection: close`.
- Added `Connect to the printer.` Wi-Fi prompt with auto-resume on return.
- Rebuilt **Scan**, **Scan Settings**, and **Print Documents** (`‹` / `›` arrows, `X/Y` counter, Printing Range in Print Settings).
- Added `ACTION_VIEW` ("Open with") and `ACTION_SEND_MULTIPLE`; kept multiple photos on separate pages by default.
- Optimized `PrintCanvasView` for hardware-accelerated rendering and added 160px thumbnail caching.
- Simplified Home screen to a clean 2×2 grid.

## v2.0.0 – v4.1.0
- Upgraded to Material 3 with IPP/IPPS, eSCL scanning, mDNS discovery, drag/pinch/corner-resize paper canvas, full-screen `Print Settings`, N-up layouts, Media Type, Paper Source, Print Date, Auto Correct, Sharpness, and horizontal `Printers` dialog with `WifiNetworkSpecifier`.
