# ShiftPulse — Zero-Install Cloud APK Build

1. Create an empty private repository on GitHub (e.g., `shiftpulse`).
2. Extract this ZIP and push all files (including `.github/workflows/build-apk.yml`):
   ```bash
   git init -b main
   git add .
   git commit -m "Initial ShiftPulse project"
   git remote add origin https://github.com/<your-username>/shiftpulse.git
   git push -u origin main
   ```
3. Open the **Actions** tab on GitHub, wait ~2–3 minutes for `Build ShiftPulse APK` to finish, and download `app-debug.apk` from the **Artifacts** section directly onto your Android phone.
