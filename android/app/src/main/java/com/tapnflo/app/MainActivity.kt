package com.tapnflo.app

import android.app.PendingIntent
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.MifareClassic
import android.nfc.tech.MifareUltralight
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import android.nfc.tech.NfcB
import android.nfc.tech.NfcF
import android.nfc.tech.NfcV
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "TapNFlo"
        // ── Change this to your laptop's local IP ──
        private const val SERVER_HOST = "192.168.29.10"
        private const val SERVER_PORT = 3000
        private val WS_URL  get() = "ws://$SERVER_HOST:$SERVER_PORT?role=android"
        private val API_URL get() = "http://$SERVER_HOST:$SERVER_PORT/api"
    }

    private var nfcAdapter: NfcAdapter? = null
    private var webSocket: WebSocket? = null
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // UI refs
    private lateinit var tvStatus: TextView
    private lateinit var tvOrderInfo: TextView
    private lateinit var tvInstruction: TextView
    private lateinit var viewStatusDot: View
    private lateinit var tvServerStatus: TextView

    // State
    private var pendingOrder: JSONObject? = null
    private var wsConnected = false

    // ──────────────────────────────────────────
    //  Lifecycle
    // ──────────────────────────────────────────
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus      = findViewById(R.id.tvStatus)
        tvOrderInfo   = findViewById(R.id.tvOrderInfo)
        tvInstruction = findViewById(R.id.tvInstruction)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvServerStatus = findViewById(R.id.tvServerStatus)

        nfcAdapter = NfcAdapter.getDefaultAdapter(this)

        if (nfcAdapter == null) {
            showStatus("NFC not supported on this device", StatusType.ERROR)
            return
        }
        if (!nfcAdapter!!.isEnabled) {
            showStatus("NFC is disabled — enable it in Settings", StatusType.ERROR)
            return
        }

        connectWebSocket()
        showStatus("Connecting to server…", StatusType.IDLE)
    }

    override fun onResume() {
        super.onResume()
        enableNfcForegroundDispatch()
    }

    override fun onPause() {
        super.onPause()
        nfcAdapter?.disableForegroundDispatch(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        webSocket?.close(1000, "Activity destroyed")
    }

    // ──────────────────────────────────────────
    //  NFC foreground dispatch
    // ──────────────────────────────────────────
    private fun enableNfcForegroundDispatch() {
        val intent = Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val filters = arrayOf(IntentFilter(NfcAdapter.ACTION_TAG_DISCOVERED))
        val techLists = arrayOf(
            arrayOf(NfcA::class.java.name),
            arrayOf(NfcB::class.java.name),
            arrayOf(NfcF::class.java.name),
            arrayOf(NfcV::class.java.name),
            arrayOf(IsoDep::class.java.name),
            arrayOf(MifareClassic::class.java.name),
            arrayOf(MifareUltralight::class.java.name),
            arrayOf(Ndef::class.java.name),
        )
        nfcAdapter?.enableForegroundDispatch(this, pending, filters, techLists)
    }

    // ──────────────────────────────────────────
    //  NFC intent received
    // ──────────────────────────────────────────
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == NfcAdapter.ACTION_TAG_DISCOVERED ||
            intent.action == NfcAdapter.ACTION_TECH_DISCOVERED ||
            intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {

            val tag: Tag? = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
            tag?.let { processTag(it) }
        }
    }

    private fun processTag(tag: Tag) {
        val uid = bytesToHex(tag.id).uppercase()
        Log.d(TAG, "NFC tap — UID: $uid")
        vibrateSuccess()

        if (!wsConnected) {
            showStatus("Not connected to server", StatusType.ERROR)
            Toast.makeText(this, "Server not connected", Toast.LENGTH_SHORT).show()
            return
        }

        if (pendingOrder == null) {
            showStatus("No order pending", StatusType.WARNING)
            showInstruction("Ask the customer to place an order on the kiosk first")
            return
        }

        showStatus("Card read: $uid", StatusType.SUCCESS)
        sendNfcTap(uid)
    }

    // ──────────────────────────────────────────
    //  WebSocket
    // ──────────────────────────────────────────
    private fun connectWebSocket() {
        val request = Request.Builder().url(WS_URL).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {

            override fun onOpen(ws: WebSocket, response: okhttp3.Response) {
                Log.d(TAG, "WS connected")
                wsConnected = true
                runOnUiThread {
                    setServerDot(true)
                    tvServerStatus.text = "Server: $SERVER_HOST:$SERVER_PORT"
                    showStatus("Ready — waiting for order", StatusType.IDLE)
                    showInstruction("Waiting for a customer to place an order on the kiosk")
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                Log.d(TAG, "WS message: $text")
                runOnUiThread { handleServerMessage(text) }
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                onMessage(ws, bytes.utf8())
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: okhttp3.Response?) {
                Log.e(TAG, "WS failure: ${t.message}")
                wsConnected = false
                runOnUiThread {
                    setServerDot(false)
                    tvServerStatus.text = "Server: disconnected"
                    showStatus("Connection failed — retrying…", StatusType.ERROR)
                    showInstruction("Make sure the server is running on $SERVER_HOST:$SERVER_PORT")
                }
                // Retry after 3s
                android.os.Handler(mainLooper).postDelayed({ connectWebSocket() }, 3000)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                wsConnected = false
                runOnUiThread { setServerDot(false) }
            }
        })
    }

    private fun sendNfcTap(uid: String) {
        val msg = JSONObject().apply {
            put("type", "nfc_tap")
            put("uid", uid)
        }
        webSocket?.send(msg.toString())
    }

    // ──────────────────────────────────────────
    //  Server message handler
    // ──────────────────────────────────────────
    private fun handleServerMessage(raw: String) {
        val msg = try { JSONObject(raw) } catch (e: Exception) { return }

        when (msg.getString("type")) {
            "server_hello" -> {
                showStatus("Connected to TapNFlo server", StatusType.SUCCESS)
            }

            "order_pending" -> {
                val order = msg.getJSONObject("order")
                pendingOrder = order
                val amount = order.getInt("amount")
                val items  = order.getJSONArray("items")
                val count  = items.length()
                tvOrderInfo.visibility = View.VISIBLE
                tvOrderInfo.text = "Order: $count item${if (count > 1) "s" else ""} — $amount pts"
                showStatus("Order ready — ask customer to tap", StatusType.SUCCESS)
                showInstruction("Hold the NFC reader near the customer's card or phone")
                vibrateAttention()
            }

            "order_cancelled" -> {
                pendingOrder = null
                tvOrderInfo.visibility = View.GONE
                showStatus("Order cancelled", StatusType.WARNING)
                showInstruction("Waiting for a new order from the kiosk")
            }

            "pin_required" -> {
                val name   = msg.getString("name")
                val amount = msg.getInt("amount")
                showStatus("PIN required — $name ($amount pts)", StatusType.WARNING)
                showInstruction("Customer must enter their PIN on the kiosk screen")
            }

            "pin_rejected" -> {
                showStatus("Wrong PIN — try again", StatusType.ERROR)
                vibrateError()
            }

            "payment_result" -> {
                val success = msg.getBoolean("success")
                val name    = msg.optString("name", "?")
                val amount  = msg.optInt("amount", 0)

                if (success) {
                    val balAfter = msg.getInt("balanceAfter")
                    pendingOrder = null
                    tvOrderInfo.visibility = View.GONE
                    showStatus("✓ Paid — $name · $amount pts", StatusType.SUCCESS)
                    showInstruction("Payment accepted. Balance remaining: $balAfter pts")
                    vibrateSuccess()
                } else {
                    val reason = msg.optString("reason", "unknown")
                    showStatus("✗ Payment failed — $reason", StatusType.ERROR)
                    showInstruction(if (reason == "insufficient_balance") "Insufficient balance on this card" else "Payment declined")
                    vibrateError()
                }
            }

            "tap_result" -> {
                val success = msg.getBoolean("success")
                val reason  = msg.optString("reason", "")
                if (!success) {
                    showStatus("Tap rejected: $reason", StatusType.ERROR)
                    if (reason == "unknown_uid") {
                        showInstruction("This card is not registered. Register it via the wallet app.")
                    }
                }
            }
        }
    }

    // ──────────────────────────────────────────
    //  REST helpers (registration)
    // ──────────────────────────────────────────
    fun registerCard(uid: String, name: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val body = JSONObject().apply {
                    put("uid", uid)
                    put("name", name)
                }.toString().toRequestBody("application/json".toMediaType())

                val req = Request.Builder().url("$API_URL/register").post(body).build()
                val resp = client.newCall(req).execute()
                val result = resp.body?.string()
                withContext(Dispatchers.Main) {
                    if (resp.isSuccessful) {
                        Toast.makeText(this@MainActivity, "Card registered for $name", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Registration failed: $result", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Network error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ──────────────────────────────────────────
    //  UI helpers
    // ──────────────────────────────────────────
    enum class StatusType { IDLE, SUCCESS, WARNING, ERROR }

    private fun showStatus(msg: String, type: StatusType) {
        tvStatus.text = msg
        val color = when (type) {
            StatusType.SUCCESS -> ContextCompat.getColor(this, R.color.status_success)
            StatusType.WARNING -> ContextCompat.getColor(this, R.color.status_warning)
            StatusType.ERROR   -> ContextCompat.getColor(this, R.color.status_error)
            StatusType.IDLE    -> ContextCompat.getColor(this, R.color.status_idle)
        }
        tvStatus.setTextColor(color)
        Log.d(TAG, "[STATUS] $msg")
    }

    private fun showInstruction(msg: String) {
        tvInstruction.text = msg
    }

    private fun setServerDot(connected: Boolean) {
        viewStatusDot.setBackgroundResource(
            if (connected) R.drawable.dot_green else R.drawable.dot_red
        )
    }

    // ──────────────────────────────────────────
    //  Haptic feedback
    // ──────────────────────────────────────────
    private fun vibrateSuccess() {
        vibrate(longArrayOf(0, 80, 60, 80))
    }

    private fun vibrateAttention() {
        vibrate(longArrayOf(0, 200))
    }

    private fun vibrateError() {
        vibrate(longArrayOf(0, 120, 80, 120, 80, 120))
    }

    private fun vibrate(pattern: LongArray) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
                @Suppress("DEPRECATION")
                v.vibrate(pattern, -1)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Vibration failed: ${e.message}")
        }
    }

    // ──────────────────────────────────────────
    //  Utility
    // ──────────────────────────────────────────
    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it) }
}
