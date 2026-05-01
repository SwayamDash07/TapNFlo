# TapNFlo — NFC Prepaid Payment System

A prototype NFC-based prepaid payment system where customers select food & beverage items on a kiosk and pay by tapping an NFC card on an Android phone acting as the reader.

---

## What it does

- Customer walks up to a kiosk (browser-based) and selects items
- Hits "Tap to pay" — the Android app activates as an NFC reader
- Customer taps their NFC card/sticker to the back of the Android phone
- The server reads the card's UID, looks up the linked wallet, deducts the balance
- For high-value transactions, a PIN is required on the kiosk screen
- Payment result is shown instantly on both the kiosk and Android app

---

## System Architecture

```
NFC Card ──tap──► Android App (reader)
                       │
                       │ WebSocket
                       ▼
                  Node.js Server ◄──── Kiosk (browser)
                       │
                       └──────────────► Wallet App (browser)
```

All devices communicate over a **local WiFi network**. No internet required during operation.

---

## Project Structure

```
tapnflo/
│
├── server/
│   ├── server.js          # Node.js backend — WebSocket + REST API
│   ├── package.json       # Server dependencies
│   └── kiosk.html         # Kiosk ordering UI (open in browser)
│
├── android/               # Android Studio project
│   ├── app/
│   │   ├── build.gradle
│   │   └── src/main/
│   │       ├── AndroidManifest.xml
│   │       ├── java/com/tapnflo/app/
│   │       │   └── MainActivity.kt      # NFC reader + WebSocket client
│   │       └── res/
│   │           ├── layout/activity_main.xml
│   │           ├── values/colors.xml
│   │           └── drawable/            # UI shape drawables
│   ├── build.gradle
│   ├── settings.gradle
│   └── gradle.properties
│
└── wallet/
    └── tapnflo-wallet.html   # Wallet app — balance, history, top-up
```

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend | Node.js, Express, WebSocket (ws) |
| Kiosk UI | Vanilla HTML/CSS/JS |
| Wallet UI | Vanilla HTML/CSS/JS + localStorage |
| Android app | Kotlin, OkHttp, Android NFC API |
| NFC hardware | NTAG213 stickers/cards |
| Communication | WebSocket (real-time) + REST (order submission) |

---

## Prerequisites

- **Node.js** v18 or higher — [nodejs.org](https://nodejs.org)
- **Android Studio** — [developer.android.com/studio](https://developer.android.com/studio)
- **Android phone** with NFC support (Android 8.0+)
- **NTAG213 NFC stickers or cards** (one per user)
- All devices on the **same local WiFi network**

---

## Setup & Running

### 1. Find your laptop's local IP

```bash
# Windows
ipconfig
# Look for IPv4 Address under Wireless LAN adapter Wi-Fi
# Example: 192.168.XX.XX
```

### 2. Start the server

```bash
cd tapnflo/server
npm install
node server.js
```

Server runs at `http://localhost:3000`

### 3. Open the kiosk

Open `tapnflo/server/kiosk.html` in Chrome.
In the server bar at the top enter `localhost:3000` and click Connect.
The dot turns green when connected.

### 4. Run the Android app

1. Open `tapnflo/android` in Android Studio
2. In `MainActivity.kt` line 20, set your laptop IP:
   ```kotlin
   private const val SERVER_HOST = "192.168.XX.XX" // replace with your server machine's IPv4 address
   ```
3. Connect your Android phone via USB
4. Press ▶ Run — the app installs and opens on your phone
5. Make sure your phone is on the same WiFi as your laptop

### 5. Register an NFC card

Tap an NFC card to the back of the Android phone.
The server terminal will print the card's UID:
```
[WS:android] nfc_tap
unknown UID: 04A3F21B6C4480
```
> NOTE: On some devices, the UID may not be captured reliably via the app. In such cases, use an external app. 

Register it via terminal:
```bash
curl -X POST http://localhost:3000/api/register \
  -H "Content-Type: application/json" \
  -d "{\"uid\":\"04A3F21B6C4480\",\"name\":\"Swayam\"}"
```

---

## Payment Flow

1. Customer adds items on kiosk → taps **⬡ Tap to pay**
2. Kiosk sends order to server via `POST /api/order`
3. Server notifies Android app: `order_pending`
4. Android shows **"Order ready — tap card"** and vibrates
5. Customer taps NFC card to back of Android phone
6. Android reads UID → sends `nfc_tap` to server
7. Server checks balance:
   - Amount ≤ threshold → deducts immediately
   - Amount > threshold → kiosk shows PIN pad → customer enters PIN
8. Server broadcasts `payment_result` to all connected devices
9. Kiosk shows success/failure, Android vibrates

---

## API Reference

| Method | Endpoint | Description |
|---|---|---|
| GET | `/api/ping` | Health check |
| POST | `/api/order` | Submit order from kiosk |
| POST | `/api/register` | Register a new NFC card |
| GET | `/api/user/:uid` | Get user info by UID |
| PATCH | `/api/user/:uid` | Update PIN or threshold |
| GET | `/api/log/:uid` | Get transaction history |

---

## Default Test Users

These are pre-loaded in `server.js` for testing:

| UID | Name | Balance | PIN Threshold |
|---|---|---|---|
| 0423BFC2C12191 | Swayam | 5000 pts | 100 pts |

The PIN and threshold can be modified through the Wallet app.

---

## Known Limitations (Prototype)

- User data is stored **in-memory** — resets when server restarts
- Only one kiosk and one Android reader supported at a time
- No admin panel for managing users yet
- Server IP must be manually updated in `MainActivity.kt`

---

## Built With

- [Express](https://expressjs.com/) — HTTP server
- [ws](https://github.com/websockets/ws) — WebSocket server
- [OkHttp](https://square.github.io/okhttp/) — Android HTTP + WebSocket client
- Android [NFC API](https://developer.android.com/guide/topics/connectivity/nfc)

---

## Author

Swayam — TapNFlo Prototype v0.1
