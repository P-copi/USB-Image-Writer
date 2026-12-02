package com.pcopi.usbimager

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import com.jcraft.jsch.JSch
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelExec
import java.security.MessageDigest
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

class NetworkVerifyActivity : Activity() {
    private var sources = listOf<Uri>()
    private lateinit var selected: TextView
    private lateinit var report: TextView
    private lateinit var start: Button
    private lateinit var pick: Button
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var user: EditText
    private lateinit var password: EditText
    private lateinit var key: EditText
    private lateinit var directory: EditText
    private val cancelled = AtomicBoolean(false)
    @Volatile private var session: com.jcraft.jsch.Session? = null
    private var running = false
    private lateinit var rawName: EditText
    private var rawMode = 0
    private lateinit var destinationLabel: TextView
    private lateinit var connectionLabel: TextView
    private var chosenFile: String? = null
    private val prefs by lazy { getSharedPreferences("nas_explorer", MODE_PRIVATE) }
    private val usbManager by lazy { getSystemService(USB_SERVICE) as android.hardware.usb.UsbManager }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val scroll = ScrollView(this)
        ToolkitUi.applySafeInsets(scroll, this)
        val root = ToolkitUi.column(this)
        scroll.addView(root)
        root.addView(ToolkitUi.text(this, "ตรวจสอบ Image บน NAS", 24f, ToolkitUi.INK, true))
        root.addView(ToolkitUi.text(this, "เลือก IMG ต้นฉบับทั้งหมดและโฟลเดอร์ NAS เดียวกัน (ไม่รวมโฟลเดอร์ย่อย) • อ่านอย่างเดียว • ไม่ดาวน์โหลด IMG กลับ", 14f, ToolkitUi.SUB))
        fun field(hint: String, value: String = "") = EditText(this).apply {
            this.hint = hint
            setText(value)
            setSingleLine(true)
            root.addView(this)
        }
        host = field("NAS IP / hostname", prefs.getString("host", "") ?: "")
        port = field("SSH port", prefs.getString("port", "22") ?: "22").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        user = field("SSH username", prefs.getString("user", "") ?: "")
        password = field("SSH password").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        key = field("Trusted SSH host key (known_hosts line)", prefs.getString("key", "") ?: "")
        connectionLabel = TextView(this).apply { text = "1. เชื่อมต่อ NAS" }
        root.addView(connectionLabel)
        root.addView(Button(this).apply {
            text = "เชื่อมต่อ NAS / เปิดโฟลเดอร์"
            setOnClickListener { browse(directory.text.toString()) }
        })
        root.addView(ToolkitUi.text(this, "2. เลือกปลายทางบน NAS", 18f, ToolkitUi.INK, true))
        directory = field("NAS folder", prefs.getString("directory", "/") ?: "/").apply { isFocusable = false }
        destinationLabel = TextView(this).apply { text = "ยังไม่ได้เลือกไฟล์ปลายทาง" }
        root.addView(destinationLabel)
        root.addView(ToolkitUi.text(this, "3. เลือกต้นทาง", 18f, ToolkitUi.INK, true))
        pick = Button(this).apply {
            text = "เลือกไฟล์ IMG หลายไฟล์"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "*/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }, 56)
            }
        }
        root.addView(pick)
        selected = TextView(this)
        root.addView(selected)
        start = Button(this).apply { text = "START VERIFY"; setOnClickListener { verify() } }
        root.addView(start)
        rawName = field("ชื่อ Full Raw IMG บน NAS (เช่น arc.img)")
        root.addView(Button(this).apply {
            text = "USB → NAS: ตรวจ Full Raw IMG เดิม"
            setOnClickListener { beginRaw(1) }
        })
        root.addView(Button(this).apply {
            text = "USB → NAS: สร้าง Full Raw IMG + Verify"
            setOnClickListener { beginRaw(2) }
        })
        root.addView(Button(this).apply {
            text = "ยกเลิก"
            setOnClickListener { cancelled.set(true); Thread { session?.disconnect() }.start() }
        })
        report = TextView(this).apply { setTextIsSelectable(true) }
        root.addView(report)
        root.addView(Button(this).apply {
            text = "คัดลอกรายงาน"
            setOnClickListener {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Verification report", report.text))
            }
        })
        setContentView(scroll)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 56 || result != RESULT_OK || data == null) return
        val clip = data.clipData
        sources = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri }
                  else listOfNotNull(data.data)
        sources = sources.distinct()
        selected.text = sources.joinToString("\n") { uri -> runCatching { name(uri) }.getOrDefault(uri.toString()) }
    }

    private fun browse(requested: String) {
        if (running) return
        val h = host.text.toString().trim()
        val p = port.text.toString().toIntOrNull()
        val u = user.text.toString().trim()
        val pw = password.text.toString()
        val trusted = key.text.toString().trim()
        val path = requested.ifBlank { "/" }
        if (h.isEmpty() || p == null || p !in 1..65535 || u.isEmpty() || trusted.isEmpty()) {
            connectionLabel.text = "กรอกข้อมูล NAS และ Host Key ที่เชื่อถือได้ก่อน"
            return
        }
        if (!path.startsWith("/") || path.any { it.code < 32 || it in "*?[]\\" }) {
            connectionLabel.text = "Invalid folder"
            return
        }
        running = true
        cancelled.set(false)
        connectionLabel.text = "กำลังเชื่อมต่อ..."
        Thread {
            try {
                val jsch = JSch()
                jsch.setKnownHosts(ByteArrayInputStream((trusted + "\n").toByteArray(Charsets.UTF_8)))
                val ssh = jsch.getSession(u, h, p)
                session = ssh
                ssh.setConfig("StrictHostKeyChecking", "yes")
                ssh.setPassword(pw)
                ssh.connect(15000)
                val sftp = ssh.openChannel("sftp") as ChannelSftp
                sftp.connect(15000)
                val entries = sftp.ls(path).filter {
                    it.filename != "." && it.filename != ".." && !it.attrs.isLink &&
                    it.filename.none { c -> c.code < 32 || c in "*?[]\\" } &&
                    (it.attrs.isDir || it.filename.endsWith(".img", true))
                }.sortedWith(compareBy({ !it.attrs.isDir }, { it.filename.lowercase() }))
                sftp.disconnect()
                checkCancel()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    connectionLabel.text = "เชื่อมต่อสำเร็จ: $h"
                    prefs.edit().putString("host", h).putString("port", p.toString())
                        .putString("user", u).putString("key", trusted).apply()
                    val labels = listOf("↰ โฟลเดอร์ก่อนหน้า", "✓ เลือกโฟลเดอร์นี้") + entries.map {
                        if (it.attrs.isDir) "📁 " + it.filename else "📄 " + it.filename + " (" + it.attrs.size + " bytes)"
                    }
                    android.app.AlertDialog.Builder(this)
                        .setTitle(path)
                        .setItems(labels.toTypedArray()) { _, index ->
                            when (index) {
                                0 -> browse(path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" })
                                1 -> {
                                    directory.setText(path)
                                    chosenFile = null
                                    rawName.setText("")
                                    destinationLabel.text = "โฟลเดอร์: $path"
                                    prefs.edit().putString("directory", path).apply()
                                }
                                else -> {
                                    val item = entries[index - 2]
                                    if (item.attrs.isDir) browse(path.trimEnd('/') + "/" + item.filename)
                                    else {
                                        directory.setText(path)
                                        chosenFile = item.filename
                                        rawName.setText(item.filename)
                                        destinationLabel.text = path.trimEnd('/') + "/" + item.filename + "\n" + item.attrs.size + " bytes"
                                        prefs.edit().putString("directory", path).apply()
                                    }
                                }
                            }
                        }.setNegativeButton("ยกเลิก", null).show()
                }
            } catch (e: Exception) {
                runOnUiThread { if (!isDestroyed) connectionLabel.text = "เชื่อมต่อไม่สำเร็จ: " + e.message }
            } finally {
                session?.disconnect()
                session = null
                runOnUiThread { running = false }
            }
        }.start()
    }

    private fun name(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: error("Cannot read source name")

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    private fun checkCancel() { if (cancelled.get()) error("Cancelled") }
    private fun append(s: String) = runOnUiThread { if (!isDestroyed) report.append(s + "\n") }

    private fun beginRaw(mode: Int) {
        if (running) return
        if (mode == 1 && chosenFile == null) { report.text = "เลือก IMG ปลายทางจาก NAS ก่อน"; return }
        val devices = usbManager.deviceList.values.filter { UsbRawDevice.isSupportedMassStorage(it) }
        if (devices.size != 1) { report.text = "กรุณาเสียบ Flash Drive ต้นฉบับเพียงตัวเดียว"; return }
        val device = devices.single()
        selected.text = "USB: " + (device.productName ?: device.deviceName)
        if (!usbManager.hasPermission(device)) {
            val intent = Intent("com.pcopi.usbimager.NETWORK_USB_PERMISSION").setPackage(packageName)
            usbManager.requestPermission(device, android.app.PendingIntent.getBroadcast(this, 57, intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE))
            report.text = "อนุญาต USB แล้วกดปุ่มเดิมอีกครั้ง"
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(if (mode == 1) "ตรวจ Full Raw Image" else "สร้าง Full Raw Image ใหม่")
            .setMessage("USB: " + (device.productName ?: device.deviceName) + "\nอ่านอย่างเดียว • ไม่รองรับ Compact IMG ในโหมดนี้ • ห้ามถอด USB ระหว่างทำงาน")
            .setNegativeButton("ยกเลิก", null)
            .setPositiveButton("ยืนยัน") { _, _ -> rawMode = mode; verify() }.show()
    }

    private fun rawOperation(mode: Int, name: String, dir: String, ssh: com.jcraft.jsch.Session, sftp: ChannelSftp) {
        require(name.endsWith(".img", true) && '/' !in name && '\\' !in name && name.none { it.code < 32 || it in "*?[]" }) { "Invalid IMG name" }
        require(dir.none { it in "*?[]\\" }) { "Invalid folder" }
        val device = usbManager.deviceList.values.filter { UsbRawDevice.isSupportedMassStorage(it) }.single()
        val finalPath = "$dir/$name"
        val tempPath = "$dir/.usb-image-" + java.util.UUID.randomUUID() + ".partial"
        val existing = sftp.ls(dir).any { it.filename == name }
        require(if (mode == 1) existing else !existing) { if (mode == 1) "IMG missing" else "Destination exists; no overwrite" }
        UsbRawDevice.open(usbManager, device).use { usb ->
            usb.init()
            val size = usb.capacityBytes
            val block = usb.blockSize
            require(size > 0 && block > 0 && block <= 1024 * 1024 && size % block == 0L)
            val target = if (mode == 1) finalPath else tempPath
            if (mode == 1) {
                val attrs = sftp.lstat(target)
                require(!attrs.isLink && !attrs.isDir && attrs.size == size) { "Size differs or not Full Raw IMG" }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray((256 * 1024 / block).coerceAtLeast(1) * block)
            var offset = 0L
            var last = -1
            val output = if (mode == 2) sftp.put(tempPath, ChannelSftp.OVERWRITE) else null
            try {
                while (offset < size) {
                    checkCancel()
                    require(usbManager.deviceList.values.any { it.deviceName == device.deviceName && it.deviceId == device.deviceId }) { "USB detached" }
                    val n = minOf(buffer.size.toLong(), size - offset).toInt()
                    usb.blockDevice.read(offset / block, java.nio.ByteBuffer.wrap(buffer, 0, n))
                    digest.update(buffer, 0, n)
                    output?.write(buffer, 0, n)
                    offset += n
                    val percent = (offset.toDouble() / size * 100).toInt()
                    if (percent != last && percent % 5 == 0) { append("USB: $percent% ($offset / $size)"); last = percent }
                }
            } finally { output?.close() }
            checkCancel()
            val local = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val before = sftp.lstat(target)
            require(!before.isLink && !before.isDir && before.size == size) { "NAS size mismatch" }
            val exec = ssh.openChannel("exec") as ChannelExec
            val remote: String
            try {
                exec.setCommand("sha256sum < " + quote(target))
                val stream = exec.inputStream
                exec.connect(15000)
                val out = stream.bufferedReader().use { it.readText() }.trim()
                while (!exec.isClosed) { checkCancel(); Thread.sleep(50) }
                require(exec.exitStatus == 0) { "Remote hash failed" }
                remote = out.split(Regex("\\s+")).first().lowercase()
            } finally { exec.disconnect() }
            val after = sftp.lstat(target)
            require(!after.isLink && after.size == size && after.mTime == before.mTime && remote == local) { "FAIL SHA-256 or file changed" }
            checkCancel()
            if (mode == 2) {
                // POSIX hard link fails if destination exists; no overwrite even in a race.
                // NTFS or server may reject links: fail closed and keep partial.
                val publish = ssh.openChannel("exec") as ChannelExec
                try {
                    publish.setCommand("ln -T " + quote(tempPath) + " " + quote(finalPath))
                    publish.connect(15000)
                    while (!publish.isClosed) { checkCancel(); Thread.sleep(50) }
                    require(publish.exitStatus == 0) { "Safe publish failed; verified partial retained: $tempPath" }
                } finally { publish.disconnect() }
                val published = sftp.lstat(finalPath)
                require(!published.isLink && !published.isDir && published.size == size) { "Publish verification failed" }
                sftp.rm(tempPath)
            }
            append("PASS FULL RAW: $name\nBytes: $size\nUSB: $local\nNAS: $remote")
        }
    }

    private fun verify() {
        if (running) return
        val h = host.text.toString().trim()
        val p = port.text.toString().toIntOrNull()
        val u = user.text.toString().trim()
        val pw = password.text.toString()
        val trusted = key.text.toString().trim()
        val dir = directory.text.toString().trim().trimEnd('/').ifEmpty { "/" }
        val input = sources.toList()
        val mode = rawMode
        rawMode = 0
        val filename = rawName.text.toString().trim()
        val selectedRemote = chosenFile
        if (h.isEmpty() || p == null || p !in 1..65535 || u.isEmpty() || trusted.isEmpty() ||
            !dir.startsWith("/") || dir.any { it.code < 32 } || (mode == 0 && input.isEmpty())) {
            report.text = "กรุณากรอกข้อมูล SSH, trusted host key, โฟลเดอร์ และเลือกไฟล์"
            return
        }
        running = true
        cancelled.set(false)
        start.isEnabled = false
        pick.isEnabled = false
        // Password stays in memory for this screen only; never persisted.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        report.text = "เริ่มตรวจสอบ " + java.util.Date() + "\n"
        Thread {
            try {
                val names = if (mode == 0 && selectedRemote != null && input.size == 1) mapOf(selectedRemote to input.single()) else input.associateBy { name(it) }
                require(names.size == input.size) { "Duplicate source names" }
                require(names.keys.all { it.endsWith(".img", true) && '/' !in it && '\\' !in it && it.none { c -> c.code < 32 } }) { "Select IMG files with valid names" }
                val jsch = JSch()
                jsch.setKnownHosts(ByteArrayInputStream((trusted + "\n").toByteArray(Charsets.UTF_8)))
                val ssh = jsch.getSession(u, h, p)
                session = ssh
                ssh.setConfig("StrictHostKeyChecking", "yes")
                ssh.setConfig("PreferredAuthentications", "password,keyboard-interactive")
                ssh.setPassword(pw)
                ssh.serverAliveInterval = 15000
                ssh.serverAliveCountMax = 3
                ssh.connect(15000)
                val sftp = ssh.openChannel("sftp") as ChannelSftp
                sftp.connect(15000)
                if (mode != 0) {
                    rawOperation(mode, filename, dir, ssh, sftp)
                    sftp.disconnect()
                    return@Thread
                }
                val remote = sftp.ls(dir).filter { !it.attrs.isDir && it.filename.endsWith(".img", true) }.associateBy { it.filename }
                var failures = 0
                val extra = if (selectedRemote != null && input.size == 1) emptySet<String>() else remote.keys - names.keys
                for (n in extra.sorted()) { append("EXTRA: $n"); failures++ }
                for ((n, uri) in names.toSortedMap()) {
                    checkCancel()
                    val entry = remote[n]
                    if (entry == null) { append("MISSING: $n"); failures++; continue }
                    if (entry.attrs.isLink) { append("FAIL symlink: $n"); failures++; continue }
                    append("Checking: $n")
                    val md = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val buf = ByteArray(1024 * 1024)
                        while (true) {
                            checkCancel()
                            val read = stream.read(buf)
                            if (read < 0) break
                            if (read > 0) { md.update(buf, 0, read); count += read }
                        }
                    } ?: error("Cannot open source")
                    val localHash = md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    if (count != entry.attrs.size) { append("FAIL size: $n ($count vs " + entry.attrs.size + ")"); failures++; continue }
                    val path = "$dir/$n"
                    val before = sftp.lstat(path)
                    if (before.isLink || before.isDir || before.size != count) { append("FAIL changed: $n"); failures++; continue }
                    val exec = ssh.openChannel("exec") as ChannelExec
                    val remoteHash: String
                    try {
                        exec.setCommand("sha256sum < " + quote(path))
                        val stream = exec.inputStream
                        exec.connect(15000)
                        val out = stream.bufferedReader().use { it.readText() }.trim()
                        while (!exec.isClosed) { checkCancel(); Thread.sleep(50) }
                        require(exec.exitStatus == 0) { "Remote SHA-256 failed" }
                        remoteHash = out.split(Regex("\\s+")).first().lowercase()
                        require(remoteHash.matches(Regex("[0-9a-f]{64}"))) { "Invalid remote SHA-256" }
                    } finally { exec.disconnect() }
                    val after = sftp.lstat(path)
                    val ok = !after.isLink && after.size == count && before.mTime == after.mTime && localHash == remoteHash
                    if (!ok) failures++
                    append((if (ok) "PASS" else "FAIL") + ": $n\nBytes: $count\nLocal: $localHash\nNAS: $remoteHash")
                }
                checkCancel()
                val finalNames = sftp.ls(dir).filter { !it.attrs.isDir && it.filename.endsWith(".img", true) }.map { it.filename }.toSet()
                if (finalNames != remote.keys) { failures++; append("FAIL: NAS directory changed during verification") }
                append(if (failures == 0) "ALL PASS: " + names.size + " IMG files" else "NOT PASS: $failures discrepancies")
                sftp.disconnect()
            } catch (e: Exception) {
                append("INCOMPLETE / NOT PASS: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                session?.disconnect()
                session = null
                runOnUiThread {
                    running = false
                    if (!isDestroyed) {
                        start.isEnabled = true
                        pick.isEnabled = true
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }.start()
    }

    override fun onDestroy() {
        cancelled.set(true)
        Thread { session?.disconnect() }.start()
        super.onDestroy()
    }
}
