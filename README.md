# NectaGlide (Beta)

![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Language-Kotlin%20%2B%20Compose-7F52FF?logo=kotlin&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-00F0FF)
![Status](https://img.shields.io/badge/Status-Open%20Source%20Beta-FBBF24)

**NectaGlide** is a standalone, open-source, zero-backend Android voice and screen GUI agent built with Kotlin and Jetpack Compose. Powered purely by your own **Google AI Studio (Gemini) API key**, it brings a continuous, assistant-like agent experience to Android—complete with an animated cyber-neon cursor, free-tier model auto-routing, and native Digital Assistant integration.

> **⚠️ Beta Notice:** NectaGlide is an experimental **beta** project. It is not always stable, may occasionally miss taps or stall on complex screens, and relies on free-tier API quotas and Android OS permissions that vary across devices and OEM skins (such as Samsung One UI).

---

## ✨ Key Features

### 3 Operating Modes
1. **One-Time Prompt Mode:** Enter a task by text or Android's built-in speech-to-text. NectaGlide plans and executes steps autonomously with a glowing animated cursor until finished.
2. **Skydive Interactive Mode (Live Voice + Screen):** Connects to the Gemini Live WebSocket API for continuous, hands-free voice conversation and real-time screen actions.
3. **Learn / Guide Mode:** Instead of clicking for you, NectaGlide highlights the next target with a pulsing halo, arrow, or directional swipe ribbon and waits for your physical touch before advancing.

### Smart Controls & Customization
* **Digital Assistant Integration (`VoiceInteractionService`):** Set NectaGlide as your default Digital Assistant app in Android Settings so holding the power/side button (or corner swipe) launches **Skydive Interactive Mode** immediately.
* **Free-Tier Auto-Router & Quota Tracker:** Automatically prioritizes high-quota free Gemini models (such as Flash-Lite tiers and Gemma 4 fallbacks), tracks daily usage locally (resetting at midnight PT), cools down `429` rate-limited models, and supports manual model overrides in Settings.
* **Rich Action Set:** Supports `tap_node`, `tap_xy`, `tap_exact` (bypasses UI node snapping), `long_press` (hold), preset scrolls (`scroll_up`, `scroll_down`, `scroll_left`, `scroll_right`), and custom `swipe(x, y, x2, y2, durationMs)`.
* **Animated Cursor & HUD:** Choose from **Cyber Neon Blade**, **Stealth Pulse Dot**, or **Tactical Crosshair** with toggleable motion trails. Includes a draggable, collapsible **Floating HUD** with **Pause/Resume**, **STOP**, and a **Volume-Down double-press** hardware emergency kill switch.
* **Zero-Backend Privacy:** Your Gemini API key is encrypted on-device using **Android Keystore (AES/GCM)**. No external server, database, or telemetry is used.

---

## 🚀 Recent Improvements & Architecture Upgrades
* **Event-Driven Fresh Frame Capture:** Waits for UI content changes (`TYPE_WINDOW_CONTENT_CHANGED`) to settle and drains buffered `ImageReader` frames so the model always sees the latest screen state.
* **True Full-Screen Scaling:** Uses `WindowManager.maximumWindowMetrics` (including the 3-button navigation bar) and normalized `0..1000` coordinates to keep visual overlays and `dispatchGesture()` taps aligned.
* **Faint Coordinate Ruler & Last-Tap Marker:** Stamps a subtle `0..1000` ruler along the screenshot edges and a small crosshair at the previous tap location to improve precision on small web buttons.
* **Tiered Screenshot Compression:** Sends the latest frame at higher clarity (`900px`, `85%` JPEG) while keeping compact thumbnails for short-term step history, automatically cleared when the session stops.
* **Skydive Live Audio & Barge-In Overhaul:** Uses a dedicated queued `AudioTrack` playback loop, pauses frame spam while the model speaks to stop repeating sentences, flushes audio immediately on barge-in, and adds a **Mic Sensitivity Slider** in Settings.
* **Hard Pause & Background Persistence:** Atomic pause checks right before `dispatchGesture()` prevent extra clicks after pausing, and a partial wake lock helps keep sessions alive in the background.
* **Universal Guide Mode Touch Detection:** Advances on any click, long-click, scroll, selection, or window change instead of stalling on non-standard views.
* **Persistent CSV App Blocklist & Real Log Export:** Fixes Android `SharedPreferences` caching bugs when emptying the blocklist and exports real `ActionLogger` entries via **Copy Action Logs**.

---

## ⚠️ Known Limitations
* **Custom Canvas Apps & Games:** NectaGlide **cannot reliably play games or interact with custom canvas-rendered apps**. Because these apps do not expose standard `AccessibilityNodeInfo` UI trees, vision models struggle to calculate exact drag paths and board/grid coordinates consistently.
* **System Settings Overlay Hiding:** On Android 12+ and skins like Samsung One UI, the OS enforces anti-tapjacking rules (`HIDE_NON_SYSTEM_OVERLAY_WINDOWS`) that automatically hide floating overlays (the cursor and HUD) whenever you enter System Settings. The agent continues running in the background and overlays reappear once you leave Settings.
* **Screen Capture Dialog:** Standard `MediaProjection` requires explicit user consent on each new capture session (Android 14+ prevents third-party apps—including Digital Assistant apps—from silently self-granting screen capture).
* **No Hardware Wake Word:** Third-party apps cannot access privileged DSP hotword APIs (`@SystemApi`), so NectaGlide uses Android's zero-battery power-button/corner-swipe assistant trigger instead of a 24/7 background microphone loop.

---

## 🔒 Security Notes & Major Vulnerabilities
Because NectaGlide is a powerful, open-source beta tool with deep OS permissions, please understand these inherent risks before using or modifying it:

1. **Broad Screen & Input Access:** Enabling `AccessibilityService` and `MediaProjection` grants the app visibility over whatever is on your screen and the ability to perform taps, swipes, and text input on your behalf.
2. **Data Sent to Cloud AI:** Screenshots and visible UI text (excluding apps you explicitly add to your **App Blocklist**) are sent directly to Google's Gemini API using your API key. **Always add banking, UPI, and password manager apps to the blocklist.**
3. **Unintended or Destructive Actions:** Vision/LLM models can misinterpret screens, tap the wrong button, send unintended messages, or loop on toggles. Keep **Sensitive Action Confirmation** enabled in Settings and be ready to use the **double-press Volume Down** emergency kill switch.
4. **Prompt Injection Risk:** Text displayed on webpages, messages, or notifications inside screenshots could theoretically contain instructions that trick the AI model into taking unintended actions.
5. **Plaintext Action Logs & API Key Usage:** Local action logs store summaries of recent steps on-device (though your API key is never logged or exported in JSON backups). Protect your Google AI Studio key and review your usage limits regularly.

---

## 🛠️ Setup & Build (GitHub Actions)
1. Fork or clone this repository on GitHub.
2. Go to the **Actions** tab and run **Build NectaGlide APK** (builds automatically via Gradle on `ubuntu-latest`).
3. Download `NectaGlide-debug-apk` from **Artifacts**, unzip, and install `app-debug.apk`.
4. Open **Setup** inside NectaGlide:
   * Paste your free key from [Google AI Studio API Keys](https://aistudio.google.com/api-keys) and tap **Save & Test Key**.
   * Grant **Notifications**, **Microphone**, **Appear on Top (Overlay)**, **Accessibility Service**, and **Screen Capture**.
   * *(Android 13+ sideload tip: If Accessibility is greyed out, tap **Open App Info → ⋮ → Allow restricted settings**.)*
5. *(Optional)* To launch Skydive Live from your power button: go to **Android Settings → Apps → Choose default apps → Digital assistant app** and select **NectaGlide**.

---

## Credits & License
**Built by Parth Nirgide & Gemini**
* Portfolio: [basicportfolio1parthnirgide.netlify.app](https://basicportfolio1parthnirgide.netlify.app/)
* Contact: [contactmeparthnirgide.netlify.app](https://contactmeparthnirgide.netlify.app/)
---

## Free Student Resources (No Credit Card Required)

If you are a student or beginner building projects like this, check out these free Microsoft tools and learning resources:

- **[Azure for Students ($100 Free Credit)](https://azure.microsoft.com/free/students?wt.mc_id=studentamb_689561)** — Free cloud hosting, databases, and AI tools without needing a credit card.
- **[Free Microsoft Applied Skills Credentials](https://learn.microsoft.com/credentials/browse/?credential_types=applied%20skills&wt.mc_id=studentamb_689561)** — Earn verified, project-based credentials directly from Microsoft.
- **[VS Code C & C++ Setup Guide](https://code.visualstudio.com/docs/languages/cpp?wt.mc_id=studentamb_689561)** — Official step-by-step documentation to configure your coding environment.

This project is open source and licensed under the **MIT License**. See the `LICENSE` file in this repository for full terms.
