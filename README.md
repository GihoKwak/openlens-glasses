<p align="center">
  <img src="docs/banner.png" alt="OpenLens banner" width="100%" />
</p>

<p align="center">
  <strong>English</strong> · <a href="README.ko.md">한국어</a>
</p>

<h1 align="center">OpenLens — Gemini Live for HeyCyan-Compatible AI Smart Glasses</h1>

<h3 align="center">Keep your phone in your pocket. Look, ask, and hear answers straight through your smart glasses.</h3>

<p align="center">
  <strong>OpenLens</strong> is an open-source, serverless (BYOK) Android companion app for <strong>HeyCyan-compatible dual-chip BLE + Wi-Fi AI smart glasses</strong>.<br/>
  Wire your own <strong>Gemini Live API</strong> key straight to your glasses for real-time voice AI, point-of-view photo Q&A, 1fps live vision, streaming translation, and phone controls.
</p>

<p align="center">
  <a href="https://github.com/hyeok-yoo/openlens-glasses/releases"><img src="https://img.shields.io/github/v/release/hyeok-yoo/openlens-glasses?style=for-the-badge&color=007AFF" alt="Release" /></a>
  <img src="https://img.shields.io/badge/Android-10%2B-34C759?style=for-the-badge&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/Kotlin-Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin Compose" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue?style=for-the-badge" alt="Apache-2.0" /></a>
  <a href="https://github.com/hyeok-yoo/openlens-glasses/stargazers"><img src="https://img.shields.io/github/stars/hyeok-yoo/openlens-glasses?style=for-the-badge&color=F59E0B" alt="Stars" /></a>
  <a href="https://github.com/sponsors/hyeok-yoo"><img src="https://img.shields.io/badge/Sponsor-hyeok--yoo-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Sponsor" /></a>
</p>

<p align="center">
  <a href="#what-do-you-actually-use-ai-glasses-for">Use Cases</a> ·
  <a href="#why-openlens">Why</a> ·
  <a href="#features">Features</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#how-it-works">How It Works</a> ·
  <a href="#privacy--api-data-notice">Privacy &amp; API Notice</a> ·
  <a href="#faq">FAQ</a>
</p>

---

## What Do You Actually Use AI Glasses For?

*"Can't I just pull out my phone and open Gemini?"* That is the first question everyone asks.

The difference isn't the feature list — it's **friction**. Reaching into your pocket, unlocking the screen, launching the camera, and staring down takes just enough effort that nine times out of ten you skip asking. Glasses keep your head up and both hands free: one temple tap or a quick phrase sends your question and plays the answer into open-ear speakers without blocking the world around you.

- **When your hands are messy or busy (Cooking, DIY, Repairs):** Standing over a pan with oiled hands — *"Does this look ready to flip? Set a 3-minute timer."* Stuck on flat-pack furniture, a PC build, or a bike repair? Say *"Turn on live camera"* and talk through what you're holding in real time.
- **Travel and foreign menus without awkward phone-pointing:** Instead of hovering a translator app over a restaurant menu, just look down and ask *"What's the house specialty here that isn't spicy?"* Switch to Translate mode to hear a local guide or clerk straight in your ears, or say *"Walk me back to the hotel"* with both hands on your luggage.
- **Grocery aisles, pharmacies, and shopping:** Holding two boxes with tiny nutrition labels — *"Which one has less sugar, and what does it go for online?"* OpenLens captures what's in front of you and chains a live web search into a single spoken answer.
- **Museums, galleries, and unfamiliar neighborhoods:** Skip renting audio guides or scanning QR plaques. Look at a painting or building and ask *"Who made this, and why is it built that way?"* — then keep asking follow-ups. Say *"Keep that photo"* anytime you want a placard or view saved to your gallery.
- **Whiteboards, lectures, and thoughts on the move:** Glance at a schedule poster or whiteboard and say *"Add that date to my calendar"* or *"Save the key points as a note."* Walking in the rain with an umbrella? Skip tracks, toggle the flashlight, start Google Maps or Naver Map, or draft a text by voice. Ideas you talk through on a walk stay in your local history as text and snapshots, ready to pick back up later.

---

## Why OpenLens

The glasses hardware is light and capable, but stock companion apps bounce your voice and photos through vendor cloud servers, lock you to sluggish single-turn models, and stay cut off from your phone's tools. OpenLens wires your glasses directly to **your own Gemini API key** on your phone.

| | Stock Vendor App | OpenLens (BYOK) |
|---|---|---|
| **Data path** | Glasses → Phone → Vendor cloud | Glasses → Phone → Your Gemini API directly |
| **Voice AI** | Single-turn, slow round-trip | Real-time bidirectional `gemini-live-1` / `gemini-4-live` (barge-in supported) |
| **Visual Q&A** | Manual capture & wait | Voice-triggered BLE snapshots + on-demand 1fps Wi-Fi Direct vision |
| **Live Translation** | Separate mode / limited | `gemini-4-live-translate` streaming audio into open-ear speakers |
| **Phone Controls** | None | Timers, alarms, navigation, flashlight, media, calls/SMS, notes |
| **Conversation Log** | Vendor account required | 100% local SQLite on your phone, continue past chats anytime |

> **Coexistence with your stock app:** OpenLens does not replace initial pairing, OTA firmware updates, or vendor authentication. On newer firmware with a power-on session gate, connect your stock glasses app once after powering on, swipe it closed from Recents, and use OpenLens for the rest of the session.

---

## Features

- **Real-time Voice AI (`gemini-live-1` · `gemini-4-live`):** Full-duplex BLE Opus microphone stream with open-ear speaker echo suppression and A2DP stereo output (never drops to low-quality phone-call audio). Uses `gemini-live-1` by default and falls back automatically to `gemini-4-live`.
- **Hands-Free Visual Q&A:** Ask *"What's in front of me?"* or double-press the AI temple button to capture a BLE snapshot (`960×720`) and attach it directly to the AI turn. Say *"Keep that photo"* to save any snapshot permanently to your gallery.
- **On-Demand Live Vision (1fps HD):** Say *"Turn on live camera"* to open a silent Wi-Fi Direct P2P RTSP stream (`1600×1200`) while keeping your phone's internet active. *(Note: firmware locks the glasses mic during RTSP, so live video uses the phone microphone by default; a BLE snapshot-loop option keeps the glasses mic.)*
- **Real-Time Translation (`gemini-4-live-translate`):** Switch to Translate mode to hear live speech translated directly into your open-ear speakers.
- **Pocket Phone Controls:** Start navigation (Naver Map / Google Maps), set timers & alarms, toggle flashlight, control media, save notes, add calendar events, open apps, or open prefilled call/SMS screens by voice.
- **Hands-Free End & Quiet Mode:** Say *"End conversation"* to close the session cleanly, or enable Quiet Mode for silent transcript-only answers in libraries or subways.
- **Wi-Fi Direct Media Import:** Pull full-resolution photos, videos, and recordings from the glasses directly into your Android Gallery (`Pictures/OpenLens`, `Movies/OpenLens`).
- **Zero-Idle Battery & Silent Notification:** Uses Android `CompanionDeviceManager` so the foreground service runs only while the glasses are connected, with an option to keep standby notifications silent.
- **1-Minute Guided Setup & In-App Updater:** Built-in 3-step onboarding with one-tap Google AI Studio link, clipboard paste, bottom-sheet pickers for voice and language, and in-app GitHub Release update checks.

---

## Quick Start

1. **Install APK:** Download the latest release APK from [Releases](https://github.com/hyeok-yoo/openlens-glasses/releases) and install it on Android 10+.
2. **Finish the 3-step setup inside OpenLens:**
   - **Step 1:** Pair your glasses in Android Bluetooth settings, then pick them from the list.
   - **Step 2:** Tap **Get Free API Key** (opens [Google AI Studio](https://aistudio.google.com/apikey)), copy your key, and tap **Paste**.
   - **Step 3:** Review the 3 temple button / voice gestures and tap **Start**.
3. **If your glasses have a newer firmware session gate:**
   - After turning the glasses on, open your stock glasses app until it shows **Connected**.
   - Swipe the stock app closed from Android Recents (keeps the glasses powered on and prevents button conflicts).
   - Open OpenLens — it automatically detects the open session and is ready until you power the glasses off.

---

## How It Works

```mermaid
flowchart LR
    G["Smart Glasses<br/>(BLE Opus + Camera)"] <-->|"BLE GATT &<br/>Wi-Fi Direct P2P"| A["OpenLens Android<br/>(:core + Foreground Service)"]
    A <-->|"WSS (Your API Key)"| L["Google Gemini Live API<br/>(gemini-live-1 / 4-live / translate)"]
    A --> D["Local SQLite &<br/>Android Gallery"]
```

- **Clean architecture (`:core` + `:android`):** Protocol framing (`0xBC` + CRC-16/MODBUS), state machine, and Live WebSocket client live in `:core` with zero Android SDK dependencies. See [docs/protocol.md](docs/protocol.md).
- **Zero vendor binaries:** Built cleanly without proprietary `.aar` or `.so` blobs; decodes standard RFC 6716 BLE Opus audio with Android's built-in `MediaCodec`.
- **Official partner SPI:** Includes a clean `TicketProvider` / `TicketProviderFactory` interface for devices or future official partner SDK integrations without embedding any vendor endpoints in the open-source codebase.

---

## Privacy & API Data Notice

OpenLens has **no backend server** — your API key is encrypted locally in Android Keystore (AES-256-GCM), and conversation logs stay on your device. However, audio and images during AI sessions are sent directly from your phone to **Google's Gemini API** under the terms of the key you provide:

- **Google Gemini API Free Tier:** Zero Data Retention (ZDR) does **not** apply. Under Google's Free Tier terms (outside EEA/UK/Switzerland), prompts, audio, and images **may be used by Google to improve and train models** and may be reviewed by human reviewers. Do not capture or speak sensitive personal or confidential information on the free tier.
- **Paid Tier (Billing linked / Tier 1+):** Under Google's Paid Services terms, inputs and outputs are **not used to train Google models** (short-term abuse/safety logging still applies). Full Zero Data Retention (ZDR) requires a Google Cloud project with explicit ZDR approval.
- **Camera LED & Recording Law:** OpenLens never disables or bypasses the glasses' recording indicator LED. Users are solely responsible for complying with local privacy, photography, and wiretapping laws (e.g., never recording third-party conversations you are not part of).

---

## FAQ

**Does OpenLens work without installing the stock app?**
On older firmware without a BLE session gate, yes. On newer firmware that enforces a power-on session gate, you need the stock app once per power cycle to unlock the glasses (or an official partner credential via `TicketProvider`).

**Why does Live Vision use my phone's microphone?**
The glasses firmware refuses BLE microphone capture while Wi-Fi RTSP video is streaming (`busy=20`), and its RTSP audio track sends zero packets. OpenLens keeps high-quality A2DP audio on the glasses speakers while capturing your voice via the phone microphone. If you prefer keeping the glasses mic, enable *"Prefer glasses mic during live vision"* in Advanced Settings to switch to a BLE snapshot loop.

**Why did web search work on a free API key?**
When native Live Google Search is refused on free-tier keys (`1011`), OpenLens automatically falls back to a `web_search` tool bridge using your same key via REST search grounding.

---

## Support

If OpenLens made your smart glasses genuinely useful, leaving a **Star** on this repository helps others find it.

- Support ongoing open-source work: [GitHub Sponsors](https://github.com/sponsors/hyeok-yoo)
- Found a bug or have a feature idea? Open an [Issue](https://github.com/hyeok-yoo/openlens-glasses/issues).

---

<p align="center">
  Made by <strong>Hyeok Yoo (나아가자)</strong> · Apache License 2.0<br/>
  <sub>Independent open-source project. Not affiliated with, endorsed by, or sponsored by any smart glasses manufacturer, distributor, or AI provider. All trademarks belong to their respective owners.</sub>
</p>
