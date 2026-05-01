// TapNFlo — Local Server
// Connects: Kiosk (browser) ↔ Android NFC reader ↔ Wallet (browser)
// Run: node server.js
// Requires: npm install express ws cors

const express = require('express');
const { WebSocketServer } = require('ws');
const cors = require('cors');
const http = require('http');

const app = express();
const server = http.createServer(app);
const wss = new WebSocketServer({ server });

app.use(cors());
app.use(express.json());

// ─────────────────────────────────────
//  In-memory store (replace with DB later)
// ─────────────────────────────────────
const store = {
  users: {
    'UID123456': { name: 'Swayam', balance: 500, pin: null, threshold: 100 },
    'UID789ABC': { name: 'Rahul',  balance: 300, pin: null, threshold: 50  },
  },
  sessions: {},   // uid → { pin } for PIN-verified sessions
  pendingOrder: null,  // current order waiting for NFC tap
  log: [],
};

// ─────────────────────────────────────
//  WebSocket clients by role
// ─────────────────────────────────────
const clients = {
  kiosk:   new Set(),
  wallet:  new Set(),
  android: new Set(),
};

function broadcast(role, data) {
  const msg = JSON.stringify(data);
  clients[role].forEach(ws => {
    if (ws.readyState === 1) ws.send(msg);
  });
}

function broadcastAll(data) {
  ['kiosk','wallet','android'].forEach(r => broadcast(r, data));
}

// ─────────────────────────────────────
//  WebSocket connection handler
// ─────────────────────────────────────
wss.on('connection', (ws, req) => {
  const role = new URL(req.url, 'http://localhost').searchParams.get('role') || 'unknown';
  if (clients[role]) clients[role].add(ws);

  console.log(`[WS] ${role} connected  (${clients.kiosk.size}k ${clients.android.size}a ${clients.wallet.size}w)`);

  // Send current state on connect
  if (role === 'android') {
    ws.send(JSON.stringify({ type: 'server_hello', message: 'TapNFlo reader ready' }));
    if (store.pendingOrder) {
      ws.send(JSON.stringify({ type: 'order_pending', order: store.pendingOrder }));
    }
  }

  ws.on('message', (raw) => {
    let msg;
    try { msg = JSON.parse(raw); } catch { return; }
    handleWsMessage(role, ws, msg);
  });

  ws.on('close', () => {
    if (clients[role]) clients[role].delete(ws);
    console.log(`[WS] ${role} disconnected`);
  });
});

// ─────────────────────────────────────
//  WS message router
// ─────────────────────────────────────
function handleWsMessage(role, ws, msg) {
  console.log(`[WS:${role}]`, msg.type);

  // Android sends NFC tap event
  if (msg.type === 'nfc_tap' && role === 'android') {
    handleNfcTap(msg.uid);
    return;
  }

  // PIN confirmation from wallet app
  if (msg.type === 'pin_confirm') {
    handlePinConfirm(msg.uid, msg.pin);
    return;
  }

  // Kiosk cancels the order
  if (msg.type === 'cancel_order') {
    store.pendingOrder = null;
    broadcast('android', { type: 'order_cancelled' });
    return;
  }
}

// ─────────────────────────────────────
//  Core payment logic
// ─────────────────────────────────────
function handleNfcTap(uid) {
  const user = store.users[uid];

  if (!user) {
    broadcast('kiosk', { type: 'tap_result', success: false, reason: 'unknown_uid', uid });
    broadcast('android', { type: 'tap_result', success: false, reason: 'unknown_uid' });
    return;
  }

  if (!store.pendingOrder) {
    broadcast('android', { type: 'tap_result', success: false, reason: 'no_order' });
    return;
  }

  const { amount, items } = store.pendingOrder;

  // Needs PIN?
  if (amount > user.threshold) {
    broadcast('kiosk', {
      type: 'pin_required',
      uid,
      name: user.name,
      amount,
      balance: user.balance,
    });
    broadcast('android', { type: 'pin_required', name: user.name, amount });
    return;
  }

  // Direct deduct
  executePayment(uid, amount, items);
}

function handlePinConfirm(uid, pin) {
  const user = store.users[uid];
  if (!user || !store.pendingOrder) return;

  if (user.pin && user.pin !== pin) {
    broadcast('kiosk', { type: 'pin_rejected', uid });
    broadcast('wallet', { type: 'pin_rejected', uid });
    return;
  }

  // First time setting PIN
  if (!user.pin) user.pin = pin;

  const { amount, items } = store.pendingOrder;
  executePayment(uid, amount, items);
}

function executePayment(uid, amount, items) {
  const user = store.users[uid];

  if (user.balance < amount) {
    const result = {
      type: 'payment_result',
      success: false,
      reason: 'insufficient_balance',
      uid,
      name: user.name,
      amount,
      balance: user.balance,
    };
    broadcastAll(result);
    return;
  }

  user.balance -= amount;

  const entry = {
    uid,
    name: user.name,
    amount,
    items,
    balanceAfter: user.balance,
    ts: Date.now(),
  };
  store.log.unshift(entry);
  store.pendingOrder = null;

  const result = {
    type: 'payment_result',
    success: true,
    uid,
    name: user.name,
    amount,
    balanceAfter: user.balance,
    items,
  };

  console.log(`[PAY] ${user.name} paid ${amount}pts → balance: ${user.balance}`);
  broadcastAll(result);
}

// ─────────────────────────────────────
//  REST API
// ─────────────────────────────────────

// Kiosk: submit order, returns orderId
app.post('/api/order', (req, res) => {
  const { items, amount } = req.body;
  if (!items || !amount) return res.status(400).json({ error: 'items and amount required' });

  store.pendingOrder = { items, amount, ts: Date.now() };

  // Tell Android reader an order is waiting
  broadcast('android', { type: 'order_pending', order: store.pendingOrder });

  console.log(`[ORDER] ${amount}pts — ${items.length} items`);
  res.json({ ok: true, order: store.pendingOrder });
});

// Android: register/confirm UID mapping (used when chip arrives)
app.post('/api/register', (req, res) => {
  const { uid, name, pin } = req.body;
  if (!uid || !name) return res.status(400).json({ error: 'uid and name required' });

  if (!store.users[uid]) {
    store.users[uid] = { name, balance: 500, pin: pin || null, threshold: 100 };
  }
  res.json({ ok: true, user: store.users[uid] });
});

// Wallet: get user info by UID
app.get('/api/user/:uid', (req, res) => {
  const user = store.users[req.params.uid];
  if (!user) return res.status(404).json({ error: 'not found' });
  res.json({ uid: req.params.uid, ...user });
});

// Wallet: update PIN or threshold
app.patch('/api/user/:uid', (req, res) => {
  const user = store.users[req.params.uid];
  if (!user) return res.status(404).json({ error: 'not found' });
  if (req.body.pin !== undefined) user.pin = req.body.pin;
  if (req.body.threshold !== undefined) user.threshold = req.body.threshold;
  if (req.body.balance !== undefined) user.balance = req.body.balance; // dev only
  res.json({ ok: true });
});

// Transaction log
app.get('/api/log/:uid', (req, res) => {
  const entries = store.log.filter(e => e.uid === req.params.uid);
  res.json(entries);
});

// Health check
app.get('/api/ping', (req, res) => res.json({ ok: true, ts: Date.now() }));

// ─────────────────────────────────────
//  Start
// ─────────────────────────────────────
const PORT = process.env.PORT || 3000;
server.listen(PORT, '0.0.0.0', () => {
  console.log(`\n TapNFlo server running`);
  console.log(` http://localhost:${PORT}`);
  console.log(` WS:  ws://localhost:${PORT}?role=kiosk|wallet|android\n`);
});
