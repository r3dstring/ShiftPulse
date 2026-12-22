# ShiftPulse v1.1 — Image OCR + Excel/CSV Shift Tracker

## Features
- **Offline Roster Image OCR**: Scan screenshots or photos (PNG/JPG/WebP) of shift tables using bundled ML Kit Text Recognition (`com.google.mlkit:text-recognition:16.0.1`) with 2D spatial column-lattice reconstruction.
- **Interactive OCR Review Sheet**: Set Column 1's start date for cropped screenshots, pick your name, and tap any cell to correct OCR misreads before saving.
- **Excel/CSV Import**: Zero-dependency `.xlsx` and `.csv` parser.
- **Exact Shift Reminders**: Pre-shift alerts + nightly tomorrow-shift briefings via `AlarmManager`.

## Build APK via GitHub Actions
Push all files to `main` and download `ShiftPulse-APK` from the **Actions** tab.
