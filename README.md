# ShiftPulse v2.0 — Duty Area Color Engine, Smart Roster & Widget

## What's New in v2.0
- **Automatic Cell-Color Duty Area Detection (Excel + Screenshots)**:
  - **Yellow** → `Field Duty`
  - **Blue** → `Intermediate Area`
  - **Pink** → `Product Area`
  - Parses OOXML `styles.xml` + `theme1.xml` (RGB, theme+tint, indexed colors) for `.xlsx` files AND samples interior cell background pixels during offline ML Kit image OCR.
- **Overnight Shift Awareness**: Correctly tracks active Night shifts (`C`/`N`) past midnight until handover.
- **Full Month Calendar & Stats**: Visual monthly grid with area indicator bars and monthly counts (Field / Intermediate / Product / Off).
- **Shift Mates View**: Instantly see which colleagues share your shift today or tomorrow along with their assigned duty areas.
- **Upgraded Home Screen Widget & Alerts**: Displays color-coded Duty Area badges right on the `4×2` widget and inside pre-shift & nightly notifications.
- **Month-Boundary Merging**: Uploading next month's roster merges seamlessly with previous dates so month-end Today/Tomorrow transitions never break.
