package com.example.repitest

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * App test BLE cho đồng hồ Repi:
 *  1. Quét thiết bị BLE (lọc theo tên, ví dụ "repi")
 *  2. Kết nối GATT, liệt kê toàn bộ service / characteristic
 *  3. Đọc, ghi (hex), bật/tắt notify trên characteristic bất kỳ
 *  4. Nút nhanh: đọc pin (0x2A19), nhịp tim (0x2A37)
 *  5. Log có thời gian, sao chép được để gửi đi phân tích giao thức
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class MainActivity : Activity() {

    private class Found(val device: BluetoothDevice, var name: String, var rssi: Int)

    private val ui = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, Found>()
    private val shown = ArrayList<Found>()
    private val chars = ArrayList<BluetoothGattCharacteristic>()

    private var gatt: BluetoothGatt? = null
    private var scanning = false

    private lateinit var etFilter: EditText
    private lateinit var lvDevices: ListView
    private lateinit var tvStatus: TextView
    private lateinit var spChars: Spinner
    private lateinit var etHex: EditText
    private lateinit var cbNoResp: CheckBox
    private lateinit var tvLog: TextView
    private lateinit var svLog: ScrollView
    private lateinit var devAdapter: ArrayAdapter<String>
    private lateinit var charAdapter: ArrayAdapter<String>

    private val stopScanRunnable = Runnable { stopScan() }

    // ------------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        val bt = adapter()
        if (bt == null) {
            log("Thiết bị này không có Bluetooth.")
        } else if (!bt.isEnabled) {
            log("Bluetooth đang tắt – hãy bật Bluetooth rồi bấm Quét.")
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach {
            addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        // Hàng 1: Quét / Dừng / Ngắt
        root.addView(
            row(
                btn("Quét") { startScan() },
                btn("Dừng") { stopScan() },
                btn("Ngắt kết nối") { disconnect(); setStatus("Đã ngắt kết nối") }
            )
        )

        // Bộ lọc tên
        etFilter = EditText(this).apply {
            hint = "Lọc theo tên/MAC (vd: repi) – để trống = hiện tất cả"
            textSize = 13f
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refreshList()
            })
        }
        root.addView(etFilter)

        // Danh sách thiết bị
        devAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        lvDevices = ListView(this).apply {
            adapter = devAdapter
            setBackgroundColor(0x11000000)
            onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
                shown.getOrNull(pos)?.let { connect(it) }
            }
        }
        root.addView(lvDevices, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        tvStatus = TextView(this).apply {
            text = "Chưa kết nối. Bấm Quét, rồi chạm vào đồng hồ trong danh sách."
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(6))
        }
        root.addView(tvStatus)

        // Chọn characteristic
        charAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ArrayList<String>())
        spChars = Spinner(this).apply { adapter = charAdapter }
        root.addView(spChars)

        root.addView(
            row(
                btn("Đọc") { selectedChar()?.let { doRead(it) } },
                btn("Bật Notify") { selectedChar()?.let { setNotify(it, true) } },
                btn("Tắt Notify") { selectedChar()?.let { setNotify(it, false) } }
            )
        )

        // Ghi hex
        etHex = EditText(this).apply {
            hint = "Hex để ghi, vd: 01 02 FF"
            textSize = 13f
            setSingleLine()
        }
        cbNoResp = CheckBox(this).apply { text = "No response"; textSize = 11f }
        val writeBtn = btn("Ghi") {
            val c = selectedChar() ?: return@btn
            val bytes = parseHex(etHex.text.toString())
            if (bytes == null) log("Hex không hợp lệ (cần số ký tự chẵn, 0-9 A-F).") else doWrite(c, bytes, cbNoResp.isChecked)
        }
        val writeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        writeRow.addView(etHex, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        writeRow.addView(cbNoResp)
        writeRow.addView(writeBtn)
        root.addView(writeRow)

        // Nút nhanh (dịch vụ chuẩn Bluetooth SIG)
        root.addView(
            row(
                btn("Đọc pin 0x2A19") { quickRead(std(0x2A19)) },
                btn("Nhịp tim 0x2A37") { quickNotify(std(0x2A37)) },
                btn("Tên 0x2A00") { quickRead(std(0x2A00)) }
            )
        )

        // Log
        tvLog = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        svLog = ScrollView(this).apply {
            setBackgroundColor(0x11000000)
            addView(tvLog)
        }
        root.addView(svLog, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.3f))

        root.addView(
            row(
                btn("Xoá log") { tvLog.text = "" },
                btn("Sao chép log") {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("ble-log", tvLog.text))
                    Toast.makeText(this, "Đã sao chép log", Toast.LENGTH_SHORT).show()
                }
            )
        )

        setContentView(root)
    }

    private fun setStatus(s: String) = ui.post { tvStatus.text = s }

    private fun log(s: String) {
        val line = "[${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())}] $s\n"
        val append = Runnable {
            tvLog.append(line)
            svLog.post { svLog.fullScroll(View.FOCUS_DOWN) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) append.run() else ui.post(append)
    }

    // ------------------------------------------------------------ Quyền + quét

    private fun adapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPermissions() =
        requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            startScan()
        } else {
            log("Chưa được cấp quyền Bluetooth/Vị trí – không thể quét.")
        }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val addr = r.device.address
            val name = r.scanRecord?.deviceName ?: r.device.name ?: ""
            val f = found.getOrPut(addr) { Found(r.device, name, r.rssi) }
            f.rssi = r.rssi
            if (name.isNotEmpty()) f.name = name
            refreshList()
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            log("Quét thất bại, mã lỗi $errorCode")
        }
    }

    private fun startScan() {
        if (!hasPermissions()) {
            requestPermissions(requiredPermissions(), 1)
            return
        }
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            log("Bluetooth đang tắt – hãy bật rồi quét lại.")
            return
        }
        if (Build.VERSION.SDK_INT < 31 && !isLocationOn()) {
            log("Android ≤ 11 cần bật Vị trí (Location) trong cài đặt thì mới quét được BLE.")
        }
        if (scanning) stopScan()
        found.clear()
        refreshList()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        bt.bluetoothLeScanner?.startScan(null, settings, scanCb)
        scanning = true
        setStatus("Đang quét… (tự dừng sau 20 giây)")
        log("Bắt đầu quét BLE")
        ui.postDelayed(stopScanRunnable, 20_000)
    }

    private fun isLocationOn(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        return lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
    }

    private fun stopScan() {
        ui.removeCallbacks(stopScanRunnable)
        if (!scanning) return
        scanning = false
        try {
            adapter()?.bluetoothLeScanner?.stopScan(scanCb)
        } catch (e: Exception) {
            log("Lỗi dừng quét: ${e.message}")
        }
        setStatus("Đã dừng quét – tìm thấy ${found.size} thiết bị")
        log("Dừng quét, ${found.size} thiết bị")
    }

    private fun refreshList() {
        val q = etFilter.text.toString().trim().lowercase(Locale.ROOT)
        shown.clear()
        shown.addAll(
            found.values
                .filter { q.isEmpty() || it.name.lowercase(Locale.ROOT).contains(q) || it.device.address.lowercase(Locale.ROOT).contains(q) }
                .sortedByDescending { it.rssi }
        )
        devAdapter.clear()
        devAdapter.addAll(shown.map { "${it.name.ifEmpty { "(không tên)" }}\n${it.device.address}    ${it.rssi} dBm" })
    }

    // ---------------------------------------------------------------- Kết nối

    private fun connect(f: Found) {
        stopScan()
        disconnect()
        log("Kết nối tới ${f.name.ifEmpty { "(không tên)" }} ${f.device.address}…")
        setStatus("Đang kết nối ${f.device.address}…")
        gatt = f.device.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    private fun disconnect() {
        gatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {
            }
        }
        gatt = null
        chars.clear()
        charAdapter.clear()
    }

    private val gattCb = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("Trạng thái kết nối: status=$status newState=$newState")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    setStatus("Đã kết nối – đang dò dịch vụ…")
                    g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    setStatus("Mất kết nối (status=$status)")
                    g.close()
                    ui.post { if (gatt === g) gatt = null }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val list = ArrayList<BluetoothGattCharacteristic>()
            val sb = StringBuilder()
            g.services.forEach { s ->
                sb.append("SERVICE ${s.uuid}\n")
                s.characteristics.forEach { c ->
                    list.add(c)
                    sb.append("   CHAR ${c.uuid} [${props(c.properties)}]\n")
                }
            }
            ui.post {
                chars.clear()
                chars.addAll(list)
                charAdapter.clear()
                charAdapter.addAll(list.map { "${shortUuid(it.service.uuid)} / ${shortUuid(it.uuid)} [${props(it.properties)}]" })
                setStatus("Sẵn sàng: ${g.device.address} – ${g.services.size} service, ${list.size} characteristic")
                log("Dò dịch vụ xong (status=$status)\n$sb")
            }
        }

        // Android 13+
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            onReadResult(c, value, status)
        }

        // Android 12 trở xuống
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) onReadResult(c, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onNotify(c, value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) onNotify(c, c.value ?: ByteArray(0))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            log("WRITE ${shortUuid(c.uuid)} xong, status=$status ${if (status == 0) "(OK)" else "(LỖI)"}")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            log("Bật/tắt notify ${shortUuid(d.characteristic.uuid)}: status=$status ${if (status == 0) "(OK)" else "(LỖI)"}")
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            log("MTU = $mtu (status=$status)")
        }
    }

    private fun onReadResult(c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            log("READ ${shortUuid(c.uuid)} lỗi, status=$status")
            return
        }
        var extra = ""
        if (c.uuid == std(0x2A19) && value.isNotEmpty()) extra = "  → Pin: ${value[0].toInt() and 0xFF}%"
        if (c.uuid == std(0x2A00)) extra = "  → \"${String(value, Charsets.UTF_8)}\""
        log("READ ${shortUuid(c.uuid)} = ${hex(value)}  |${ascii(value)}|$extra")
    }

    private fun onNotify(c: BluetoothGattCharacteristic, value: ByteArray) {
        var extra = ""
        if (c.uuid == std(0x2A37) && value.size >= 2) {
            val is16 = (value[0].toInt() and 0x01) != 0
            val bpm = if (is16 && value.size >= 3)
                (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
            else value[1].toInt() and 0xFF
            extra = "  → Nhịp tim: $bpm bpm"
        }
        log("NOTIFY ${shortUuid(c.uuid)} = ${hex(value)}  |${ascii(value)}|$extra")
    }

    // ------------------------------------------------------------ Thao tác GATT

    private fun selectedChar(): BluetoothGattCharacteristic? {
        val c = chars.getOrNull(spChars.selectedItemPosition)
        if (c == null) log("Chưa có characteristic – hãy kết nối đồng hồ trước.")
        return c
    }

    private fun doRead(c: BluetoothGattCharacteristic) {
        val g = gatt
        if (g == null) {
            log("Chưa kết nối.")
            return
        }
        val ok = g.readCharacteristic(c)
        log("Đọc ${shortUuid(c.uuid)} → ${if (ok) "đã gửi yêu cầu" else "THẤT BẠI (characteristic không cho đọc / đang bận)"}")
    }

    private fun doWrite(c: BluetoothGattCharacteristic, bytes: ByteArray, noResp: Boolean) {
        val g = gatt
        if (g == null) {
            log("Chưa kết nối.")
            return
        }
        val type = if (noResp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, bytes, type) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = type
            c.value = bytes
            g.writeCharacteristic(c)
        }
        log("Ghi ${shortUuid(c.uuid)} ← ${hex(bytes)} → ${if (ok) "đã gửi" else "THẤT BẠI"}")
    }

    private fun setNotify(c: BluetoothGattCharacteristic, enable: Boolean) {
        val g = gatt
        if (g == null) {
            log("Chưa kết nối.")
            return
        }
        g.setCharacteristicNotification(c, enable)
        val cccd = c.getDescriptor(CCCD)
        if (cccd == null) {
            log("Characteristic ${shortUuid(c.uuid)} không có descriptor CCCD (không hỗ trợ notify).")
            return
        }
        val value = when {
            !enable -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
        } else {
            cccd.value = value
            g.writeDescriptor(cccd)
        }
        log("${if (enable) "Bật" else "Tắt"} notify ${shortUuid(c.uuid)} → ${if (ok) "đã gửi" else "THẤT BẠI"}")
    }

    private fun quickRead(uuid: UUID) {
        val c = chars.firstOrNull { it.uuid == uuid }
        if (c == null) log("Đồng hồ không có characteristic ${shortUuid(uuid)}.") else doRead(c)
    }

    private fun quickNotify(uuid: UUID) {
        val c = chars.firstOrNull { it.uuid == uuid }
        if (c == null) log("Đồng hồ không có characteristic ${shortUuid(uuid)}.") else setNotify(c, true)
    }

    // ---------------------------------------------------------------- Tiện ích

    private fun std(short: Int): UUID = UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", short))

    private fun shortUuid(u: UUID): String {
        val s = u.toString().lowercase(Locale.ROOT)
        return if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) "0x" + s.substring(4, 8).uppercase(Locale.ROOT) else s
    }

    private fun props(p: Int): String {
        val l = ArrayList<String>()
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) l.add("R")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) l.add("W")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) l.add("WNR")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) l.add("N")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) l.add("I")
        return l.joinToString(",")
    }

    private fun hex(b: ByteArray) = if (b.isEmpty()) "(rỗng)" else b.joinToString(" ") { "%02X".format(it) }

    private fun ascii(b: ByteArray) = b.map { if (it in 32..126) it.toInt().toChar() else '.' }.joinToString("")

    private fun parseHex(s: String): ByteArray? {
        val t = s.replace("0x", "", ignoreCase = true).replace(Regex("[^0-9A-Fa-f]"), "")
        if (t.isEmpty() || t.length % 2 != 0) return null
        return ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScan()
        disconnect()
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
