package io.github.toctiztgt.phatmang

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.p2p.WifiP2pConfig
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var statusLine: TextView
    private lateinit var summaryLine: TextView
    private lateinit var toggleBtn: Button
    private lateinit var connBox: LinearLayout
    private lateinit var connSsid: TextView
    private lateinit var connPass: TextView
    private lateinit var connProxy: TextView
    private lateinit var connPac: TextView
    private lateinit var qrWifiImg: ImageView
    private lateinit var qrHint: TextView
    private lateinit var nameInput: EditText
    private lateinit var passInput: EditText
    private lateinit var bandSpinner: Spinner
    private lateinit var codeInput: EditText
    private lateinit var limitInput: EditText
    private lateinit var whitelistSwitch: Switch
    private lateinit var deviceList: LinearLayout
    private lateinit var emptyDevices: TextView

    private var lastSampleAt = 0L
    private var prevBytes = emptyMap<String, Long>()
    private var lastQrWifi = ""

    private val refreshTick = object : Runnable {
        override fun run() {
            renderLive()
            main.postDelayed(this, 1500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(this)
        setContentView(buildUi())
        loadInputs()
        renderLive()
    }

    override fun onResume() {
        super.onResume()
        main.post(refreshTick)
    }

    override fun onPause() {
        main.removeCallbacks(refreshTick)
        super.onPause()
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        if (req == REQ_PERMS && res.all { it == PackageManager.PERMISSION_GRANTED }) {
            startHotspot()
        } else if (req == REQ_PERMS) {
            Toast.makeText(this, "Cần cấp quyền Wi-Fi để phát mạng.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleHotspot() {
        if (Hub.serviceOn) {
            startService(Intent(this, HotspotService::class.java).setAction(HotspotService.ACTION_STOP))
        } else {
            val need = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                    need += Manifest.permission.NEARBY_WIFI_DEVICES
                }
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    need += Manifest.permission.POST_NOTIFICATIONS
                }
            } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                need += Manifest.permission.ACCESS_FINE_LOCATION
            }
            if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_PERMS)
            else startHotspot()
        }
    }

    private fun startHotspot() {
        if (Hub.overLimit()) {
            Toast.makeText(this, "Đã chạm giới hạn dung lượng — hãy bấm Đặt lại số liệu hoặc tăng giới hạn.", Toast.LENGTH_LONG).show()
            return
        }
        saveWifiSettings(restartIfOn = false)
        startForegroundService(Intent(this, HotspotService::class.java))
    }

    private fun saveWifiSettings(restartIfOn: Boolean) {
        val newName = nameInput.text.toString().trim().replace(Regex("[^A-Za-z0-9 _-]"), "").take(22).trim()
        val newPass = passInput.text.toString().trim()
        if (newName.isNotEmpty()) Hub.name = newName
        nameInput.setText(Hub.name)
        if (newPass.length >= 8) {
            Hub.wifiPass = newPass
        } else {
            passInput.setText(Hub.wifiPass)
            Toast.makeText(this, "Mật khẩu Wi-Fi cần ít nhất 8 ký tự.", Toast.LENGTH_SHORT).show()
        }
        Hub.band = when (bandSpinner.selectedItemPosition) {
            1 -> WifiP2pConfig.GROUP_OWNER_BAND_2GHZ
            2 -> WifiP2pConfig.GROUP_OWNER_BAND_5GHZ
            else -> 0
        }
        Hub.save()
        if (restartIfOn && Hub.serviceOn) {
            startService(Intent(this, HotspotService::class.java).setAction(HotspotService.ACTION_RESTART))
        }
        renderLive()
    }

    private fun saveAccessCode() {
        Hub.registry.accessCode = codeInput.text.toString().trim()
        Hub.save()
        renderLive()
        Toast.makeText(this, "Đã cập nhật mã truy cập cho máy mới. Máy đã duyệt không bị ngắt.", Toast.LENGTH_SHORT).show()
    }

    private fun saveLimit() {
        val mb = limitInput.text.toString().trim().toLongOrNull() ?: 0L
        Hub.limitMb = mb.coerceAtLeast(0L)
        limitInput.setText(Hub.limitMb.toString())
        Hub.save()
        renderLive()
        val msg = if (Hub.limitMb > 0) "Sẽ tự tắt khi tổng dùng quá ${fmtBytes(Hub.limitBytes())}." else "Đã tắt giới hạn dung lượng."
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun loadInputs() {
        nameInput.setText(Hub.name)
        passInput.setText(Hub.wifiPass)
        bandSpinner.setSelection(
            when (Hub.band) {
                WifiP2pConfig.GROUP_OWNER_BAND_2GHZ -> 1
                WifiP2pConfig.GROUP_OWNER_BAND_5GHZ -> 2
                else -> 0
            },
        )
        codeInput.setText(Hub.registry.accessCode)
        limitInput.setText(Hub.limitMb.toString())
        whitelistSwitch.isChecked = Hub.registry.whitelistOnly
    }

    private fun renderLive() {
        val now = System.currentTimeMillis()
        val dtSec = if (lastSampleAt > 0L) ((now - lastSampleAt) / 1000.0).coerceAtLeast(0.5) else 0.0
        val devices = Hub.registry.ranked()
        val speeds = if (dtSec > 0.0) {
            devices.associate { d ->
                val prev = prevBytes[d.ip] ?: d.total
                d.ip to ((d.total - prev).coerceAtLeast(0L) / dtSec).toLong()
            }
        } else {
            emptyMap()
        }
        lastSampleAt = now
        prevBytes = devices.associate { it.ip to it.total }

        val active = devices.count { it.active }
        val total = devices.sumOf { it.total }
        val totalSpeed = speeds.values.sum()
        val capText = if (Hub.limitBytes() > 0) " / ${fmtBytes(Hub.limitBytes())}" else ""
        val netText = if (Hub.cellularNetwork != null) "4G/5G: Có" else "4G/5G: Chưa có"

        statusLine.text = Hub.status
        val isErr = Hub.serviceOn && !Hub.running && (Hub.status.contains("tắt") || Hub.status.contains("Vị trí") || Hub.status.contains("Không") || Hub.status.contains("lỗi"))
        statusLine.setTextColor(if (Hub.running) GREEN else if (isErr) RED else if (Hub.serviceOn) INK else MUTED)
        summaryLine.text = "$netText · ${devices.size} máy ($active đang dùng) · ${fmtSpeed(totalSpeed)} · ${fmtBytes(total)}$capText"

        toggleBtn.text = if (Hub.serviceOn) "Dừng phát" else "Bắt đầu phát"
        toggleBtn.background = pill(if (Hub.serviceOn) RED else INK, 8)

        connBox.visibility = if (Hub.running) View.VISIBLE else View.GONE
        if (Hub.running) {
            val ssid = Hub.displaySsid()
            val pass = Hub.displayPass()
            val ip = Hub.displayIp()
            connSsid.text = ssid
            connPass.text = pass
            connProxy.text = "$ip:${Hub.PORT}"
            connPac.text = "http://$ip:${Hub.PORT}/proxy.pac"

            val wifiPayload = "WIFI:T:WPA;S:${escapeQr(ssid)};P:${escapeQr(pass)};;"
            if (wifiPayload != lastQrWifi) {
                lastQrWifi = wifiPayload
                qrWifiImg.setImageBitmap(makeQr(wifiPayload))
            }
            val codeNote = if (Hub.registry.accessCode.isNotEmpty() && Hub.registry.whitelistOnly) {
                " rồi mở http://$ip:${Hub.PORT} nhập mã ${Hub.registry.accessCode}"
            } else {
                ""
            }
            qrHint.text = "Quét QR để vào Wi-Fi, sau đó đặt Proxy $ip:${Hub.PORT}$codeNote"
        }

        deviceList.removeAllViews()
        emptyDevices.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
        devices.forEachIndexed { idx, d -> deviceList.addView(deviceRow(d, isTop = idx == 0 && d.total > 0, speed = speeds[d.ip] ?: 0L)) }
    }

    private fun deviceRow(d: Device, isTop: Boolean, speed: Long): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            val dot = if (d.active) "● " else ""
            val crown = if (isTop) " · Dùng nhiều nhất" else ""
            text = "$dot${d.label}$crown"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isTop) GREEN else INK)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val state = TextView(this).apply {
            text = when (d.access) {
                Access.ALLOWED -> "Đã duyệt"
                Access.BLOCKED -> "Đã chặn"
                Access.NEW -> "Chờ duyệt"
            }
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(
                when (d.access) {
                    Access.ALLOWED -> GREEN
                    Access.BLOCKED -> RED
                    Access.NEW -> MUTED
                },
            )
        }
        top.addView(title)
        top.addView(state)

        val meta = TextView(this).apply {
            val spd = if (speed > 0) " · ${fmtSpeed(speed)}" else ""
            text = "${d.ip}$spd · ↓ ${fmtBytes(d.down.get())} · ↑ ${fmtBytes(d.up.get())} · Tổng ${fmtBytes(d.total)}"
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(MUTED)
            setPadding(0, dp(3), 0, dp(8))
        }

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (d.access != Access.ALLOWED) {
            actions.addView(smallBtn("Duyệt", GREEN) {
                Hub.registry.set(d.ip, Access.ALLOWED); Hub.save(); renderLive()
            })
        }
        if (d.access != Access.BLOCKED) {
            actions.addView(smallBtn("Chặn", RED) {
                Hub.registry.set(d.ip, Access.BLOCKED); Hub.save(); renderLive()
            })
        }
        actions.addView(smallBtn("Xoá", MUTED) {
            Hub.registry.remove(d.ip); Hub.save(); renderLive()
        })

        box.addView(top)
        box.addView(meta)
        box.addView(actions)
        return box
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply { setBackgroundColor(PAPER) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(28))
        }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val top = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars()).top else @Suppress("DEPRECATION") insets.systemWindowInsetTop
            val bottom = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars()).bottom else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            v.setPadding(0, top, 0, bottom)
            insets
        }

        // Header
        root.addView(TextView(this).apply {
            text = "Phát mạng"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(INK)
        })
        statusLine = TextView(this).apply {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(2))
        }
        summaryLine = TextView(this).apply {
            textSize = 13f
            setTextColor(MUTED)
            setPadding(0, 0, 0, dp(12))
        }
        toggleBtn = Button(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            isAllCaps = false
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { toggleHotspot() }
        }
        root.addView(statusLine)
        root.addView(summaryLine)
        root.addView(toggleBtn)

        // Connection info box (shown when service is active)
        connBox = card().apply {
            connSsid = copyRow("Tên Wi-Fi", this)
            connPass = copyRow("Mật khẩu Wi-Fi", this)
            connProxy = copyRow("Proxy thủ công", this)
            connPac = copyRow("Proxy tự động (PAC)", this)

            val qrCol = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(10), 0, dp(2))
            }
            qrWifiImg = ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(156), dp(156))
            }
            qrHint = TextView(this@MainActivity).apply {
                textSize = 12f
                setTextColor(MUTED)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            }
            qrCol.addView(qrWifiImg)
            qrCol.addView(qrHint)
            addView(qrCol)
        }
        root.addView(connBox)

        // Access control, smart password & data cap
        root.addView(sectionTitle("Quyền truy cập & Giới hạn"))
        root.addView(card().apply {
            whitelistSwitch = Switch(this@MainActivity).apply {
                text = "Chỉ cho phép thiết bị trong Whitelist"
                textSize = 14f
                setTextColor(INK)
                setOnCheckedChangeListener { _, checked ->
                    Hub.registry.whitelistOnly = checked
                    Hub.save()
                    renderLive()
                }
            }
            addView(whitelistSwitch)

            addView(label("Mã truy cập (đổi mã không ngắt máy đã duyệt)"))
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            codeInput = input(InputType.TYPE_CLASS_NUMBER).apply {
                hint = "Để trống nếu chỉ duyệt tay"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(codeInput)
            row.addView(smallBtn("Đổi mã", INK) { saveAccessCode() })
            addView(row)

            addView(label("Tự ngắt khi tổng dùng quá (MB, 0 = tắt; 3072 = 3 GB)"))
            val limRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            limitInput = input(InputType.TYPE_CLASS_NUMBER).apply {
                hint = "3072"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            limRow.addView(limitInput)
            limRow.addView(smallBtn("Lưu", INK) { saveLimit() })
            addView(limRow)
        })

        // Wi-Fi settings
        root.addView(sectionTitle("Cấu hình Wi-Fi Direct"))
        root.addView(card().apply {
            addView(label("Tên mạng (sau tiền tố DIRECT-xx-)"))
            nameInput = input(InputType.TYPE_CLASS_TEXT)
            addView(nameInput)

            addView(label("Mật khẩu Wi-Fi (tối thiểu 8 ký tự)"))
            passInput = input(InputType.TYPE_CLASS_TEXT)
            addView(passInput)

            addView(label("Băng tần"))
            bandSpinner = Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    listOf("Tự động (khuyên dùng)", "2.4 GHz (xa hơn)", "5 GHz (nhanh hơn)"),
                )
            }
            addView(bandSpinner)

            addView(Button(this@MainActivity).apply {
                text = "Lưu & áp dụng Wi-Fi"
                isAllCaps = false
                setTextColor(Color.WHITE)
                background = pill(INK, 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
                setOnClickListener { saveWifiSettings(restartIfOn = true) }
            })
        })

        // Devices & ranking
        val devHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18), 0, dp(8))
        }
        devHead.addView(TextView(this).apply {
            text = "Thiết bị & Lưu lượng"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(INK)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        devHead.addView(smallBtn("Đặt lại số liệu", MUTED) {
            Hub.registry.resetStats(); Hub.save(); renderLive()
        })
        root.addView(devHead)

        emptyDevices = TextView(this).apply {
            text = "Chưa có thiết bị nào kết nối qua proxy."
            textSize = 14f
            setTextColor(MUTED)
            setPadding(0, dp(6), 0, dp(6))
        }
        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(emptyDevices)
        root.addView(deviceList)

        scroll.addView(root)
        return scroll
    }

    private fun copyRow(title: String, parent: LinearLayout): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
        }
        val left = TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val value = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(INK)
            setOnClickListener {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText(title, text))
                Toast.makeText(this@MainActivity, "Đã chép $title", Toast.LENGTH_SHORT).show()
            }
        }
        row.addView(left)
        row.addView(value)
        parent.addView(row)
        return value
    }

    private fun sectionTitle(title: String) = TextView(this).apply {
        text = title
        textSize = 16f
        setTypeface(null, Typeface.BOLD)
        setTextColor(INK)
        setPadding(0, dp(18), 0, dp(8))
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(MUTED)
        setPadding(0, dp(8), 0, dp(3))
    }

    private fun input(type: Int) = EditText(this).apply {
        inputType = type
        textSize = 14f
        setTextColor(INK)
        background = pill(PAPER, 6, HAIRLINE)
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg()
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) }
    }

    private fun smallBtn(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        isSingleLine = true
        textSize = 12f
        setTextColor(color)
        minHeight = 0
        minWidth = 0
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = pill(PAPER, 6, HAIRLINE)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun cardBg() = pill(Color.WHITE, 10, HAIRLINE)

    private fun pill(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun makeQr(content: String): Bitmap {
        val size = dp(132).coerceAtLeast(240)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val offset = y * size
            for (x in 0 until size) {
                pixels[offset + x] = if (matrix[x, y]) INK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun escapeQr(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_PERMS = 10
        private val PAPER = Color.parseColor("#F6F5F1")
        private val INK = Color.parseColor("#161616")
        private val MUTED = Color.parseColor("#6E6B64")
        private val HAIRLINE = Color.parseColor("#E2DFD8")
        private val GREEN = Color.parseColor("#1E6B45")
        private val RED = Color.parseColor("#B42318")
    }
}
