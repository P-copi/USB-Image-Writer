package com.pcopi.usbimager

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

class SmbNasActivity : Activity() {
    private lateinit var host: EditText
    private lateinit var user: EditText
    private lateinit var password: EditText
    private lateinit var status: TextView
    private lateinit var destination: TextView
    private lateinit var source: TextView
    private lateinit var progress: TextView
    private lateinit var report: TextView
    private var context: CIFSContext? = null
    private var rootUrl = ""
    private var folder = ""
    private var remote: String? = null
    private var local: Uri? = null
    private var usbSelected: android.hardware.usb.UsbDevice? = null
    private var busy = false
    private val stop = AtomicBoolean(false)
    private val usb by lazy { getSystemService(USB_SERVICE) as UsbManager }
    private val prefs by lazy { getSharedPreferences("smb_nas", MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val scroll = ScrollView(this)
        ToolkitUi.applySafeInsets(scroll, this)
        val layout = ToolkitUi.column(this)
        scroll.addView(layout)
        fun label(s: String) = TextView(this).apply { text = s; layout.addView(this) }
        fun field(h: String, v: String = "") = EditText(this).apply {
            hint = h; setText(v); setSingleLine(true); layout.addView(this)
        }
        fun button(s: String, action: () -> Unit) {
            layout.addView(Button(this).apply { text = s; setOnClickListener { action() } })
        }
        layout.addView(ToolkitUi.text(this, "SMB NAS Explorer", 24f, ToolkitUi.INK, true))
        label("1. เชื่อมต่อ NAS • SMB2/3")
        host = field("NAS IP", prefs.getString("host", "") ?: "")
        user = field("Username", prefs.getString("user", "") ?: "")
        password = field("Password").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        status = label("ยังไม่ได้เชื่อมต่อ")
        button("เชื่อมต่อ NAS") { connect() }
        label("2. เลือกปลายทางบน NAS")
        destination = label("ยังไม่ได้เลือก")
        button("เปิดโฟลเดอร์ / เลือก IMG") { if (context != null) browse(folder.ifEmpty { rootUrl }) else status.text = "เชื่อมต่อ NAS ก่อน" }
        label("3. เลือกต้นทาง")
        source = label("ยังไม่ได้เลือก")
        button("เลือก IMG ในโทรศัพท์") {
            if (!busy) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE)
            }, 59)
        }
        button("เลือก Flash Drive (Full Raw)") { selectUsb() }
        button("ตรวจสอบ SHA-256") { verify() }
        button("สร้าง Full Raw IMG ใหม่บน NAS") { backupDialog() }
        button("ยกเลิกงาน") { stop.set(true) }
        progress = label("")
        report = label("").apply { setTextIsSelectable(true) }
        button("คัดลอกรายงาน") {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("SMB report", report.text))
        }
        button("SSH ขั้นสูง / ระบบเดิม") {
            if (!busy) startActivity(Intent(this, NetworkVerifyActivity::class.java))
        }
        setContentView(scroll)
    }

    private fun task(work: () -> Unit) {
        if (busy) return
        busy = true; stop.set(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Thread {
            try { work() }
            catch (e: Exception) { show("INCOMPLETE / NOT PASS: " + (e.message ?: e.javaClass.simpleName)) }
            finally { runOnUiThread { busy = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
        }.start()
    }
    private fun show(s: String) = runOnUiThread { if (!isDestroyed) report.text = s }
    private fun check() { require(!stop.get()) { "Cancelled" } }
    private fun connect() {
        if (busy) return
        val h = host.text.toString().trim()
        val u = user.text.toString().trim()
        val pw = password.text.toString()
        if (!h.matches(Regex("[A-Za-z0-9.-]+")) || u.isEmpty() || pw.isEmpty()) {
            status.text = "กรอก IP, Username และ Password"; return
        }
        context = null; remote = null; folder = ""; destination.text = "ยังไม่ได้เลือก"
        status.text = "กำลังเชื่อมต่อ..."
        task {
            val props = Properties().apply {
                setProperty("jcifs.smb.client.minVersion", "SMB202")
                setProperty("jcifs.smb.client.maxVersion", "SMB311")
                setProperty("jcifs.smb.client.signingEnforced", "true")
                setProperty("jcifs.smb.client.responseTimeout", "30000")
                setProperty("jcifs.smb.client.connTimeout", "15000")
            }
            val ctx = BaseContext(PropertyConfiguration(props)).withCredentials(NtlmPasswordAuthenticator("", u, pw))
            val url = "smb://$h/"
            try {
                val entries = SmbFile(url, ctx).use { it.listFiles().map { f -> f.use { x -> x.name to x.path } } }
                check()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    context = ctx; rootUrl = url; folder = url
                    prefs.edit().putString("host", h).putString("user", u).apply()
                    password.text.clear()
                    status.text = "เชื่อมต่อสำเร็จ: $h"
                    display(url, entries.map { Entry(it.first, it.second, true, 0L) })
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "เชื่อมต่อไม่สำเร็จ" }
                throw e
            }
        }
    }
    private data class Entry(val name: String, val url: String, val dir: Boolean, val size: Long)
    private fun browse(url: String) {
        val ctx = context ?: return
        task {
            val items = SmbFile(url, ctx).use { f ->
                f.listFiles().mapNotNull { child -> child.use {
                    val d = it.isDirectory
                    if (d || it.name.endsWith(".img", true)) Entry(it.name, it.path, d, if (d) 0L else it.length()) else null
                } }
            }
            check()
            runOnUiThread { if (!isDestroyed) display(url, items) }
        }
    }
    private fun display(url: String, items: List<Entry>) {
        val sorted = items.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
        val labels = listOf("↰ กลับ", "✓ เลือกโฟลเดอร์นี้") + sorted.map {
            if (it.dir) "📁 " + it.name else "📄 " + it.name + " (" + it.size + " bytes)"
        }
        AlertDialog.Builder(this).setTitle(url).setItems(labels.toTypedArray()) { _, i ->
            when (i) {
                0 -> browse(if (url == rootUrl) rootUrl else url.trimEnd('/').substringBeforeLast('/') + "/")
                1 -> { folder = url; remote = null; destination.text = url }
                else -> {
                    val item = sorted[i - 2]
                    if (item.dir) browse(item.url)
                    else { folder = url; remote = item.url; destination.text = item.url + "\n" + item.size + " bytes" }
                }
            }
        }.setNegativeButton("ปิด", null).show()
    }
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 59 || result != RESULT_OK) return
        local = data?.data ?: return
        usbSelected = null
        source.text = contentResolver.query(local!!, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: local.toString()
    }
    private fun selectUsb() {
        if (busy) return
        val devices = usb.deviceList.values.filter { UsbRawDevice.isSupportedMassStorage(it) }
        if (devices.size != 1) { show("เสียบ Flash Drive เพียงตัวเดียว"); return }
        val d = devices.single()
        if (!usb.hasPermission(d)) {
            usb.requestPermission(d, PendingIntent.getBroadcast(this, 59, Intent("com.pcopi.usbimager.SMB_USB").setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
            show("อนุญาต USB แล้วกดเลือกอีกครั้ง"); return
        }
        usbSelected = d; local = null
        source.text = "USB Full Raw: " + (d.productName ?: d.deviceName)
    }
    private fun hex(md: MessageDigest) = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun tick(stage: String, count: Long, total: Long) = runOnUiThread {
        if (!isDestroyed) progress.text = "$stage: $count / $total bytes" + if (total > 0) " (" + (count.toDouble()*100/total).toInt() + "%)" else ""
    }
    private fun hashStream(stream: java.io.InputStream, total: Long, stage: String): Pair<Long,String> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024*1024)
        var count = 0L; var last = 0L
        while (true) {
            check(); val n = stream.read(buf); if (n < 0) break
            md.update(buf, 0, n); count += n
            if (count-last >= 8L*1024*1024) { tick(stage,count,total); last=count }
        }
        return count to hex(md)
    }
    private fun hashUsb(d: android.hardware.usb.UsbDevice, expected: Long?, output: java.io.OutputStream? = null): Pair<Long,String> {
        require(!UsbOperationService.snapshot.running && !UsbBackupService.snapshot.running) { "USB busy" }
        require(usb.deviceList.values.any { it.deviceId == d.deviceId && it.deviceName == d.deviceName }) { "USB detached" }
        UsbRawDevice.open(usb,d).use { raw ->
            raw.init()
            val size = raw.capacityBytes; val block = raw.blockSize
            require(block in 1..1048576 && size > 0 && size % block == 0L)
            require(expected == null || expected == size) { "Not matching Full Raw size" }
            val buf = ByteArray((262144/block).coerceAtLeast(1)*block)
            val md = MessageDigest.getInstance("SHA-256")
            var pos = 0L; var last = 0L
            while (pos < size) {
                check()
                val n = minOf(buf.size.toLong(),size-pos).toInt()
                raw.blockDevice.read(pos/block,java.nio.ByteBuffer.wrap(buf,0,n))
                md.update(buf,0,n); output?.write(buf,0,n); pos += n
                if (pos-last >= 8L*1024*1024) { tick("USB",pos,size); last=pos }
            }
            return size to hex(md)
        }
    }
    private fun verify() {
        val ctx = context ?: return show("เชื่อมต่อ NAS ก่อน")
        val path = remote ?: return show("เลือก IMG ปลายทางก่อน")
        val uri = local; val device = usbSelected
        if (uri == null && device == null) return show("เลือกต้นทางก่อน")
        task {
            SmbFile(path,ctx).use { f ->
                val size = f.length(); val modified = f.lastModified()
                val a = if (device != null) hashUsb(device,size) else
                    contentResolver.openInputStream(uri!!)?.use { hashStream(it,size,"ต้นทาง") } ?: error("Cannot read source")
                require(a.first == size) { "Size mismatch" }
                val b = f.inputStream.use { hashStream(it,size,"NAS") }
                check()
                require(f.length() == size && f.lastModified() == modified) { "NAS file changed" }
                show((if (a == b) "PASS" else "FAIL") + "\nBytes: $size\nSource: " + a.second + "\nNAS: " + b.second)
            }
        }
    }
    private fun backupDialog() {
        if (busy) return
        val ctx = context ?: return show("เชื่อมต่อ NAS ก่อน")
        val d = usbSelected ?: return show("เลือก Flash Drive ก่อน")
        val dir = folder
        if (dir == rootUrl || dir.isEmpty()) return show("เลือกโฟลเดอร์แชร์ก่อน")
        val input = EditText(this).apply { setSingleLine(true); hint = "backup.img" }
        AlertDialog.Builder(this).setTitle("สร้าง Full Raw IMG ใหม่ (ไม่เขียนทับ)")
            .setView(input).setNegativeButton("ยกเลิก",null)
            .setPositiveButton("สร้าง") { _, _ ->
                val name = input.text.toString().trim()
                if (!name.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*[.]img",RegexOption.IGNORE_CASE))) {
                    show("ใช้ชื่อไฟล์ภาษาอังกฤษ ตัวเลข และ .img"); return@setPositiveButton
                }
                task {
                    SmbFile(dir.trimEnd('/') + "/" + name,ctx).use { final ->
                        require(!final.exists()) { "Destination exists; no overwrite" }
                        SmbFile(dir.trimEnd('/') + "/usb-" + java.util.UUID.randomUUID() + ".partial",ctx).use { temp ->
                            temp.createNewFile()
                            show("กำลังสร้างไฟล์ชั่วคราว: " + temp.path)
                            val a = temp.outputStream.use { hashUsb(d,null,it) }
                            val b = temp.inputStream.use { hashStream(it,a.first,"Verify NAS") }
                            check(); require(a == b && temp.length() == a.first) { "Verify failed; partial retained" }
                            require(!final.exists()) { "Destination exists; partial retained" }
                            temp.renameTo(final,false)
                            require(final.exists() && final.length() == a.first) { "Publish failed" }
                            show("PASS FULL RAW\n" + final.path + "\nBytes: " + a.first + "\nSHA-256: " + a.second)
                        }
                    }
                }
            }.show()
    }
    override fun onDestroy() { stop.set(true); super.onDestroy() }
}
