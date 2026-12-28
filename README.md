# My Epson Print (v2.0)

An open-source Android clone of **Epson iPrint** built with Material 3, tailored for **Epson EcoTank L6460** and **Epson EcoTank L6390** (and other AirPrint / IPP / eSCL Wi-Fi printers).

## Features

- **Wi-Fi Discovery (mDNS/NSD)**: Automatically finds `_ipp._tcp` printers and `_uscan._tcp` scanners on your Wi-Fi network, or add any printer manually by IP address.
- **Photo & PDF Printing**: Live preview, paper size (A4, Letter, 4×6 in), borderless or margined layout, fit/crop, color or grayscale, duplex (one-sided, long-edge, short-edge), quality (draft/normal/high), and copy count.
- **Direct IPP Printing + System Fallback**: Sends PDF print jobs straight to your printer over Wi-Fi (`http://<ip>:631/ipp/print`) with Android `PrintManager` fallback.
- **Share-to-Print**: Appears in Android's Share menu for images and PDFs.
- **eSCL / AirScan Scanning**: Scan from **Flatbed (Glass)** or **ADF (Document Feeder)** to JPEG or PDF at 150 / 300 / 600 DPI, preview, share/save, or print a copy immediately.
- **Ink Levels & Maintenance**: Reads live printer state and EcoTank CMYK ink levels via IPP `Get-Printer-Attributes`, prints a built-in **CMYK Nozzle Check** pattern, and opens the printer's **Web Config** page for head cleaning & firmware settings.

## Download the APK

1. Open the **Actions** tab in this repository.
2. Select the latest successful **Build app** run.
3. Under **Artifacts**, download **`MyEpsonPrint-debug-apk`**.
4. Unzip it on your phone and install `app-debug.apk`.
