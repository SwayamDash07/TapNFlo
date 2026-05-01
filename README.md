# TapNFlo — Setup Guide

## What you're building

```
NFC Chip ──tap──► Android App ──WS──► Node.js Server ◄──WS── Kiosk (browser)
                                              │
                                        Wallet App (browser)
```

---

## 1. Server setup (your laptop)

```bash
cd tapnflo-server
npm install
node server.js
```

Server runs on port 3000. Find your laptop's local IP:
- Windows: `ipconfig` → look for IPv4 under Wi-Fi
- Mac/Linux: `ifconfig` → look for `inet` under en0

Example: `192.168.1.45`

---

## 2. Kiosk setup

Open `tapnflo-server/kiosk.html` in a browser.
Enter your laptop IP in the server bar at the top: `192.168.1.45:3000`
Click Connect. The dot should turn green.

---

## 3. Android app setup

1. Open the `tapnflo-android` folder in Android Studio
2. Edit `MainActivity.kt` line ~20:
   ```kotlin
   private const val SERVER_HOST = "192.168.1.45"  // ← your laptop IP
   ```
3. Make sure your phone and laptop are on the **same WiFi network**
4. Build & run on your Android phone (USB or wireless debug)
5. Enable NFC on the phone: Settings → Connected devices → NFC → ON

---

## 4. Register NFC chips (when they arrive)

When your NTAG213 chips arrive:

**Option A — via server API:**
```bash
curl -X POST http://localhost:3000/api/register \
  -H "Content-Type: application/json" \
  -d '{"uid":"YOUR_CHIP_UID","name":"Swayam"}'
```

**Option B — via NFC Tools app (Android):**
Install "NFC Tools" from Play Store → Read tab → tap chip → copy the UID.
Then register it via the API above.

**Find a chip's UID:**
Tap it with the Android app — it will show the UID on screen and log
"unknown_uid" to the server. Copy that UID and register it.

---

## 5. Full payment flow

1. Customer browses kiosk, adds items, taps "⬡ Tap to pay"
2. Kiosk sends order to server via REST POST `/api/order`
3. Server notifies Android app via WebSocket: `order_pending`
4. Android app shows "Order ready — ask customer to tap"
5. Customer taps NFC chip to back of Android phone
6. Android reads UID → sends `nfc_tap` to server via WS
7. Server looks up user by UID:
   - If amount ≤ threshold → deduct immediately → broadcast result
   - If amount > threshold → request PIN → kiosk shows PIN pad
8. Customer enters PIN → kiosk sends `pin_confirm` to server
9. Server verifies PIN → deducts → broadcasts `payment_result`
10. Kiosk shows success/failure, Android vibrates

---

## 6. Wallet app

Open `tapnflo-wallet.html` in a browser (separate tab or device).
Update server URL in the file if you want live sync (optional for now —
the wallet currently reads from localStorage for PIN/threshold settings).

---

## Default test users

| UID           | Name   | Balance | Threshold |
|---------------|--------|---------|-----------|
| UID123456     | Swayam | 500 pts | 100 pts   |
| UID789ABC     | Rahul  | 300 pts | 50 pts    |

These are in `server.js` → `store.users`. Edit freely.
PIN is set on first transaction — whatever the customer enters first becomes their PIN.

---

## File map

```
tapnflo-server/
  server.js          ← Node.js WebSocket + REST server
  kiosk.html         ← Kiosk ordering UI (open in browser)
  package.json

tapnflo-android/
  app/src/main/
    java/com/tapnflo/app/
      MainActivity.kt  ← NFC reader + WS client
    res/layout/
      activity_main.xml
    res/values/
      colors.xml
    AndroidManifest.xml
  app/build.gradle

tapnflo-wallet.html    ← Wallet app (balance, history, top-up)
```
