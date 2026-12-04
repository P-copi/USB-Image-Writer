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
    companion object { private val crashHandlerInstalled = AtomicBoolean(false) }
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
    private var downloadPending: List<Entry> = emptyList()
    private var busy = false
    private var compareLevel = 1
    private val stop = AtomicBoolean(false)
    private val usb by lazy { getSystemService(USB_SERVICE) as UsbManager }
    private val prefs by lazy { getSharedPreferences("smb_nas", MODE_PRIVATE) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (crashHandlerInstalled.compareAndSet(false,true)) {
        val app = applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { app.openFileOutput("smb_last_crash.txt", MODE_PRIVATE).use { it.write((thread.name + "\n" + android.util.Log.getStackTraceString(error)).take(16000).toByteArray()) } } catch (_: Throwable) {}
            previousHandler?.uncaughtException(thread,error)
        }
        }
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
        button("High-Speed Download • NAS → โทรศัพท์") { if(!busy && context!=null) downloadBrowse(folder.ifEmpty { rootUrl }) }
        button("High-Speed Upload • เลือกหลายไฟล์") { uploadPicker(false) }
        button("High-Speed Upload • เลือกทั้งโฟลเดอร์") { uploadPicker(true) }
        button("Upload Benchmark • ตัวอย่าง 64 MiB") { uploadPicker(false,true) }
        button("Upload Diagnostics • 512 MiB / profile") { uploadPicker(false,true,true) }
        button("Sustained Upload • 1 GiB / profile") { uploadPicker(false,true,false,true) }
        button("Controlled SMB • 4 x 1 GiB") { uploadPicker(false,true,false,false,true) }
        button("เลือก Flash Drive (Full Raw)") { selectUsb() }
        button("ตรวจสอบ SHA-256 / Compact Compare") {
            if (!busy && usbSelected != null) AlertDialog.Builder(this)
                .setTitle("เลือกระดับการตรวจสอบ")
                .setItems(arrayOf("Quick: MBR + ตัวอย่าง P1/P2", "Standard: P1/P2 ทั้งหมด + EXT header", "Deep: SHA-256 P3 ทั้งพาร์ทิชันก่อน")) { _, i -> compareLevel = i; verify() }.show()
            else verify()
        }
        button("ตรวจ Compact IMG ทั้งไฟล์ / USB prefix") { verifyPrefix() }
        button("สร้าง Compact IMG ใหม่บน NAS (ตัดพื้นที่ท้าย)") { compactBackupDialog() }
        button("สร้าง Full Raw IMG ใหม่บน NAS") { backupDialog() }
        button("ทดสอบความเร็ว USB / NAS (1–10 นาที)") { benchmarkDialog() }
        button("SMB Diagnostics / Pipeline (5–10 นาที)") { diagnosticsDialog() }
        button("Advanced SMB Benchmark (5–10 นาที)") { advancedSmbDialog() }
        button("Adaptive SMB / Real USB (5–10 นาที)") { adaptiveDialog() }
        button("Parallel Streaming USB / NAS (5–10 นาที)") { streamingDialog() }
        button("Parallel Read & Write (5–10 นาที)") { optimizationDialog() }
        button("Parallel Endurance (5–10 นาที)") { enduranceDialog() }
        button("ยกเลิกงาน / หยุด Benchmark") { stop.set(true) }
        progress = label("")
        report = label("").apply { setTextIsSelectable(true) }
        button("ประวัติรายงาน (50 ล่าสุด)") {
            val files = java.io.File(filesDir,"smb_reports").listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
            if(files.isEmpty()) show("ยังไม่มีรายงาน")
            else AlertDialog.Builder(this).setTitle("ประวัติรายงาน").setItems(files.map {
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.US).format(java.util.Date(it.lastModified()))
            }.toTypedArray()) { _, i -> show(runCatching { files[i].readText() }.getOrDefault("อ่านรายงานไม่ได้")) }.show()
        }
        button("ดู Crash Log ล่าสุด") { show(runCatching { openFileInput("smb_last_crash.txt").bufferedReader().use { it.readText() } }.getOrDefault("ยังไม่มี Crash Log")) }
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
            catch (e: Exception) { show("INCOMPLETE / NOT PASS: " + android.util.Log.getStackTraceString(e).take(12000)) }
            catch (e: OutOfMemoryError) { show("INCOMPLETE / NOT PASS: OutOfMemoryError") }
            catch (e: LinkageError) { show("INCOMPLETE / NOT PASS: " + e.javaClass.name + ": " + e.message) }
            finally { runOnUiThread { busy = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
        }.start()
    }
    private fun show(s: String) = runOnUiThread { if (!isDestroyed) report.text = s }
    private fun saveReport(s: String) {
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z",java.util.Locale.US).format(java.util.Date())
        val body = "USB Image Writer v0.2.81.3\n$stamp\n" + s
        val dir = java.io.File(filesDir,"smb_reports")
        val saved = runCatching {
            require(dir.exists() || dir.mkdirs())
            val target = java.io.File(dir, "report-" + java.util.UUID.randomUUID() + ".txt")
            target.writeText(body)
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(50)?.forEach { it.delete() }
            target.name
        }
        show(body + "\n" + saved.fold({ "Saved locally: $it" }, { "Report save failed: " + it.message }))
    }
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
                setProperty("jcifs.smb.client.responseTimeout", "60000")
                setProperty("jcifs.smb.client.soTimeout", "90000")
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
        if(request==85) {
            val chosen=downloadPending;downloadPending=emptyList()
            if(result==RESULT_OK && data?.data!=null && chosen.isNotEmpty()) downloadConfirm(chosen,data.data!!)
            return
        }
        if(request in 79..84) {
            if(result==RESULT_OK && data!=null) {
                val uris=mutableListOf<Uri>()
                data.clipData?.let { clip -> for(i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
                if(uris.isEmpty()) data.data?.let { uris.add(it) }
                if(uris.isNotEmpty()) uploadConfirm(uris.distinct(),request==80,request>=81,request==82,request==83,request==84)
            }
            return
        }
        if (request != 59 || result != RESULT_OK) return
        local = data?.data ?: return
        usbSelected = null
        source.text = contentResolver.query(local!!, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: local.toString()
    }

    private data class DownloadItem(val url:String,val parts:List<String>,val size:Long,val modified:Long,val directory:Boolean)
    private fun downloadBrowse(url:String) {
        val ctx=context ?: return
        task {
            val entries=SmbFile(url,ctx).use { f -> f.listFiles().map { child -> child.use {
                val d=it.isDirectory
                Entry(it.name,it.path,d,if(d) 0L else it.length())
            } } }.sortedWith(compareBy({!it.dir},{it.name.lowercase()}))
            runOnUiThread {
                val selected=BooleanArray(entries.size)
                val labels=entries.map { (if(it.dir) "📁 " else "📄 ")+it.name+(if(it.dir) "" else " • "+it.size+" bytes") }.toTypedArray()
                AlertDialog.Builder(this).setTitle("Download • "+url)
                    .setMultiChoiceItems(labels,selected){_,i,v->selected[i]=v}
                    .setPositiveButton("เลือกที่เก็บ"){_,_->
                        val chosen=entries.filterIndexed { i,_->selected[i] }
                        if(chosen.isNotEmpty() && url!=rootUrl) {
                            downloadPending=chosen
                            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION),85)
                        } else show("เลือกไฟล์หรือโฟลเดอร์ภายใน share ก่อน")
                    }
                    .setNeutralButton("เปิดโฟลเดอร์"){_,_->
                        val dirs=entries.filter { it.dir }
                        AlertDialog.Builder(this).setItems(dirs.map { it.name }.toTypedArray()){_,i->downloadBrowse(dirs[i].url)}.show()
                    }
                    .setNegativeButton("กลับ"){_,_->if(url!=rootUrl) downloadBrowse(url.trimEnd('/').substringBeforeLast('/')+"/")}.show()
            }
        }
    }
    private fun downloadPlan(ctx:CIFSContext,entries:List<Entry>):List<DownloadItem> {
        val out=mutableListOf<DownloadItem>();val seen=mutableSetOf<String>()
        fun walk(url:String,parent:List<String>) {
            check();require(out.size<100000 && parent.size<64)
            SmbFile(url,ctx).use { f ->
                val parts=parent+uploadName(f.name.trimEnd('/'))
                require(seen.add(parts.joinToString("/").lowercase(java.util.Locale.ROOT))) { "Duplicate name" }
                val d=f.isDirectory
                require(d || f.isFile) { "Unsupported source" }
                val n=if(d) 0L else f.length();require(n>=0)
                out.add(DownloadItem(url,parts,n,f.lastModified(),d))
                if(d) f.listFiles().forEach { child -> child.use { walk(it.path,parts) } }
            }
        }
        entries.forEach { walk(it.url,emptyList()) };return out
    }
    private fun downloadChildren(tree:Uri,parent:Uri):Map<String,Uri> {
        val children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,android.provider.DocumentsContract.getDocumentId(parent))
        val result=mutableMapOf<String,Uri>()
        contentResolver.query(children,arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use { c ->
            while(c.moveToNext()) {
                check()
                val key=c.getString(1).lowercase(java.util.Locale.ROOT)
                require(!result.containsKey(key)) { "Ambiguous local name" }
                result[key]=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0))
            }
        } ?: throw java.io.IOException("Cannot list destination")
        return result
    }
    private fun downloadConfirm(entries:List<Entry>,tree:Uri) {
        val ctx=context ?: return
        task {
            require(tree.authority=="com.android.externalstorage.documents") { "Select internal phone storage" }
            val id=android.provider.DocumentsContract.getTreeDocumentId(tree)
            require(id.startsWith("primary:")) { "Select internal phone storage" }
            val plan=downloadPlan(ctx,entries)
            val total=plan.fold(0L){a,b->Math.addExact(a,b.size)}
            val free=android.os.StatFs(android.os.Environment.getExternalStorageDirectory().absolutePath).availableBytes
            require(free>=total && free-total>=64L*1048576) { "Insufficient storage (64 MiB reserve)" }
            runOnUiThread {
                var mode=0
                AlertDialog.Builder(this).setTitle("DOWNLOAD / COPY ONLY • "+plan.count{!it.directory}+" files / "+total+" bytes")
                    .setSingleChoiceItems(arrayOf("Smart Profile / 16R default + Pipeline","Adaptive 8/12/16 Readers + Pipeline","8 Readers","10 Readers","12 Readers (original)","16 Readers / 1 MiB Pipeline","12 Readers / 2 MiB Pipeline","16 Readers / 2 MiB Pipeline","20 Readers / 1 MiB Pipeline (experimental)","24 Readers / 1 MiB Pipeline (experimental)"),0){_,i->mode=i}
                    .setPositiveButton("เริ่ม"){_,_->task { downloadRun(ctx,tree,plan,intArrayOf(-1,0,8,10,12,16,12,16,20,24)[mode],if(mode==6 || mode==7) 2097152 else 1048576,mode<=1 || mode>=5) }}
                    .setNegativeButton("ยกเลิก",null).show()
            }
        }
    }
    private fun downloadRun(ctx:CIFSContext,tree:Uri,plan:List<DownloadItem>,readers:Int,chunk:Int,pipeline:Boolean) {
        val started=android.os.SystemClock.elapsedRealtime()
        val root=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,android.provider.DocumentsContract.getTreeDocumentId(tree))
        val dirs=mutableMapOf<List<String>,Uri>(emptyList<String>() to root)
        val lines=mutableListOf("HIGH-SPEED DOWNLOAD / COPY ONLY","NAS source never deleted; no overwrite","BEFORE "+uploadEnvironment())
        var verified=0;var verifiedBytes=0L
        lines.add("PLAN files="+plan.count{!it.directory}+" directories="+plan.count{it.directory}+" bytes="+plan.fold(0L){a,b->Math.addExact(a,b.size)})
        try {
            val existing=downloadChildren(tree,root)
            plan.filter{it.parts.size==1}.forEach { require(!existing.containsKey(it.parts.last().lowercase(java.util.Locale.ROOT))) { "Destination exists: "+it.parts.last() } }
            for(item in plan.filter{it.directory}) {
                check()
                val parent=dirs[item.parts.dropLast(1)] ?: error("Missing destination parent")
                val name=item.parts.last()
                require(!downloadChildren(tree,parent).containsKey(name.lowercase(java.util.Locale.ROOT))) { "Destination exists: "+name }
                val uri=android.provider.DocumentsContract.createDocument(contentResolver,parent,android.provider.DocumentsContract.Document.MIME_TYPE_DIR,name) ?: error("Cannot create directory")
                require(uploadMeta(uri).parts.single()==name) { "Directory name changed by provider" }
                dirs[item.parts]=uri
            }
            val files=plan.filter{!it.directory}
            val smallPool=java.util.concurrent.Executors.newFixedThreadPool(4)
            try {
                var index=0
                while(index<files.size) {
                    check()
                    val item=files[index]
                    if(item.size<8L*1048576) {
                        val batch=files.subList(index,minOf(index+4,files.size)).takeWhile{it.size<8L*1048576}
                        lines.add("SMALL DOWNLOAD BATCH: "+batch.size+" files; 1R per file")
                        val futures=batch.map { entry -> smallPool.submit(java.util.concurrent.Callable {
                            check()
                            val parent=dirs[entry.parts.dropLast(1)] ?: error("Missing destination parent")
                            downloadOne(ctx,tree,parent,entry,1,1048576,false)
                        }) }
                        var failure:Exception?=null
                        for((i,future) in futures.withIndex()) {
                            try {
                                lines.add(future.get());verified++;verifiedBytes=Math.addExact(verifiedBytes,batch[i].size)
                            } catch(e:Exception) {
                                lines.add("SMALL DOWNLOAD FAILED: "+batch[i].parts.joinToString("/")+" "+e.message)
                                if(failure==null) failure=e
                            }
                        }
                        failure?.let { throw it }
                        index+=batch.size
                    } else {
                        lines.add("LARGE FILE / ORIGINAL DOWNLOAD ENGINE")
                        val parent=dirs[item.parts.dropLast(1)] ?: error("Missing destination parent")
                        lines.add(downloadOne(ctx,tree,parent,item,readers,chunk,pipeline))
                        verified++;verifiedBytes=Math.addExact(verifiedBytes,item.size);index++
                    }
                }
            } finally {
                smallPool.shutdown()
                while(!smallPool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
            }
            check()
            require(verified==plan.count{!it.directory} && verifiedBytes==plan.fold(0L){a,b->Math.addExact(a,b.size)})
            for(item in plan) {
                check()
                val parent=dirs[item.parts.dropLast(1)] ?: error("Missing destination parent")
                val uri=downloadChildren(tree,parent)[item.parts.last().lowercase(java.util.Locale.ROOT)] ?: error("Missing destination: "+item.parts.joinToString("/"))
                val meta=uploadMeta(uri)
                require(meta.parts.single()==item.parts.last() && meta.directory==item.directory && meta.size==item.size) { "Destination manifest mismatch: "+item.parts.joinToString("/") }
                SmbFile(item.url,ctx).use { source -> require(source.exists() && source.isDirectory==item.directory && (item.directory || (source.length()==item.size && source.lastModified()==item.modified))) { "Source manifest changed: "+item.parts.joinToString("/") } }
            }
            lines.add("MANIFEST METADATA PASS; per-file SHA-256 verified during copy; no deletion authorized")
            lines.add("AFTER "+uploadEnvironment());lines.add("PASS: "+verified+" verified files")
        } catch(e:Exception) {
            lines.add("INCOMPLETE / NOT PASS: "+e.message);lines.add("Previously published files and created directories retained; NAS unchanged")
        }
        lines.add("VERIFIED files="+verified+" bytes="+verifiedBytes)
        lines.add("Elapsed ms: "+(android.os.SystemClock.elapsedRealtime()-started));saveReport(lines.joinToString("\n"))
    }
    private fun downloadOne(ctx:CIFSContext,tree:Uri,parent:Uri,item:DownloadItem,requestedReaders:Int,requestedChunk:Int,pipeline:Boolean):String {
        val name=item.parts.last()
        val tmpName="download-"+java.util.UUID.randomUUID()+".partial"
        val tmp=android.provider.DocumentsContract.createDocument(contentResolver,parent,"application/octet-stream",tmpName) ?: error("Cannot create partial")
        var published=false
        try {
            val md=MessageDigest.getInstance("SHA-256")
            val start=System.nanoTime()
            val profileKey="download_profile_"+Uri.parse(item.url).host+"_"+item.url.removePrefix("smb://").substringAfter('/').substringBefore('/')
            val profilePrefs=getSharedPreferences("download_profiles",MODE_PRIVATE)
            val remembered=profilePrefs.getString(profileKey,"16:1048576")?.split(':') ?: emptyList()
            var readers=when(requestedReaders){-1->remembered.getOrNull(0)?.toIntOrNull()?.takeIf{it in listOf(8,12,16)} ?: 16;0->12;else->requestedReaders}
            var chunk=if(requestedReaders==-1) remembered.getOrNull(1)?.toIntOrNull()?.takeIf{it==1048576 || it==2097152} ?: 1048576 else requestedChunk
            val probes=mutableListOf<String>()
            var activeReaders=readers
            var slow=0;var segmentBytes=0L;var segmentStart=0L
            var good=0;var retryUsed=false;var trialStart=0L;var trialTime=0L;var trialBase=0.0;var trialPrevious=0;var changes=0
            SmbFile(item.url,ctx).use { file ->
                require(file.length()==item.size && file.lastModified()==item.modified) { "NAS source changed" }
                if(requestedReaders==0 && item.size>=512L*1048576) {
                    var best=0.0;var expected:String?=null
                    for((r,c) in listOf(8 to 1048576,12 to 1048576,16 to 1048576,12 to 2097152,16 to 2097152)) {
                        check()
                        val probe=MessageDigest.getInstance("SHA-256");val t=System.nanoTime()
                        verifyUploadPrefix(file,item.size,64L*1048576,probe,r,c)
                        val rate=64.0*1e9/(System.nanoTime()-t).coerceAtLeast(1)
                        val digest=hex(probe)
                        require(expected==null || expected==digest) { "Download probe mismatch" };expected=digest
                        probes.add("DOWNLOAD PROBE "+r+"R / "+(c/1048576)+" MiB: "+String.format(java.util.Locale.US,"%.2f",rate)+" MiB/s")
                        if(rate>best*1.05){best=rate;readers=r;chunk=c}
                    }
                }
                activeReaders=readers
                if(requestedReaders==-1) readers=16
                val pool=java.util.concurrent.Executors.newFixedThreadPool(readers)
                val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                val buffers=List(readers*(if(pipeline) 2 else 1)){ByteArray(chunk)}
                try {
                    repeat(readers){handles.add(jcifs.smb.SmbRandomAccessFile(file,"r"))}
                    val fd=contentResolver.openFileDescriptor(tmp,"w") ?: error("Cannot open partial")
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd).use { output ->
                        var pos=0L;var next=0L
                        segmentStart=System.nanoTime()
                        fun submit(bank:Int):List<Pair<Int,java.util.concurrent.Future<Boolean>>> {
                            val batch=mutableListOf<Pair<Int,java.util.concurrent.Future<Boolean>>>()
                            for(slot in 0 until activeReaders) {
                                if(next>=item.size) break
                                val offset=next;val n=minOf(chunk.toLong(),item.size-next).toInt()
                                val buffer=buffers[bank*readers+slot]
                                batch.add(n to pool.submit(java.util.concurrent.Callable { check();handles[slot].seek(offset);handles[slot].readFully(buffer,0,n);true }))
                                next+=n
                            }
                            return batch
                        }
                        var bank=0;var batch=submit(bank)
                        while(batch.isNotEmpty()) {
                            check()
                            batch.forEach { it.second.get() }
                            val nextBank=if(pipeline) 1-bank else bank
                            val ahead=if(pipeline) submit(nextBank) else emptyList()
                            for((slot,entry) in batch.withIndex()) {
                                check();val buffer=buffers[bank*readers+slot]
                                output.write(buffer,0,entry.first);md.update(buffer,0,entry.first);pos+=entry.first
                            }
                            if(pos-segmentBytes>=64L*1048576 || pos==item.size) {
                                val now=System.nanoTime();val delta=pos-segmentBytes
                                val speed=delta*1e9/(now-segmentStart).coerceAtLeast(1)/1048576
                                if(probes.size<2048) probes.add("DOWNLOAD SEGMENT "+pos+" bytes: "+String.format(java.util.Locale.US,"%.2f",speed)+" MiB/s; "+activeReaders+"R")
                                if(delta>=64L*1048576) {
                                    slow=if(speed<20.0) slow+1 else 0
                                    if(requestedReaders==-1) {
                                        good=if(speed>=30.0) good+1 else 0
                                        if(slow>=2 && activeReaders>8) {
                                            activeReaders=if(activeReaders>12) 12 else 8;slow=0;good=0;changes++
                                            trialPrevious=0
                                            probes.add("SMART FALLBACK "+activeReaders+"R at "+pos)
                                        } else if(trialPrevious!=0 && pos-trialStart>=256L*1048576) {
                                            val trialRate=(pos-trialStart)*1e9/(now-trialTime).coerceAtLeast(1)/1048576
                                            if(trialRate<trialBase*1.05) activeReaders=trialPrevious
                                            probes.add("RECOVERY RESULT "+String.format(java.util.Locale.US,"%.2f",trialRate)+" MiB/s; selected "+activeReaders+"R")
                                            trialPrevious=0;good=0;slow=0;changes++
                                        } else if(trialPrevious==0 && !retryUsed && activeReaders<16 && good>=4 && item.size-pos>=512L*1048576) {
                                            retryUsed=true;trialPrevious=activeReaders;trialBase=speed
                                            activeReaders=if(activeReaders==8) 12 else 16
                                            trialStart=pos;trialTime=now;good=0;slow=0;changes++
                                            probes.add("SMART RECOVERY TRIAL "+activeReaders+"R at "+pos)
                                        }
                                    }
                                }
                                segmentBytes=pos;segmentStart=now
                            }
                            compactProgress("Download "+activeReaders+"R",pos,item.size,start)
                            bank=nextBank;batch=if(pipeline) ahead else submit(bank)
                        }
                        require(pos==item.size)
                        output.flush();output.fd.sync()
                    }
                } finally {
                    pool.shutdown()
                    while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
                    handles.forEach { it.close() }
                }
                require(file.length()==item.size && file.lastModified()==item.modified) { "NAS source changed" }
            }
            val copyNs=System.nanoTime()-start
            val hash=hex(md);val verifyStart=System.nanoTime();val localMd=MessageDigest.getInstance("SHA-256")
            var count=0L
            contentResolver.openInputStream(tmp)?.use { input ->
                val buffer=ByteArray(1048576)
                while(true) {check();val n=input.read(buffer);if(n<0)break;if(n==0)continue;localMd.update(buffer,0,n);count+=n;require(count<=item.size);compactProgress("Verify local",count,item.size,verifyStart)}
            } ?: error("Cannot verify partial")
            val localHash=hex(localMd);val verifyNs=System.nanoTime()-verifyStart
            require(count==item.size && hash==localHash) { "SHA-256 mismatch" }
            check()
            SmbFile(item.url,ctx).use { source -> require(source.length()==item.size && source.lastModified()==item.modified) { "NAS source changed before publish" } }
            require(!downloadChildren(tree,parent).containsKey(name.lowercase(java.util.Locale.ROOT))) { "Destination exists" }
            val final=android.provider.DocumentsContract.renameDocument(contentResolver,tmp,name) ?: error("Cannot publish")
            published=true
            val meta=uploadMeta(final)
            require(meta.parts.single()==name && meta.size==item.size) { "Provider changed final name or size" }
            if(item.size>=512L*1048576 && requestedReaders in listOf(-1,0) && changes==0 && item.size*1e9/copyNs.coerceAtLeast(1)/1048576>=30.0) profilePrefs.edit().putString(profileKey,"$activeReaders:$chunk").apply()
            probes.add("SMART CHANGES: "+changes+"; recovery trial="+retryUsed)
            probes.add("FINAL READERS: "+activeReaders)
            fun rate(ns:Long)=String.format(java.util.Locale.US,"%.2f",item.size*1e9/ns.coerceAtLeast(1)/1048576)
            return item.parts.joinToString("/")+" | MATCH | bytes="+item.size+" | "+readers+"R | chunk="+chunk+" | pipeline="+pipeline+" | download="+rate(copyNs)+" verify="+rate(verifyNs)+" combined="+rate(copyNs+verifyNs)+" MiB/s\nNAS SHA-256: "+hash+"\nLocal SHA-256: "+localHash+"\n"+probes.joinToString("\n")
        } finally {
            if(!published) runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver,tmp) }
        }
    }

    private data class UploadItem(val uri:Uri,val parts:List<String>,val size:Long,val modified:Long,val directory:Boolean)
    private fun uploadPicker(tree:Boolean,benchmark:Boolean=false,diagnostics:Boolean=false,sustained:Boolean=false,controlled:Boolean=false) {
        if(busy) return
        if(context==null || folder.isEmpty() || folder==rootUrl) return show("เชื่อมต่อ NAS และเลือกโฟลเดอร์ปลายทางก่อน")
        startActivityForResult(Intent(if(tree) Intent.ACTION_OPEN_DOCUMENT_TREE else Intent.ACTION_OPEN_DOCUMENT).apply {
            if(!tree) { type="*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE,!benchmark) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },if(tree) 80 else if(controlled) 84 else if(sustained) 83 else if(diagnostics) 82 else if(benchmark) 81 else 79)
    }
    private fun uploadName(name:String):String {
        require(name.isNotBlank() && name!="." && name!=".." && name.none { it in "\\/:*?\"<>|" || it.code<32 } && !name.endsWith(".") && !name.endsWith(" ")) { "Unsupported file name: "+name }
        return name
    }
    private fun uploadUrl(base:String,parts:List<String>,dir:Boolean=false):String =
        base.trimEnd('/')+"/"+parts.joinToString("/") {
            require('#' !in it && '%' !in it) { "Unsupported SMB path character (# or %): "+it }
            uploadName(it)
        }+if(dir) "/" else ""
    private fun uploadMeta(uri:Uri,parts:List<String>?=null):UploadItem {
        val cols=arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,android.provider.DocumentsContract.Document.COLUMN_SIZE,android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED,android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE)
        return contentResolver.query(uri,cols,null,null,null)?.use { c ->
            require(c.moveToFirst()) { "Cannot read source metadata" }
            val name=uploadName(c.getString(0))
            val dir=c.getString(3)==android.provider.DocumentsContract.Document.MIME_TYPE_DIR
            val size=if(dir) 0L else if(c.isNull(1)) -1L else c.getLong(1)
            require(size>=0) { "Unknown source size: "+name }
            UploadItem(uri,parts ?: listOf(name),size,if(c.isNull(2)) 0L else c.getLong(2),dir)
        } ?: throw java.io.IOException("Cannot query source")
    }
    private fun uploadPlan(uris:List<Uri>,tree:Boolean):List<UploadItem> {
        val out=mutableListOf<UploadItem>()
        val seen=mutableSetOf<String>()
        fun add(item:UploadItem) {
            check(); require(out.size<100000 && item.parts.size<=64) { "Folder limit exceeded" }
            require(seen.add(item.parts.joinToString("/").lowercase(java.util.Locale.ROOT))) { "Duplicate destination name" }
            out.add(item)
        }
        if(!tree) uris.forEach { add(uploadMeta(it)) }
        else {
            val root=uris.single()
            val rootId=android.provider.DocumentsContract.getTreeDocumentId(root)
            val visited=mutableSetOf<String>()
            fun walk(id:String,parent:List<String>?) {
                check(); require(visited.add(id)) { "Repeated document ID" }
                val uri=android.provider.DocumentsContract.buildDocumentUriUsingTree(root,id)
                val meta=uploadMeta(uri)
                val item=meta.copy(parts=(parent ?: emptyList())+meta.parts.single())
                add(item)
                if(item.directory) {
                    val children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(root,id)
                    val ids=contentResolver.query(children,arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)?.use { c ->
                        val list=mutableListOf<String>(); while(c.moveToNext()) { check(); list.add(c.getString(0)); require(list.size<=100000) }; list
                    } ?: throw java.io.IOException("Cannot list folder")
                    ids.forEach { walk(it,item.parts) }
                }
            }
            walk(rootId,null)
        }
        return out
    }
    private fun uploadConfirm(uris:List<Uri>,tree:Boolean,benchmark:Boolean,diagnostics:Boolean=false,sustained:Boolean=false,controlled:Boolean=false) {
        val ctx=context ?: return
        val dir=folder
        task {
            val items=uploadPlan(uris,tree)
            require(items.isNotEmpty())
            val files=items.filter{!it.directory}
            val total=files.fold(0L){a,b->Math.addExact(a,b.size)}
            if(controlled || sustained) require(files.size==1 && total>=1024L*1048576) { "Choose file >=1 GiB" }
            if(diagnostics) require(files.size==1 && total>=512L*1048576) { "Choose file >=512 MiB" }
            if(benchmark) require(files.size==1 && total>=8L*1048576) { "Choose one file at least 8 MiB" }
            runOnUiThread {
                if(isDestroyed) return@runOnUiThread
                val modes=arrayOf("8 Writers / Final Adaptive Verify (Ordered 4/8 MiB)","8 Writers / 8 Readers (Ordered 8 MiB)","8 Writers / 8 Readers (Ordered 16 MiB)","8 Writers / 6 Readers (Ordered 4 MiB)","8 Writers / 8 Readers (Ordered 4 MiB)","8 Writers / 4 Readers (Adaptive Ordered)","8 Writers / 4 Readers (Ordered 4 MiB)","8 Writers / 4 Readers (Ordered 2 MiB)","8 Writers / 4 Readers (Ordered 8 MiB)","8 Writers / 4 Readers (Adaptive SMB)","8 Writers / 4 Readers (GROW)","8 Writers / 4 Readers (FILE)","6 Writers / 4 Readers (FILE)","Sequential / 4 Readers (FILE)","8 Writers / 4 Readers (dynamic experimental)","8 Writers / 12 Readers (Ordered 4 MiB)","8 Writers / 12 Readers (Ordered 8 MiB)")
                var mode=0
                val dialog=AlertDialog.Builder(this).setTitle(if(benchmark) "Upload Benchmark" else "High-Speed Upload • COPY ONLY")
                    .setSingleChoiceItems(if(benchmark) arrayOf(if(controlled) "Forward: file, RAM, grow, paced" else if(sustained) "1 GiB • legacy vs dynamic • full size allocation probe" else if(diagnostics) "512 MiB • read diagnostics + 5 profiles" else "64 MiB sample • 1 / 4 / 6 / 8 Writers") + (if(controlled) arrayOf("Reverse: paced, grow, RAM, file") else emptyArray()) else modes,0){_,i->mode=i}
                    .setPositiveButton("เริ่ม"){_,_->task { uploadRun(ctx,dir,items,if(benchmark) 0 else intArrayOf(8,8,8,8,8,8,8,8,8,8,8,8,6,1,8,8,8)[mode],benchmark,diagnostics,sustained,!benchmark && mode==14,controlled,controlled && mode==1,!benchmark && mode==10,!benchmark && mode==9,if(benchmark) 0 else when(mode){0,5->-1;1,8,16->8;2->16;3,4,6,15->4;7->2;else->0},if(benchmark) 4 else when(mode){0->0;1,2,4->8;3->6;15,16->12;else->4}) }}
                    .setNegativeButton("ยกเลิก",null).create()
                dialog.setTitle((if(benchmark) "Benchmark" else "COPY ONLY")+" • "+files.size+" files / "+total+" bytes\n"+dir)
                dialog.show()
            }
        }
    }
    private fun uploadRun(ctx:CIFSContext,dir:String,items:List<UploadItem>,workers:Int,benchmark:Boolean,diagnostics:Boolean=false,sustained:Boolean=false,dynamic:Boolean=false,controlled:Boolean=false,reverse:Boolean=false,growUpload:Boolean=false,adaptiveUpload:Boolean=false,orderedMiB:Int=0,verifyReaders:Int=4) {
        val started=android.os.SystemClock.elapsedRealtime()
        val lines=mutableListOf(if(controlled) "CONTROLLED SMB / SAMPLE ONLY" else if(sustained) "SUSTAINED UPLOAD / SAMPLE ONLY" else if(diagnostics) "UPLOAD DIAGNOSTICS / SAMPLE ONLY" else if(benchmark) "UPLOAD BENCHMARK / SAMPLE ONLY" else "HIGH-SPEED UPLOAD / COPY ONLY","NAS: "+dir,"Source never deleted; no overwrite")
        val props=Properties().apply {
            setProperty("jcifs.smb.client.minVersion","SMB202");setProperty("jcifs.smb.client.maxVersion","SMB311")
            setProperty("jcifs.smb.client.signingEnforced","true")
            setProperty("jcifs.smb.client.snd_buf_size","65536");setProperty("jcifs.smb.client.rcv_buf_size","65536")
            setProperty("jcifs.smb.client.responseTimeout","60000");setProperty("jcifs.smb.client.soTimeout","90000");setProperty("jcifs.smb.client.connTimeout","15000")
        }
        val connection=BaseContext(PropertyConfiguration(props))
        val fast=connection.withCredentials(ctx.credentials)
        var passed=0;var verifiedBytes=0L
        try {
            if(!benchmark) {
                lines.add("PLAN files="+items.count{!it.directory}+" directories="+items.count{it.directory}+" bytes="+items.fold(0L){a,b->Math.addExact(a,b.size)})
                val total=items.fold(0L){a,b->Math.addExact(a,b.size)}
                SmbFile(dir,fast).use { require(it.diskFreeSpace>=total) { "Insufficient NAS space" } }
                for(item in items) {
                    check()
                    SmbFile(uploadUrl(dir,item.parts,item.directory),fast).use { require(!it.exists()) { "Destination exists: "+item.parts.joinToString("/") } }
                }
                for(item in items.filter{it.directory}) {
                    check()
                    SmbFile(uploadUrl(dir,item.parts,true),fast).use { require(!it.exists()); it.mkdir() }
                }
                val files=items.filter{!it.directory}
                val smallPool=java.util.concurrent.Executors.newFixedThreadPool(4)
                try {
                    var index=0
                    while(index<files.size) {
                        check()
                        val item=files[index]
                        if(item.size<8L*1048576) {
                            val batch=files.drop(index).take(4).takeWhile{it.size<8L*1048576}
                            lines.add("SMALL FILE BATCH: "+batch.size+" files; 1W/1R per file")
                            val futures=batch.map { entry -> smallPool.submit(java.util.concurrent.Callable {
                                check()
                                uploadOne(fast,dir,entry,1,false,controlled=true,verifyReaders=1)
                            }) }
                            var failure:Exception?=null
                            for((i,future) in futures.withIndex()) {
                                try {
                                    lines.add(future.get());passed++;verifiedBytes=Math.addExact(verifiedBytes,batch[i].size)
                                } catch(e:Exception) {
                                    lines.add("SMALL FILE FAILED: "+batch[i].parts.joinToString("/")+" "+e.message)
                                    if(failure==null) failure=e
                                }
                            }
                            failure?.let { throw it }
                            index+=batch.size
                        } else {
                            lines.add("LARGE FILE / ORIGINAL ENGINE")
                            lines.add("BEFORE "+uploadEnvironment())
                            lines.add(uploadOne(fast,dir,item,workers,false,dynamic=dynamic,grow=growUpload,controlled=true,adaptive=adaptiveUpload && item.size>=512L*1048576,orderedMiB=orderedMiB,verifyReaders=verifyReaders))
                            lines.add("AFTER "+uploadEnvironment())
                            passed++;verifiedBytes=Math.addExact(verifiedBytes,item.size);index++
                        }
                    }
                } finally {
                    smallPool.shutdown()
                    while(!smallPool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
                }
                check()
                require(passed==items.count{!it.directory} && verifiedBytes==total)
                for(item in items) {
                    check()
                    val meta=uploadMeta(item.uri)
                    require(meta.parts.last()==item.parts.last() && meta.directory==item.directory && meta.size==item.size && (item.directory || meta.modified==item.modified)) { "Source manifest changed: "+item.parts.joinToString("/") }
                    val parentUrl=if(item.parts.size==1) dir else uploadUrl(dir,item.parts.dropLast(1),true)
                    SmbFile(parentUrl,fast).use { parent ->
                        require(parent.list().any { it.trimEnd('/')==item.parts.last() }) { "Actual NAS name mismatch: "+item.parts.joinToString("/") }
                    }
                    SmbFile(uploadUrl(dir,item.parts,item.directory),fast).use { dest -> require(dest.exists() && dest.isDirectory==item.directory && (item.directory || dest.length()==item.size)) { "Destination manifest mismatch: "+item.parts.joinToString("/") } }
                }
                lines.add("MANIFEST METADATA PASS; per-file SHA-256 verified during copy; no deletion authorized")
                lines.add("VERIFIED files="+passed+" bytes="+verifiedBytes)
            } else if(controlled) {
                val item=items.single()
                val bytes=1024L*1048576
                SmbFile(dir,fast).use { require(it.diskFreeSpace>=bytes) { "Insufficient NAS space" } }
                val ram=ByteArray(64*1048576)
                uploadInput(item.uri,false).use { input ->
                    var pos=0
                    while(pos<ram.size){check();val n=input.read(ram,pos,ram.size-pos);require(n>0);pos+=n}
                }
                lines.add("RAM profile repeats first 64 MiB; different payload from file profiles. No USB attached required.")
                val order=if(reverse) listOf("PACED","GROW","RAM","FILE") else listOf("FILE","RAM","GROW","PACED")
                var reference:String?=null
                for((index,mode) in order.withIndex()) {
                    if(index>0) {
                        runOnUiThread { if(!isDestroyed) progress.text="Cooldown 30 seconds" }
                        repeat(30){check();Thread.sleep(1000)}
                    }
                    check()
                    lines.add("PROFILE "+mode+" BEFORE "+uploadEnvironment())
                    val result=uploadOne(fast,dir,item,8,true,bytes,262144,false,false,0L,if(mode=="RAM") ram else null,mode=="GROW",if(mode=="PACED") 30 else 0,true)
                    val hash=result.substringAfter("Source SHA-256: ").substringBefore("\n")
                    if(mode!="RAM"){require(reference==null || reference==hash){"File sample changed"};reference=hash}
                    lines.add(result);lines.add("AFTER "+uploadEnvironment());passed++
                }
            } else if(sustained) {
                val item=items.single()
                val bytes=1024L*1048576
                SmbFile(dir,fast).use { require(it.diskFreeSpace>=item.size) { "Insufficient NAS space for allocation probe" } }
                var reference:String?=null
                for(mode in listOf(false,true)) {
                    check()
                    val result=uploadOne(fast,dir,item,8,true,bytes,262144,false,mode,item.size)
                    val hash=result.substringAfter("Source SHA-256: ").substringBefore("\n")
                    require(reference==null || reference==hash) { "Sample changed between profiles" }
                    reference=hash;lines.add(result);passed++
                }
            } else if(diagnostics) {
                val item=items.single()
                val bytes=512L*1048576
                lines.add(uploadReadProbe(item,bytes,false))
                try { lines.add(uploadReadProbe(item,bytes,true)) } catch(e:Exception) { check(); lines.add("FileChannel unavailable: "+e.message) }
                var reference:String?=null
                for(profile in listOf(Triple(8,262144,false),Triple(8,524288,false),Triple(8,1048576,false),Triple(12,1048576,false),Triple(8,1048576,true))) {
                    check()
                    val result=try { uploadOne(fast,dir,item,profile.first,true,bytes,profile.second,profile.third) }
                    catch(e:Exception) { check(); lines.add("PROFILE FAILED: "+profile+" "+e.message); continue }
                    val hash=result.substringAfter("Source SHA-256: ").substringBefore("\n")
                    require(reference==null || reference==hash) { "Sample changed between profiles" }
                    reference=hash;lines.add(result);passed++
                }
                require(passed==5) { "Not all diagnostic profiles verified" }
            } else {
                for(w in listOf(1,4,6,8)) { check(); lines.add(uploadOne(fast,dir,items.single(),w,true)); passed++ }
            }
            lines.add("PASS: "+passed+" verified "+if(benchmark) "profiles" else "files")
        } catch(e:Exception) { lines.add("INCOMPLETE / NOT PASS: "+android.util.Log.getStackTraceString(e).take(6000)) }
        finally { runCatching { connection.close() }; lines.add("Elapsed ms: "+(android.os.SystemClock.elapsedRealtime()-started)); saveReport(lines.joinToString("\n")) }
    }
    private fun uploadEnvironment():String {
        val battery=registerReceiver(null,android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp=battery?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE,-1) ?: -1
        val wifi=runCatching { (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).connectionInfo }.getOrNull()
        return "battery C="+(temp/10.0)+" WiFi MHz="+(wifi?.frequency ?: -1)+" RSSI="+(wifi?.rssi ?: -1)+" link Mbps="+(wifi?.linkSpeed ?: -1)
    }
    private fun uploadInput(uri:Uri,channel:Boolean):java.io.InputStream {
        if(!channel) return contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot open source")
        val fd=contentResolver.openFileDescriptor(uri,"r") ?: throw java.io.IOException("Cannot open descriptor")
        val stream=android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)
        try {
            val ch=stream.channel
            ch.position(0)
            return object:java.io.InputStream() {
                override fun read():Int { val b=ByteArray(1);return if(read(b,0,1)<0) -1 else b[0].toInt() and 255 }
                override fun read(b:ByteArray,off:Int,len:Int):Int=ch.read(java.nio.ByteBuffer.wrap(b,off,len))
                override fun close(){stream.close()}
            }
        } catch(e:Exception){stream.close();throw e}
    }
    private fun uploadReadProbe(item:UploadItem,size:Long,channel:Boolean):String {
        val b=ByteArray(1048576);val md=MessageDigest.getInstance("SHA-256")
        val t=System.nanoTime();var done=0L;var readNs=0L
        uploadInput(item.uri,channel).use { input ->
            while(done<size) {
                check();val start=System.nanoTime()
                val n=input.read(b,0,minOf(b.size.toLong(),size-done).toInt())
                readNs+=System.nanoTime()-start;require(n>0);md.update(b,0,n);done+=n
                if(done%(32L*1048576)==0L) tick("Read probe",done,size)
            }
        }
        val wall=System.nanoTime()-t
        return "READ ONLY channel="+channel+" bytes="+done+" read MiB/s="+String.format(java.util.Locale.US,"%.2f",done*1e9/readNs.coerceAtLeast(1)/1048576)+" wall ms="+wall/1000000+" SHA-256="+hex(md)
    }

    private fun uploadOne(ctx:CIFSContext,dir:String,item:UploadItem,workers:Int,sample:Boolean,sampleBytes:Long=64L*1048576,chunk:Int=262144,channel:Boolean=false,dynamic:Boolean=false,allocation:Long=0L,ram:ByteArray?=null,grow:Boolean=false,pace:Int=0,controlled:Boolean=false,adaptive:Boolean=false,orderedMiB:Int=0,verifyReaders:Int=4):String {
        val size=if(sample) minOf(item.size,sampleBytes) else item.size
        val parent=if(sample || item.parts.size==1) dir else uploadUrl(dir,item.parts.dropLast(1),true)
        val path=parent.trimEnd('/')+"/upload-"+java.util.UUID.randomUUID()+".partial"
        val md=MessageDigest.getInstance("SHA-256")
        val started=System.nanoTime()
        var owned=false
        try {
            SmbFile(path,ctx).use { temp ->
                temp.createNewFile(); owned=true
                val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
                val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                val buffers=List(workers){ByteArray(chunk)}
                val pending=arrayOfNulls<java.util.concurrent.Future<Int>>(workers)
                val free=java.util.concurrent.LinkedBlockingQueue<Int>()
                repeat(workers){free.add(it)}
                val segments=mutableListOf<String>()
                var segmentBytes=0L;var segmentStart=0L;var allocationNs=0L
                var slowSegments=0
                var barrierCount=0L;var barrierNs=0L
                var windowMiB=if(orderedMiB<0) 4 else orderedMiB
                var windowStart=0L;var trialStart=0L;var trialTime=0L;var baselineRate=0.0;var locked=false
                var bestWindow=4;var bestRate=0.0;var windowSlow=0;var retried=false;var goodStreak=0
                val windowLog=mutableListOf<String>()
                var slowStreak=0;var resets=0;var resetAt=0L;var recoveryNs=0L
                var recoveryBase:BaseContext?=null
                var recoveryFile:SmbFile?=null
                var recoveryAnchor:ByteArray?=null
                var recoveryOffset=0L
                fun recordSegment(done:Long,now:Long) {
                    val delta=done-segmentBytes
                    if(delta<=0) return
                    val speed=delta*1e9/(now-segmentStart).coerceAtLeast(1)/1048576
                    val slow=delta>=64L*1048576 && speed<15.0
                    if(slow) {slowSegments++;slowStreak++} else slowStreak=0
                    segments.add("Completed "+done+" bytes: "+String.format(java.util.Locale.US,"%.2f",speed)+" MiB/s"+if(slow) " | LOW THROUGHPUT" else "")
                    segmentBytes=done;segmentStart=now
                }
                var completed=0L
                var readNs=0L;var waitNs=0L;var shaNs=0L
                val writeNs=java.util.concurrent.atomic.AtomicLong(0)
                try {
                    val allocStart=System.nanoTime()
                    if(!grow) jcifs.smb.SmbRandomAccessFile(temp,"rw").use { it.setLength(if(allocation>0) allocation else size) }
                    allocationNs=System.nanoTime()-allocStart
                    segmentStart=System.nanoTime()
                    repeat(workers){handles.add(jcifs.smb.SmbRandomAccessFile(temp,"rw"))}
                    (if(ram==null) uploadInput(item.uri,channel) else object:java.io.InputStream(){ var offset=0;override fun read():Int {val v=ram[offset].toInt() and 255;offset=(offset+1)%ram.size;return v};override fun read(b:ByteArray,off:Int,len:Int):Int {val n=minOf(len,ram.size-offset);System.arraycopy(ram,offset,b,off,n);offset=(offset+n)%ram.size;return n} }).use { input ->
                        var pos=0L; var index=0; var tick=0L
                        val paceStart=System.nanoTime()
                        while(pos<size) {
                            check()
                            if(adaptive && slowStreak>=3 && resets<2 && pos-resetAt>=192L*1048576 && size-pos>=192L*1048576) {
                                val resetStart=System.nanoTime()
                                pending.indices.forEach { i -> completed+=(pending[i]?.get() ?: 0);pending[i]=null }
                                require(completed==pos) { "Recovery drain mismatch" }
                                val anchor=recoveryAnchor ?: error("Missing recovery anchor")
                                handles.forEach { it.close() };handles.clear()
                                recoveryFile?.close();recoveryFile=null
                                recoveryBase?.close();recoveryBase=null
                                check()
                                val props=Properties().apply {
                                    setProperty("jcifs.smb.client.minVersion","SMB202");setProperty("jcifs.smb.client.maxVersion","SMB311")
                                    setProperty("jcifs.smb.client.signingEnforced","true")
                                    setProperty("jcifs.smb.client.snd_buf_size","65536");setProperty("jcifs.smb.client.rcv_buf_size","65536")
                                    setProperty("jcifs.smb.client.responseTimeout","60000");setProperty("jcifs.smb.client.soTimeout","90000");setProperty("jcifs.smb.client.connTimeout","15000")
                                }
                                val fresh=BaseContext(PropertyConfiguration(props))
                                recoveryBase=fresh
                                val reopened=SmbFile(path,fresh.withCredentials(ctx.credentials))
                                recoveryFile=reopened
                                require(reopened.exists() && reopened.length()==size) { "Recovery partial missing or size changed" }
                                jcifs.smb.SmbRandomAccessFile(reopened,"r").use { h ->
                                    val probe=ByteArray(anchor.size);h.seek(recoveryOffset);h.readFully(probe,0,probe.size)
                                    require(probe.contentEquals(anchor)) { "Recovery anchor mismatch" }
                                }
                                repeat(workers){handles.add(jcifs.smb.SmbRandomAccessFile(reopened,"rw"))}
                                resets++;resetAt=pos;slowStreak=0
                                val elapsed=System.nanoTime()-resetStart;recoveryNs+=elapsed
                                segments.add("SMB RECOVERY "+resets+"/2 at "+pos+" bytes; anchor MATCH; ms="+elapsed/1000000+"; "+uploadEnvironment())
                                segmentBytes=completed;segmentStart=System.nanoTime()
                            }
                            val waitStart=System.nanoTime()
                            val slot=if(dynamic) { var available=free.poll(250,java.util.concurrent.TimeUnit.MILLISECONDS);while(available==null){check();available=free.poll(250,java.util.concurrent.TimeUnit.MILLISECONDS)};available } else index%workers
                            completed+=(pending[slot]?.get() ?: 0);pending[slot]=null;waitNs+=System.nanoTime()-waitStart
                            val b=buffers[slot]; val n=minOf(b.size.toLong(),size-pos).toInt()
                            val readStart=System.nanoTime();var got=0
                            while(got<n) { check(); val r=input.read(b,got,n-got); require(r>0) { "Source ended early" };got+=r }
                            readNs+=System.nanoTime()-readStart;val shaStart=System.nanoTime();md.update(b,0,n);shaNs+=System.nanoTime()-shaStart
                            if(pace>0) { val target=pos*1000000000L/(pace*1048576L); val remaining=target-(System.nanoTime()-paceStart);if(remaining>0) java.util.concurrent.TimeUnit.NANOSECONDS.sleep(remaining) }
                            val offset=pos
                            if(adaptive) { recoveryAnchor=b.copyOfRange(0,n);recoveryOffset=offset }
                            pending[slot]=pool.submit(java.util.concurrent.Callable { try { check();val h=handles[slot];val t=System.nanoTime();h.seek(offset);h.write(b,0,n);writeNs.addAndGet(System.nanoTime()-t);n } finally { if(dynamic) free.add(slot) } })
                            pos+=n;index++
                            if(windowMiB>0 && (pos-windowStart>=windowMiB*1048576L || pos==size)) {
                                val barrierStart=System.nanoTime()
                                pending.indices.forEach { i -> completed+=(pending[i]?.get() ?: 0);pending[i]=null }
                                require(completed==pos) { "Ordered window completion mismatch" }
                                val elapsed=System.nanoTime()-barrierStart
                                barrierNs+=elapsed;waitNs+=elapsed;barrierCount++
                                windowStart=pos
                                if(orderedMiB<0 && !locked) {
                                    val now=System.nanoTime()
                                    if(trialTime==0L && pos>=64L*1048576) {trialTime=now;trialStart=pos}
                                    val delta=pos-trialStart
                                    if(trialTime!=0L && delta>=256L*1048576 && size-pos>=256L*1048576) {
                                        val rate=delta*1e9/(now-trialTime).coerceAtLeast(1)/1048576
                                        val old=windowMiB
                                        if(retried) {
                                            if(rate<bestRate*1.05 || rate<15.0) windowMiB=2
                                            locked=true
                                        } else if(windowMiB==4) {
                                            baselineRate=rate;bestRate=rate;bestWindow=4;windowMiB=8
                                        } else {
                                            if(rate>=bestRate*1.05 && rate>=15.0){bestRate=rate;bestWindow=8}
                                            windowMiB=bestWindow;locked=true
                                        }
                                        windowSlow=0;goodStreak=0
                                        windowLog.add("WINDOW "+old+" MiB rate="+String.format(java.util.Locale.US,"%.2f",rate)+" -> "+windowMiB+" MiB at "+pos+" locked="+locked)
                                        trialStart=pos;trialTime=now
                                    }
                                }
                                if(orderedMiB<0 && windowMiB>2 && pos-segmentBytes>=64L*1048576) {
                                    val speed=(pos-segmentBytes)*1e9/(System.nanoTime()-segmentStart).coerceAtLeast(1)/1048576
                                    if(speed<15.0) windowSlow++ else windowSlow=0
                                    if(windowSlow>=2) {
                                        val fallback=if(windowMiB>4) 4 else 2
                                        windowLog.add("WINDOW fallback "+fallback+" MiB at "+pos+" rate="+speed+"; "+uploadEnvironment())
                                        windowMiB=fallback;locked=true;windowSlow=0;goodStreak=0
                                    }
                                }
                            }
                            if(completed-segmentBytes>=(if(controlled) 64L else 128L)*1048576) {
                                val nowNs=System.nanoTime()
                                val speed=(completed-segmentBytes)*1e9/(nowNs-segmentStart).coerceAtLeast(1)/1048576
                                if(orderedMiB<0 && locked && windowMiB==2 && !retried && completed==pos) {
                                    if(speed>=23.0) goodStreak++ else goodStreak=0
                                    if(goodStreak>=4 && size-pos>=512L*1048576) {
                                        retried=true;locked=false;bestRate=speed;windowMiB=4;trialStart=pos;trialTime=nowNs;windowSlow=0
                                        windowLog.add("WINDOW bounded retry 4 MiB at "+pos+"; "+uploadEnvironment())
                                    }
                                }
                                recordSegment(completed,nowNs)
                                if(orderedMiB<0 && segments.size%4==0) windowLog.add("ENV at "+completed+" bytes; "+uploadEnvironment())
                            }
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now-tick>=500){compactProgress("Upload "+workers+"W",completed,size,started);tick=now}
                        }
                        if(!sample) require(input.read()==-1) { "Source grew" }
                    }
                    val drain=System.nanoTime();pending.forEach { completed+=(it?.get() ?: 0) };waitNs+=System.nanoTime()-drain
                    require(completed==size)
                } finally {
                    pool.shutdown()
                    while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
                    var error:Exception?=null
                    handles.forEach { try{it.close()}catch(e:Exception){error=e} }
                    try{recoveryFile?.close()}catch(e:Exception){error=e}
                    try{recoveryBase?.close()}catch(e:Exception){error=e}
                    error?.let { throw it }
                }
                if(completed>segmentBytes) recordSegment(completed,System.nanoTime())
                if(allocation>size) jcifs.smb.SmbRandomAccessFile(temp,"rw").use { it.setLength(size) }
                val copyNs=System.nanoTime()-started
                val hash=hex(md)
                val verifyStart=System.nanoTime()
                val verifyMd=MessageDigest.getInstance("SHA-256")
                val verifyLog=mutableListOf<String>()
                var selectedReaders=if(verifyReaders==0) 8 else verifyReaders
                if(verifyReaders==0 && size>=512L*1048576) {
                    val probeSize=64L*1048576
                    var best=0.0
                    var expected:String?=null
                    for(r in listOf(8,10,12)) {
                        val probeMd=MessageDigest.getInstance("SHA-256")
                        val t=System.nanoTime()
                        verifyUploadPrefix(temp,size,probeSize,probeMd,r)
                        val rate=probeSize*1e9/(System.nanoTime()-t).coerceAtLeast(1)/1048576
                        val digest=hex(probeMd)
                        require(expected==null || expected==digest) { "Verify calibration hash mismatch" }
                        expected=digest
                        verifyLog.add("VERIFY PROBE "+r+"R rate="+String.format(java.util.Locale.US,"%.2f",rate)+" MiB/s")
                        if(rate>best*1.05){best=rate;selectedReaders=r}
                    }
                }
                val count=parallelCompactVerify(temp,size,verifyMd,selectedReaders)
                val nasHash=hex(verifyMd)
                val verifyNs=System.nanoTime()-verifyStart
                require(count==size && temp.length()==size && hash==nasHash) { "SHA-256 mismatch" }
                val current=uploadMeta(item.uri)
                require(current.size==item.size && current.modified==item.modified) { "Source metadata changed" }
                check()
                if(!sample) SmbFile(uploadUrl(dir,item.parts),ctx).use { final ->
                    require(!final.exists()) { "Destination exists" }
                    temp.renameTo(final,false);owned=false
                    require(final.exists() && final.length()==size) { "Publish not confirmed" }
                }
                fun rate(ns:Long)=String.format(java.util.Locale.US,"%.2f",size*1e9/ns.coerceAtLeast(1)/1048576)
                return item.parts.joinToString("/")+" | MATCH | bytes="+size+" | "+workers+"W/"+selectedReaders+"R | buffer="+chunk+" | channel="+channel+" | dynamic="+dynamic+" | RAM="+(ram!=null)+" | grow="+grow+" | adaptive="+adaptive+" | ordered MiB="+orderedMiB+" | pace="+pace+" | write="+rate(copyNs)+" verify="+rate(verifyNs)+" combined="+rate(copyNs+verifyNs)+" MiB/s\nTiming ms: read="+readNs/1000000+" wait="+waitNs/1000000+" SHA="+shaNs/1000000+" aggregate writer="+writeNs.get()/1000000+" allocation="+allocationNs/1000000+"\nVerify readers: "+selectedReaders+"\n"+verifyLog.joinToString("\n")+"\nFinal window MiB: "+windowMiB+"\n"+windowLog.joinToString("\n")+"\nOrdered barriers: "+barrierCount+" barrier wait ms="+barrierNs/1000000+"\nSMB recoveries: "+resets+" recovery ms="+recoveryNs/1000000+"\nLow throughput segments (<15 MiB/s, >=64 MiB): "+slowSegments+"\n"+segments.joinToString("\n")+"\nSource SHA-256: "+hash+"\nNAS SHA-256: "+nasHash
            }
        } catch(e:Exception) { throw java.io.IOException("Upload incomplete: "+path,e) }
        finally {
            if(sample && owned) SmbFile(path,ctx).use { it.delete() }
        }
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
        source.text = "USB: " + (d.productName ?: d.deviceName)
        task {
            require(!UsbOperationService.snapshot.running && !UsbBackupService.snapshot.running) { "USB busy" }
            UsbRawDevice.open(usb,d).use { raw ->
                raw.init()
                val bytes = raw.capacityBytes
                runOnUiThread { source.text = "USB: " + (d.productName ?: d.deviceName) + "\n" + bytes + " bytes" }
            }
        }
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
                if (device != null) {
                    require(!UsbOperationService.snapshot.running && !UsbBackupService.snapshot.running) { "USB busy" }
                    val capacity = UsbRawDevice.open(usb,device).use { it.init(); it.capacityBytes }
                    if (capacity != size) {
                        require(size < capacity) { "NAS IMG larger than USB" }
                        val result = compactCompare(device,f,size,capacity,compareLevel)
                        check(); require(f.length()==size && f.lastModified()==modified) { "NAS file changed" }
                        saveReport(result); return@task
                    }
                }
                val a = if (device != null) hashUsb(device,size) else
                    contentResolver.openInputStream(uri!!)?.use { hashStream(it,size,"ต้นทาง") } ?: error("Cannot read source")
                require(a.first == size) { "Size mismatch" }
                val b = f.inputStream.use { hashStream(it,size,"NAS") }
                check()
                require(f.length() == size && f.lastModified() == modified) { "NAS file changed" }
                saveReport((if (a == b) "PASS" else "FAIL") + "\nBytes: $size\nSource: " + a.second + "\nNAS: " + b.second)
            }
        }
    }
    private fun verifyPrefix() {
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val path=remote ?: return show("เลือก IMG ปลายทางก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        task {
            require(!UsbOperationService.snapshot.running && !UsbBackupService.snapshot.running) { "USB busy" }
            require(usb.deviceList.values.any { it.deviceId==d.deviceId && it.deviceName==d.deviceName }) { "USB detached" }
            SmbFile(path,ctx).use { f ->
                val size=f.length(); val modified=f.lastModified()
                val usbHash=UsbRawDevice.open(usb,d).use { raw ->
                    raw.init()
                    val block=raw.blockSize
                    require(block==512 && size>0 && size<=raw.capacityBytes && size%block==0L) { "Unsupported prefix size or geometry" }
                    val md=MessageDigest.getInstance("SHA-256")
                    val buffer=ByteArray(65536)
                    var pos=0L; var last=0L
                    while(pos<size) {
                        check()
                        val n=minOf(buffer.size.toLong(),size-pos).toInt()
                        val bytes=if(n==buffer.size) buffer else ByteArray(n)
                        raw.blockDevice.read(pos/block,java.nio.ByteBuffer.wrap(bytes))
                        md.update(bytes,0,n); pos+=n
                        if(pos-last>=8388608 || pos==size) { tick("USB prefix",pos,size); last=pos }
                    }
                    hex(md)
                }
                val nas=f.inputStream.use { hashStream(it,size,"NAS whole IMG") }
                check()
                require(nas.first==size && f.length()==size && f.lastModified()==modified) { "NAS size or timestamp changed" }
                saveReport((if(usbHash==nas.second) "MATCH: WHOLE IMG / USB PREFIX" else "DIFFER: WHOLE IMG / USB PREFIX") +
                    "\nREAD ONLY\nNAS: $path\nBytes compared: $size\nUSB prefix SHA-256: $usbHash\nNAS whole IMG SHA-256: " + nas.second +
                    "\nUSB bytes beyond IMG not checked. Not a boot test. Modified compact layouts may legitimately differ.")
            }
        }
    }

    private fun compactCompare(d: android.hardware.usb.UsbDevice, f: SmbFile, size: Long, capacity: Long, level: Int): String {
        val log = StringBuilder("COMPACT CANDIDATE / READ ONLY\nUSB: $capacity bytes\nNAS: $size bytes\n")
        var differences = 0
        var incomplete = 0
        fun result(label: String, ok: Boolean) {
            log.append(if(ok) "MATCH: " else "DIFFER: ").append(label).append('\n')
            if(!ok) differences++
        }
        UsbRawDevice.open(usb,d).use { raw ->
            raw.init()
            require(raw.blockSize == 512 && raw.capacityBytes == capacity && size % 512 == 0L) { "Unsupported geometry" }
            val initialModified = f.lastModified()
            var img = jcifs.smb.SmbRandomAccessFile(f,"r")
            var retries = 0
            var cacheStart = -1L
            val chunkBytes = 65536
            val cache = ByteArray(chunkBytes)
            var cacheLength = 0
            val started = android.os.SystemClock.elapsedRealtime()
            var lastProgress = 0L
            fun progressRange(stage: String, done: Long, total: Long) {
                val now = android.os.SystemClock.elapsedRealtime()
                if(now-lastProgress<500 && done!=total) return
                lastProgress=now
                val seconds=(now-started).coerceAtLeast(1)/1000.0
                runOnUiThread { if(!isDestroyed) progress.text = "$stage: $done / $total bytes (" + (done.toDouble()*100/total).toInt() + "%) • " + "%.1f".format(done/seconds/1048576) + " MiB/s • " + seconds.toInt() + "s • retry $retries" }
            }
            try {
                fun readUsb(lba: Long, bytes: ByteArray) {
                    check(); require(lba >= 0 && lba <= capacity/512 - bytes.size/512)
                    raw.blockDevice.read(lba,java.nio.ByteBuffer.wrap(bytes))
                }
                fun readNasChunk(lba: Long, bytes: ByteArray) {
                    check(); require(lba >= 0 && lba <= size/512 - bytes.size/512)
                    val offset = lba*512
                    if(cacheStart>=0 && offset>=cacheStart && offset-cacheStart<=cacheLength-bytes.size) {
                        cache.copyInto(bytes,0,(offset-cacheStart).toInt(),(offset-cacheStart).toInt()+bytes.size)
                        return
                    }
                    val start = offset
                    val length = minOf(size-start,chunkBytes.toLong()).toInt()
                    require(bytes.size<=length) { "SMB chunk exceeds buffer: requested=${bytes.size}, available=$length, offset=$offset" }
                    cacheStart = -1L
                    cacheLength = 0
                    var failure: Exception? = null
                    for(attempt in 0..3) {
                        check()
                        try {
                            if(attempt>0) {
                                retries++
                                runCatching { img.close() }
                                Thread.sleep(500L*attempt)
                                check()
                                require(f.length()==size && f.lastModified()==initialModified) { "NAS file changed" }
                                img=jcifs.smb.SmbRandomAccessFile(f,"r")
                            }
                            img.seek(start); img.readFully(cache,0,length)
                            cacheStart=start; cacheLength=length
                            cache.copyInto(bytes,0,0,bytes.size)
                            return
                        } catch(e: Exception) { failure=e; check() }
                    }
                    throw java.io.IOException("SMB read failed at byte $offset after retries",failure)
                }
                fun readNas(lba: Long, bytes: ByteArray) {
                    require(bytes.size % 512 == 0 && lba >= 0 && lba <= size/512-bytes.size/512) { "NAS read outside image: LBA=$lba bytes=${bytes.size}" }
                    if(bytes.size<=chunkBytes) { readNasChunk(lba,bytes); return }
                    var copied=0
                    val scratch=ByteArray(chunkBytes)
                    while(copied<bytes.size) {
                        check()
                        val n=minOf(chunkBytes,bytes.size-copied)
                        val part=if(n==chunkBytes) scratch else ByteArray(n)
                        readNasChunk(lba+copied/512,part)
                        part.copyInto(bytes,copied,0,n)
                        copied+=n
                    }
                }
                fun u32(b: ByteArray,p: Int): Long = (0..3).fold(0L) { a,i -> a or ((b[p+i].toLong() and 255L) shl (8*i)) }
                fun parts(b: ByteArray, total: Long): List<Pair<Long,Long>> {
                    require((b[510].toInt() and 255)==85 && (b[511].toInt() and 255)==170) { "Invalid MBR" }
                    require(b.sliceArray(494..509).all { it==0.toByte() }) { "Unexpected P4" }
                    val p = (0..2).map { i ->
                        val at=446+i*16
                        require((b[at+4].toInt() and 255)==131) { "Unsupported partition type" }
                        val start=u32(b,at+8); val count=u32(b,at+12)
                        require(start>0 && count>0 && start<=total/512-count) { "Partition out of bounds" }
                        start to count
                    }
                    require(p.zipWithNext().all { (a,b) -> a.first+a.second<=b.first }) { "Overlapping partitions" }
                    return p
                }
                val a=ByteArray(512); val b=ByteArray(512)
                readUsb(0,a); readNas(0,b)
                val pa=parts(a,capacity); val pb=parts(b,size)
                require(pa.take(2)==pb.take(2) && pa[2].first==pb[2].first && pb[2].second<=pa[2].second) { "Not recognized compact layout" }
                result("MBR boot code",a.copyOfRange(0,446).contentEquals(b.copyOfRange(0,446)))
                log.append("P1/P2 geometry matches; P3 sectors: ").append(pa[2].second).append(" -> ").append(pb[2].second).append('\n')
                val pUsb=ByteArray(chunkBytes); val pNas=ByteArray(chunkBytes)
                for(i in 0..1) {
                    val (start,count)=pa[i]
                    val mdA=MessageDigest.getInstance("SHA-256"); val mdB=MessageDigest.getInstance("SHA-256")
                    val ranges=if(level==0) listOf(0L,count/2,count-1).distinct().map { it to 1L } else listOf(0L to count)
                    for((offset,length) in ranges) {
                        var pos=0L
                        while(pos<length) {
                            val n=minOf(chunkBytes/512L,length-pos).toInt()*512
                            val x=if(n==chunkBytes) pUsb else ByteArray(n); val y=if(n==chunkBytes) pNas else ByteArray(n)
                            readUsb(start+offset+pos,x); readNas(start+offset+pos,y)
                            mdA.update(x); mdB.update(y); pos+=n/512
                            progressRange("P"+(i+1),pos*512,length*512)
                        }
                    }
                    val ha=hex(mdA); val hb=hex(mdB)
                    result("P"+(i+1)+(if(level==0) " sampled" else " full SHA-256"),ha==hb)
                    log.append("USB: $ha\nNAS: $hb\n")
                }
                val x=ExtVolumeReader(512,::readUsb,pa[2].first,pa[2].first+pa[2].second-1)
                val y=ExtVolumeReader(512,::readNas,pb[2].first,pb[2].first+pb[2].second-1)
                result("P3 EXT filesystem type and block size",x.usage.fs==y.usage.fs && x.usage.blockSize==y.usage.blockSize)
                log.append("P3 EXT bytes: ").append(x.usage.sizeBytes).append(" -> ").append(y.usage.sizeBytes).append('\n')
                var p3RawMatch = false
                if(level==2 && pa[2].second==pb[2].second) {
                    val (start,count)=pa[2]
                    val ha=MessageDigest.getInstance("SHA-256")
                    val hb=MessageDigest.getInstance("SHA-256")
                    var pos=0L
                    val usbChunk=ByteArray(65536); val nasChunk=ByteArray(65536)
                    while(pos<count) {
                        check()
                        val n=minOf(chunkBytes/512L,count-pos).toInt()*512
                        val aa=if(n==65536) usbChunk else ByteArray(n); val bb=if(n==65536) nasChunk else ByteArray(n)
                        readUsb(start+pos,aa); readNas(start+pos,bb)
                        ha.update(aa); hb.update(bb); pos+=n/512
                        progressRange("P3 full SHA-256",pos*512,count*512)
                    }
                    val aHash=hex(ha); val bHash=hex(hb)
                    p3RawMatch=aHash==bHash
                    result("P3 full SHA-256",p3RawMatch)
                    log.append("USB: $aHash\nNAS: $bHash\n")
                    if(p3RawMatch) log.append("P3 file walk unnecessary: all partition bytes match\n")
                }
                if(level==2 && !p3RawMatch) {
                    require(x.usage.warning.isBlank() && y.usage.warning.isBlank()) { "EXT warnings; file audit not reliable" }
                    var files=0
                    fun walk(ix: Long,iy: Long,path: String,depth: Int) {
                        check(); require(depth<=8 && files<2000) { "Audit limit" }
                        val lx=x.list(ix); val ly=y.list(iy)
                        require(lx.size<600 && ly.size<600) { "Directory listing limit" }
                        val mx=lx.associateBy { it.name }; val my=ly.associateBy { it.name }
                        result("P3 directory $path",mx.keys==my.keys)
                        for(n in mx.keys.intersect(my.keys).sorted()) {
                            val ex=mx.getValue(n); val ey=my.getValue(n)
                            if(ex.directory && ey.directory) walk(ex.inode,ey.inode,"$path/$n",depth+1)
                            else if(!ex.directory && !ey.directory) {
                                files++; require(files<=2000)
                                try {
                                    val hx=x.fileSha256(ex.inode,check=::check)
                                    val hy=y.fileSha256(ey.inode,check=::check)
                                    result("$path/$n",ex.size==ey.size && hx==hy)
                                } catch(err: Exception) { check(); incomplete++; log.append("SKIP: $path/$n: ").append(err.message).append('\n') }
                            } else result("$path/$n type",false)
                        }
                    }
                    walk(2,2,"P3",0)
                    log.append("P3 files attempted: $files\n")
                }
                log.append("SMB read retries: $retries\n")
            } finally { runCatching { img.close() } }
        }
        log.append("Differences: $differences; skipped: $incomplete\n")
        log.append(if(differences>0) "DIFFERENCES FOUND" else if(incomplete>0) "PARTIAL MATCH / INCOMPLETE" else "MATCH IN CHECKED SCOPE ONLY")
        log.append("\nNot a whole-image SHA match or boot test. P1 config file not separately parsed.")
        return log.toString()
    }

    private data class PrefixPlan(val capacity: Long,val bytes: Long,val mbr: ByteArray)
    private fun prefixPlan(d: android.hardware.usb.UsbDevice): PrefixPlan {
        require(!UsbOperationService.snapshot.running && !UsbBackupService.snapshot.running) { "USB busy" }
        require(usb.deviceList.values.any { it.deviceId==d.deviceId && it.deviceName==d.deviceName }) { "USB detached" }
        return UsbRawDevice.open(usb,d).use { raw ->
            raw.init()
            val cap=raw.capacityBytes
            require(raw.blockSize==512 && cap%512==0L) { "Only 512-byte MBR disks supported" }
            val m=ByteArray(512)
            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
            fun u32(p:Int):Long=(0..3).fold(0L){ a,i -> a or ((m[p+i].toLong() and 255L) shl (8*i)) }
            require((m[510].toInt() and 255)==85 && (m[511].toInt() and 255)==170) { "Invalid MBR" }
            require(m.sliceArray(494..509).all { it==0.toByte() }) { "P4 present; use Full Raw" }
            var end=1L
            for(i in 0..2) {
                val p=446+i*16
                require((m[p+4].toInt() and 255)==131) { "Unsupported partition type; use Full Raw" }
                val start=u32(p+8); val count=u32(p+12)
                require(start>=end && count>0 && start<=cap/512-count) { "Invalid partition geometry" }
                end=start+count
            }
            require(end*512<cap) { "No trailing space to trim; use Full Raw" }
            PrefixPlan(cap,end*512,m)
        }
    }
    private data class ArcIdentity(val config:String,val stem:String,val summary:String)
    private fun readIdentity(d:android.hardware.usb.UsbDevice):ArcIdentity {
        require(!UsbOperationService.snapshot.running && !UsbBackupService.snapshot.running) { "USB busy" }
        require(usb.deviceList.values.any { it.deviceId==d.deviceId && it.deviceName==d.deviceName }) { "USB detached" }
        return BootDiskReader.open(usb,d).use { reader ->
            reader.scan()
            val entry=reader.list(1,null).singleOrNull { !it.directory && it.name.equals("user-config.yml",true) }
                ?: error("P1/user-config.yml not uniquely found")
            require(entry.size in 1L..131072L) { "Config size unsupported" }
            val config=reader.readText(1,entry,131072)
            require(config.isNotBlank()) { "Empty config" }
            val values=mutableMapOf<String,String>()
            var section=""
            for(line in config.lineSequence()) {
                val m=Regex("^( *)([A-Za-z0-9_-]+):[ \\t]*(.*)$").matchEntire(line) ?: continue
                val indent=m.groupValues[1].length
                val key=m.groupValues[2]
                val value=m.groupValues[3].trim().trim('"','\'')
                if(indent==0) section=key
                val path=if(indent==0) key else if(indent==2) "$section.$key" else continue
                if(path in setOf("arc.version","arc.builddone","arc.confdone","model","dsmfullver","buildnum","smallnum","zimage-hash","ramdisk-hash","addons.blockupdate")) {
                    require(!values.containsKey(path)) { "Duplicate identity field" }
                    values[path]=value
                }
            }
            fun version(key:String)=values[key]?.takeIf { it.matches(Regex("[0-9]+([.][0-9]+){1,3}")) } ?: "UNKNOWN"
            fun number(key:String)=values[key]?.takeIf { it.matches(Regex("[0-9]{1,12}")) } ?: "UNKNOWN"
            val arc=version("arc.version")
            val dsm=version("dsmfullver")
            val model=values["model"]?.takeIf { it.matches(Regex("[A-Za-z0-9+_-]{1,32}")) } ?: "UNKNOWN"
            val build=number("buildnum")
            val small=number("smallnum")
            val state=when {
                values["arc.confdone"]=="false" -> "NOT_CONFIGURED"
                values["arc.builddone"]=="false" -> "NOT_BUILT"
                values["arc.builddone"]=="true" && values["arc.confdone"]=="true" -> "BUILT"
                else -> "BUILD_UNKNOWN"
            }
            fun hashPresent(key:String)=values[key]?.matches(Regex("[a-fA-F0-9]{64}"))==true
            val stem="ARC"+arc.replace(".","")+"_"+model.replace("+","plus")+"_DSM"+dsm.replace(".","")+"_"+build+"_S"+small+"_"+state
            val summary="Source: P1/user-config.yml\nArc: $arc\nModel: $model\nDSM: $dsm\nBuild: $build\nSmallnum: $small (config only)\nState: $state (config flags only)\nKernel hash present: "+hashPresent("zimage-hash")+"\nRamdisk hash present: "+hashPresent("ramdisk-hash")+"\nblockupdate listed: "+values.containsKey("addons.blockupdate")+"\nBoot files not verified; not a boot test."
            ArcIdentity(config,stem,summary)
        }
    }

    private fun compactBackupDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        val dir=folder
        if(dir==rootUrl || dir.isEmpty()) return show("เลือกโฟลเดอร์แชร์ก่อน")
        task {
            val plan=prefixPlan(d)
            val identity=readIdentity(d)
            runOnUiThread {
                if(isDestroyed) return@runOnUiThread
                val panel=LinearLayout(this).apply {
                    orientation=LinearLayout.VERTICAL
                    val pad=(16*resources.displayMetrics.density).toInt()
                    setPadding(pad,0,pad,pad)
                }
                val input=EditText(this).apply {
                    inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    maxLines=3
                    setText(identity.stem+"_"+java.text.SimpleDateFormat("yyyyMMdd_HHmmss",java.util.Locale.US).format(java.util.Date())+".img")
                }
                panel.addView(TextView(this).apply { text="ชื่อ IMG (แก้ไขได้)" })
                panel.addView(input)
                val txt=TextView(this).apply { textSize=13f }
                panel.addView(txt)
                fun updateTxt() {
                    val n=input.text.toString().trim()
                    txt.text="TXT: "+if(n.endsWith(".img",true)) n.dropLast(4)+".txt" else "กรุณาระบุชื่อ .img"
                }
                input.addTextChangedListener(object:android.text.TextWatcher {
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { updateTxt() }
                    override fun afterTextChanged(s:android.text.Editable?) {}
                })
                updateTxt()
                panel.addView(TextView(this).apply {
                    text="USB READ ONLY • IMG "+plan.bytes+" bytes\nตัดข้อมูลหลัง P3 • TXT มีข้อมูลลับ เก็บในโฟลเดอร์ส่วนตัว"
                    textSize=13f
                })
                panel.addView(Button(this).apply {
                    text="ดูรายละเอียด Config / NAS"
                    setOnClickListener {
                        AlertDialog.Builder(this@SmbNasActivity).setTitle("รายละเอียด • READ ONLY")
                            .setMessage(identity.summary+"\n\nUSB: "+plan.capacity+" bytes\nIMG: "+plan.bytes+" bytes\nNAS: "+dir+"\nไม่ย่อพาร์ทิชัน • ตรวจ SHA-256 ทั้ง IMG และ TXT • ไม่เขียนทับ")
                            .setPositiveButton("ปิด",null).show()
                    }
                })
                val modes=android.widget.RadioGroup(this).apply { orientation=android.widget.RadioGroup.VERTICAL }
                val choices=listOf("เร็วสูง 8 Writers / 4 Readers","ลดภาระ 6 Writers / 4 Readers","ระบบเดิม Sequential")
                choices.forEachIndexed { i,label ->
                    modes.addView(android.widget.RadioButton(this).apply { id=100+i; text=label })
                }
                modes.check(100)
                panel.addView(modes)
                val scroll=ScrollView(this).apply { addView(panel) }
                val dialog=AlertDialog.Builder(this).setTitle("สร้าง Compact IMG + TXT")
                    .setView(scroll).setNegativeButton("ยกเลิก",null)
                    .setPositiveButton("สร้างและตรวจสอบ",null).create()
                dialog.setOnShowListener {
                    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val name=input.text.toString().trim()
                        if(!name.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*[.]img",RegexOption.IGNORE_CASE))) {
                            input.error="ชื่อไฟล์ไม่ถูกต้อง"
                        } else {
                            dialog.dismiss()
                            val workers=when(modes.checkedRadioButtonId){100->8;101->6;else->0}
                            task { compactBackup(ctx,d,dir,name,plan,identity,workers) }
                        }
                    }
                }
                dialog.show()
            }
        }
    }
    private fun compactBackup(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,name:String,plan:PrefixPlan,identity:ArcIdentity,workers:Int=0) {
        if(workers>0) {
            val props=Properties().apply {
                setProperty("jcifs.smb.client.minVersion","SMB202")
                setProperty("jcifs.smb.client.maxVersion","SMB311")
                setProperty("jcifs.smb.client.signingEnforced","true")
                setProperty("jcifs.smb.client.responseTimeout","60000")
                setProperty("jcifs.smb.client.soTimeout","90000")
                setProperty("jcifs.smb.client.connTimeout","15000")
                setProperty("jcifs.smb.client.snd_buf_size","65536")
                setProperty("jcifs.smb.client.rcv_buf_size","65536")
            }
            val connection=BaseContext(PropertyConfiguration(props))
            try { compactBackupEngine(connection.withCredentials(ctx.credentials),d,dir,name,plan,identity,workers) }
            finally { runCatching { connection.close() } }
        } else compactBackupEngine(ctx,d,dir,name,plan,identity,0)
    }
    private fun compactBackupEngine(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,name:String,plan:PrefixPlan,identity:ArcIdentity,workers:Int) {
        val jobStarted=android.os.SystemClock.elapsedRealtime()
        val current=prefixPlan(d)
        require(readIdentity(d).config==identity.config) { "Config changed" }
        require(current.capacity==plan.capacity && current.bytes==plan.bytes && current.mbr.contentEquals(plan.mbr)) { "USB layout changed" }
        val base=dir.trimEnd('/')+"/"
        val txtName=name.dropLast(4)+".txt"
        SmbFile(base+txtName,ctx).use { sidecar ->
        require(!sidecar.exists()) { "TXT exists; no overwrite" }
        SmbFile(base+name,ctx).use { final ->
            require(!final.exists()) { "Destination exists; no overwrite" }
            SmbFile(base+"usb-"+java.util.UUID.randomUUID()+".partial",ctx).use { temp ->
                temp.createNewFile()
                try {
                    val md=MessageDigest.getInstance("SHA-256")
                    val started=android.os.SystemClock.elapsedRealtime()
                    var usbNs=0L; var shaNs=0L; var writeNs=0L
                    val recoveryLog=mutableListOf<String>()
                    if(workers>0) parallelCompactWrite(temp,d,plan,identity,workers,md,recoveryLog)
                    else {
                    UsbRawDevice.open(usb,d).use { raw ->
                        raw.init()
                        require(raw.blockSize==512 && raw.capacityBytes==plan.capacity) { "USB geometry changed" }
                        val m=ByteArray(512)
                        raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
                        require(m.contentEquals(plan.mbr)) { "USB MBR changed" }
                        java.io.BufferedOutputStream(temp.outputStream,1024*1024).use { out ->
                            val buffer=ByteArray(262144)
                            var pos=0L; var last=0L
                            while(pos<plan.bytes) {
                                check()
                                val n=minOf(buffer.size.toLong(),plan.bytes-pos).toInt()
                                var t=System.nanoTime()
                                raw.blockDevice.read(pos/512,java.nio.ByteBuffer.wrap(buffer,0,n))
                                usbNs+=System.nanoTime()-t
                                if(pos==0L) require(buffer.copyOfRange(0,512).contentEquals(plan.mbr)) { "USB MBR changed" }
                                t=System.nanoTime(); md.update(buffer,0,n); shaNs+=System.nanoTime()-t
                                t=System.nanoTime(); out.write(buffer,0,n); writeNs+=System.nanoTime()-t; pos+=n
                                if(pos-last>=8388608 || pos==plan.bytes) {
                                    val sec=(android.os.SystemClock.elapsedRealtime()-started).coerceAtLeast(1)/1000.0
                                    val rate=pos/sec
                                    val msg="Backup: "+pos+" / "+plan.bytes+" ("+(pos*100/plan.bytes)+"%) • "+ "%.1f".format(rate/1048576)+" MiB/s • ETA "+((plan.bytes-pos)/rate).toLong()+"s"
                                    runOnUiThread { if(!isDestroyed) progress.text=msg }
                                    last=pos
                                }
                            }
                            val t=System.nanoTime(); out.flush(); writeNs+=System.nanoTime()-t
                        }
                    }
                    }
                    val sourceHash=hex(md)
                    val copyMs=android.os.SystemClock.elapsedRealtime()-started
                    val verifyStarted=android.os.SystemClock.elapsedRealtime()
                    val verifyMd=MessageDigest.getInstance("SHA-256")
                    var verifyReadNs=0L; var verifyShaNs=0L; var verifiedBytes=0L; var lastUi=0L
                    if(workers>0) verifiedBytes=parallelCompactVerify(temp,plan.bytes,verifyMd)
                    else {
                    temp.inputStream.use { input ->
                        val buffer=ByteArray(1024*1024)
                        while(true) {
                            check()
                            var t=System.nanoTime()
                            val n=input.read(buffer)
                            verifyReadNs+=System.nanoTime()-t
                            if(n<0) break
                            require(n>0) { "SMB read made no progress" }
                            t=System.nanoTime(); verifyMd.update(buffer,0,n); verifyShaNs+=System.nanoTime()-t
                            verifiedBytes+=n
                            require(verifiedBytes<=plan.bytes) { "NAS size exceeds expected" }
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now-lastUi>=500 || verifiedBytes==plan.bytes) {
                                val rate=verifiedBytes/((now-verifyStarted).coerceAtLeast(1)/1000.0)
                                val msg="Verify NAS: "+verifiedBytes+" / "+plan.bytes+" ("+(verifiedBytes*100/plan.bytes)+"%) • "+"%.1f".format(rate/1048576)+" MiB/s • ETA "+((plan.bytes-verifiedBytes)/rate).toLong()+"s"
                                runOnUiThread { if(!isDestroyed) progress.text=msg }
                                lastUi=now
                            }
                        }
                    }
                    }
                    val verified=verifiedBytes to hex(verifyMd)
                    val verifyMs=android.os.SystemClock.elapsedRealtime()-verifyStarted
                    val timings=if(workers>0) "Mode: "+workers+" Writers / 4 Readers; SMB signing enforced; USB buffer 256 KiB per writer; verify 1 MiB per reader\nPerformance (ms): copy wall="+copyMs+"; verify wall="+verifyMs+"; preflight through verify="+(android.os.SystemClock.elapsedRealtime()-jobStarted)+"\nUSB recoveries: "+recoveryLog.size+"\n"+recoveryLog.joinToString("\n") else "Mode: Sequential legacy\nPerformance (ms): USB read="+usbNs/1000000+"; source SHA="+shaNs/1000000+"; SMB buffered write/flush="+writeNs/1000000+"; copy wall="+copyMs+"; NAS read="+verifyReadNs/1000000+"; verify SHA="+verifyShaNs/1000000+"; verify wall="+verifyMs+"; preflight through verify="+(android.os.SystemClock.elapsedRealtime()-jobStarted)+"\nBuffers: USB 256 KiB / SMB write 1 MiB / verify 1 MiB"
                    check()
                    require(verified.first==plan.bytes && verified.second==sourceHash && temp.length()==plan.bytes) { "SHA-256 or size mismatch" }
                    require(!final.exists()) { "Destination exists; no overwrite" }
                    require(readIdentity(d).config==identity.config) { "Config changed during backup" }
                    val details="USB Image Writer v0.2.81.3\n"+java.util.Date()+"\n"+identity.summary+"\nIMG: "+name+"\nBytes: "+plan.bytes+"\nUSB SHA-256: "+sourceHash+"\nNAS SHA-256: "+verified.second+"\nTrailing bytes omitted: "+(plan.capacity-plan.bytes)+"\n"+timings+"\nSENSITIVE CONFIG — PRIVATE\n\n"+identity.config
                    val bytes=details.toByteArray(Charsets.UTF_8)
                    SmbFile(base+"report-"+java.util.UUID.randomUUID()+".partial",ctx).use { reportTemp ->
                        reportTemp.createNewFile()
                        reportTemp.outputStream.use { it.write(bytes) }
                        val reportHash=reportTemp.inputStream.use { hashStream(it,bytes.size.toLong(),"Verify TXT") }
                        require(reportHash.first==bytes.size.toLong() && reportHash.second==hex(MessageDigest.getInstance("SHA-256").apply { update(bytes) })) { "TXT verify failed" }
                        check(); require(!sidecar.exists() && !final.exists()) { "Destination exists" }
                        temp.renameTo(final,false)
                        require(final.exists() && final.length()==plan.bytes) { "Publish not confirmed" }
                        reportTemp.renameTo(sidecar,false)
                        require(sidecar.exists() && sidecar.length()==bytes.size.toLong()) { "TXT publish not confirmed" }
                    }
                    saveReport("PASS DIRECT COMPACT PREFIX BACKUP + TXT\nTXT: "+sidecar.path+"\n"+identity.summary+"\n\nUSB READ ONLY\nNAS: "+final.path+"\nUSB capacity: "+plan.capacity+"\nIMG bytes: "+plan.bytes+"\nSource SHA-256: "+sourceHash+"\nNAS SHA-256: "+verified.second+"\nTrailing bytes omitted: "+(plan.capacity-plan.bytes)+"\n"+timings+"\nTotal job ms: "+(android.os.SystemClock.elapsedRealtime()-jobStarted)+"\nNo partition resize. Not a boot test.")
                } catch(e:Exception) {
                    throw java.io.IOException("Backup incomplete; check partial or final path before retry: "+temp.path+" / "+final.path,e)
                }
            }
        }
        }
    }



    private fun parallelCompactWrite(file:SmbFile,d:android.hardware.usb.UsbDevice,plan:PrefixPlan,identity:ArcIdentity,workers:Int,md:MessageDigest,recoveryLog:MutableList<String>) {
        require(workers==6 || workers==8)
        val started=System.nanoTime()
        val chunk=262144
        val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
        val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
        val buffers=List(workers){ByteArray(chunk)}
        val pending=arrayOfNulls<java.util.concurrent.Future<Int>>(workers)
        var raw:UsbRawDevice?=null
        var attempts=0
        var completed=0L; var lba=0L; var phase="NAS allocation"
        try {
            check()
            jcifs.smb.SmbRandomAccessFile(file,"rw").use { it.setLength(plan.bytes) }
            repeat(workers){handles.add(jcifs.smb.SmbRandomAccessFile(file,"rw"))}
            phase="USB open/init"
            fun openChecked():UsbRawDevice {
                check()
                val attached=usb.deviceList[d.deviceName] ?: throw java.io.IOException("Original USB detached; reattach and restart")
                require(attached.deviceId==d.deviceId && attached.vendorId==d.vendorId && attached.productId==d.productId) { "USB identity changed" }
                val candidate=UsbRawDevice.open(usb,attached)
                try {
                    candidate.init()
                    require(candidate.blockSize==512 && candidate.capacityBytes==plan.capacity) { "USB geometry changed" }
                    val m=ByteArray(512)
                    candidate.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
                    require(m.contentEquals(plan.mbr)) { "USB MBR changed" }
                    return candidate
                } catch(e:Exception) { candidate.close(); throw e }
            }
            raw=openChecked()
            val m=plan.mbr
            val anchor=ByteArray(262144)
            raw!!.blockDevice.read(0,java.nio.ByteBuffer.wrap(anchor))
            require(anchor.copyOfRange(0,512).contentEquals(m)) { "USB bulk MBR mismatch" }
            run {
                var pos=0L; var index=0; var tick=0L
                while(pos<plan.bytes) {
                    check()
                    val slot=index%workers
                    phase="NAS writer wait"
                    completed+=(pending[slot]?.get() ?: 0)
                    pending[slot]=null
                    val b=buffers[slot]; val n=minOf(chunk.toLong(),plan.bytes-pos).toInt()
                    phase="USB read"; lba=pos/512
                    while(true) {
                        try {
                            raw!!.blockDevice.read(lba,java.nio.ByteBuffer.wrap(b,0,n))
                            break
                        } catch(e:java.io.IOException) {
                            check()
                            if(attempts>=3) throw java.io.IOException("USB recovery limit at LBA="+lba,e)
                            attempts++
                            phase="USB recovery drain"
                            pending.indices.forEach { i -> completed+=(pending[i]?.get() ?: 0); pending[i]=null }
                            raw?.close(); raw=null
                            val msg="USB recovery "+attempts+"/3 at LBA "+lba
                            runOnUiThread { if(!isDestroyed) progress.text=msg }
                            Thread.sleep(750)
                            check()
                            phase="USB recovery identity"
                            require(readIdentity(d).config==identity.config) { "USB config changed during recovery" }
                            raw=openChecked()
                            val probe=ByteArray(anchor.size)
                            raw!!.blockDevice.read(0,java.nio.ByteBuffer.wrap(probe))
                            require(probe.contentEquals(anchor)) { "USB anchor changed during recovery" }
                            phase="USB read"
                            recoveryLog.add("Reopened USB session at LBA="+lba+" attempt="+attempts+" cause="+(e.message ?: "IOException"))
                        }
                    }
                    if(pos==0L) require(b.copyOfRange(0,512).contentEquals(m)) { "USB bulk MBR mismatch" }
                    md.update(b,0,n)
                    val offset=pos
                    phase="NAS dispatch"
                    pending[slot]=pool.submit(java.util.concurrent.Callable {
                        check(); val h=handles[slot]; h.seek(offset); h.write(b,0,n); n
                    })
                    pos+=n; index++
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(now-tick>=500) { compactProgress("Backup "+workers+"W",completed,plan.bytes,started); tick=now }
                }
                phase="NAS final writer wait"
                pending.forEach { completed+=(it?.get() ?: 0) }
                require(completed==plan.bytes) { "Write count mismatch" }
                phase="USB final MBR"; lba=0
                val finalMbr=ByteArray(512)
                raw!!.blockDevice.read(0,java.nio.ByteBuffer.wrap(finalMbr))
                require(finalMbr.contentEquals(plan.mbr)) { "USB MBR changed during backup" }
            }
        } catch(e:Exception) { throw java.io.IOException("Parallel backup stage="+phase+" last USB LBA="+lba,e) }
        finally {
            raw?.close()
            pool.shutdown()
            while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
            var error:Exception?=null
            handles.forEach { try { it.close() } catch(e:Exception){error=e} }
            error?.let { throw it }
        }
        compactProgress("Backup "+workers+"W",completed,plan.bytes,started)
    }

    private fun parallelCompactVerify(file:SmbFile,size:Long,md:MessageDigest,readers:Int=4,chunk:Int=1048576):Long {
        val started=System.nanoTime()
        require(file.length()==size) { "NAS size mismatch before verify" }
        require(readers in 1..12 && chunk in 262144..1048576)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(readers)
        val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
        val buffers=List(readers){ByteArray(chunk)}
        var pos=0L; var tick=0L
        try {
            repeat(readers){handles.add(jcifs.smb.SmbRandomAccessFile(file,"r"))}
            while(pos<size) {
                check()
                val batch=mutableListOf<Pair<Int,java.util.concurrent.Future<Boolean>>>()
                var next=pos
                for(slot in 0 until readers) {
                    if(next>=size) break
                    val offset=next; val n=minOf(chunk.toLong(),size-next).toInt()
                    batch.add(n to pool.submit(java.util.concurrent.Callable {
                        check(); val h=handles[slot]; h.seek(offset); h.readFully(buffers[slot],0,n); true
                    }))
                    next+=n
                }
                for((slot,entry) in batch.withIndex()) {
                    entry.second.get(); md.update(buffers[slot],0,entry.first); pos+=entry.first
                }
                val now=android.os.SystemClock.elapsedRealtime()
                if(now-tick>=500 || pos==size){compactProgress("Verify "+readers+"R",pos,size,started);tick=now}
            }
        } catch(e:Exception){throw java.io.IOException("Parallel verify failed at ordered byte "+pos,e)}
        finally {
            pool.shutdown()
            while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
            var error:Exception?=null
            handles.forEach { try { it.close() } catch(e:Exception){error=e} }
            error?.let { throw it }
        }
        require(file.length()==size) { "NAS size changed during verify" }
        return pos
    }

    private fun verifyUploadPrefix(file:SmbFile,fullSize:Long,limit:Long,md:MessageDigest,readers:Int,chunk:Int=1048576) {
        require(file.length()==fullSize && limit<=fullSize)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(readers)
        val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
        val buffers=List(readers){ByteArray(chunk)}
        var pos=0L
        try {
            repeat(readers){handles.add(jcifs.smb.SmbRandomAccessFile(file,"r"))}
            while(pos<limit) {
                check()
                var next=pos
                val batch=mutableListOf<Pair<Int,java.util.concurrent.Future<Boolean>>>()
                for(slot in 0 until readers) {
                    if(next>=limit) break
                    val offset=next;val n=minOf(chunk.toLong(),limit-next).toInt()
                    batch.add(n to pool.submit(java.util.concurrent.Callable {check();handles[slot].seek(offset);handles[slot].readFully(buffers[slot],0,n);true}))
                    next+=n
                }
                for((slot,entry) in batch.withIndex()){entry.second.get();md.update(buffers[slot],0,entry.first);pos+=entry.first}
            }
        } finally {
            pool.shutdown()
            while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) {}
            var error:Exception?=null
            handles.forEach{try{it.close()}catch(e:Exception){error=e}}
            error?.let{throw it}
        }
        require(pos==limit && file.length()==fullSize)
    }

    private fun compactProgress(label:String,done:Long,total:Long,started:Long) {
        val seconds=((System.nanoTime()-started)/1e9).coerceAtLeast(0.001)
        val rate=done/seconds
        val eta=if(rate>0) ((total-done)/rate).toLong().toString()+"s" else "--"
        val msg=label+": "+done+" / "+total+" ("+(done*100/total)+"%) • "+String.format(java.util.Locale.US,"%.2f",rate/1048576)+" MiB/s • ETA "+eta
        runOnUiThread { if(!isDestroyed) progress.text=msg }
    }

    private fun benchmarkDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        AlertDialog.Builder(this).setTitle("Performance Benchmark • USB READ ONLY")
            .setItems(arrayOf("1 นาที","3 นาที","5 นาที (แนะนำ)","10 นาที")) { _,i ->
                task { benchmark(ctx,d,dir,intArrayOf(1,3,5,10)[i]) }
            }.setNegativeButton("ยกเลิก",null).show()
    }

    private fun benchmark(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,minutes:Int) {
        val plan=prefixPlan(d)
        val start=android.os.SystemClock.elapsedRealtime()
        val deadline=start+minutes*60000L
        val reportLines=mutableListOf("PERFORMANCE BENCHMARK • SAMPLE ONLY / NOT A BACKUP","USB READ ONLY","Target minutes: "+minutes,"Full IMG bytes: "+plan.bytes)
        fun active()=!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline
        fun rate(n:Long,ns:Long)=if(ns>0) n*1e9/ns/1048576 else 0.0
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        var best=0.0; var bestLabel="NONE"; var completed=0
        val profiles=listOf(65536 to 65536,131072 to 131072,262144 to 1048576,524288 to 1048576,1048576 to 1048576,1048576 to 2097152)
        try {
            UsbRawDevice.open(usb,d).use { raw ->
                raw.init()
                require(raw.blockSize==512 && raw.capacityBytes==plan.capacity)
                for((index,profile) in profiles.withIndex()) {
                    if(!active()) break
                    val (chunk,writeBuffer)=profile
                    val label="USB "+chunk/1024+" KiB / SMB "+writeBuffer/1024+" KiB"
                    val sampleLimit=minOf(plan.bytes,64L*1024*1024)
                    val slotEnd=minOf(deadline,android.os.SystemClock.elapsedRealtime()+((deadline-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)/(profiles.size-index)))
                    val path=dir.trimEnd('/')+"/benchmark-"+java.util.UUID.randomUUID()+".partial"
                    var owned=false
                    var nBytes=0L; var readNs=0L; var shaNs=0L; var writeNs=0L; var copyNs=0L
                    var checked=0L; var verifyReadNs=0L; var verifyShaNs=0L; var verifyNs=0L
                    var result="INCOMPLETE"
                    val buffer=ByteArray(chunk)
                    val md=MessageDigest.getInstance("SHA-256")
                    try {
                        SmbFile(path,ctx).use { temp ->
                            temp.createNewFile(); owned=true
                            val copyStart=System.nanoTime()
                            java.io.BufferedOutputStream(temp.outputStream,writeBuffer).use { out ->
                                while(nBytes<sampleLimit && active() && android.os.SystemClock.elapsedRealtime()<slotEnd-((slotEnd-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)/3)) {
                                    val n=minOf(chunk.toLong(),sampleLimit-nBytes).toInt()
                                    var t=System.nanoTime()
                                    raw.blockDevice.read(nBytes/512,java.nio.ByteBuffer.wrap(buffer,0,n))
                                    readNs+=System.nanoTime()-t
                                    t=System.nanoTime(); md.update(buffer,0,n); shaNs+=System.nanoTime()-t
                                    t=System.nanoTime(); out.write(buffer,0,n); writeNs+=System.nanoTime()-t
                                    nBytes+=n
                                    if(nBytes>=8L*1024*1024 && android.os.SystemClock.elapsedRealtime()>=start+(slotEnd-start)*2/3) break
                                }
                                val t=System.nanoTime(); out.flush(); writeNs+=System.nanoTime()-t
                            }
                            copyNs=System.nanoTime()-copyStart
                            val sourceHash=hex(md)
                            val verifyStart=System.nanoTime()
                            val verifyMd=MessageDigest.getInstance("SHA-256")
                            val rb=ByteArray(1024*1024)
                            if(nBytes>0 && active()) temp.inputStream.use { input ->
                                while(active() && android.os.SystemClock.elapsedRealtime()<slotEnd && checked<nBytes) {
                                    var t=System.nanoTime()
                                    val n=input.read(rb,0,minOf(rb.size.toLong(),nBytes-checked).toInt())
                                    verifyReadNs+=System.nanoTime()-t
                                    if(n<0) break
                                    require(n>0)
                                    t=System.nanoTime(); verifyMd.update(rb,0,n); verifyShaNs+=System.nanoTime()-t
                                    checked+=n
                                }
                            }
                            verifyNs=System.nanoTime()-verifyStart
                            if(nBytes>0 && checked==nBytes) {
                                result=if(hex(verifyMd)==sourceHash && temp.length()==nBytes) "MATCH" else "MISMATCH"
                            }
                        }
                    } catch(e:Exception) {
                        result="ERROR: "+e.javaClass.simpleName+" "+(e.message ?: "").take(200)
                    } finally {
                        if(owned) {
                            val cleanup=runCatching { SmbFile(path,ctx).use { it.delete() } }
                            if(cleanup.isFailure) reportLines.add("Cleanup failed: "+path)
                        }
                        val copyRate=rate(nBytes,copyNs); val verifyRate=rate(checked,verifyNs)
                        reportLines.add(label+" | "+result+" | bytes="+nBytes+" verified="+checked+
                            " | USB="+fmt(rate(nBytes,readNs))+" SHA="+fmt(rate(nBytes,shaNs))+
                            " SMB buffered write="+fmt(rate(nBytes,writeNs))+" NAS read="+fmt(rate(checked,verifyReadNs))+
                            " verify SHA="+fmt(rate(checked,verifyShaNs))+" copy="+fmt(copyRate)+" verify="+fmt(verifyRate)+" MiB/s")
                        if(result=="MATCH" && nBytes>=8L*1024*1024 && copyRate>0 && verifyRate>0) {
                            completed++
                            val combined=1/(1/copyRate+1/verifyRate)
                            if(combined>best) { best=combined; bestLabel=label }
                        }
                        val msg="Benchmark "+(index+1)+"/"+profiles.size+" • "+result
                        runOnUiThread { if(!isDestroyed) progress.text=msg }
                    }
                }
            }
        } catch(e:Exception) { reportLines.add("Stopped by error: "+e.javaClass.simpleName+" "+e.message) }
        reportLines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-start)/1000)
        reportLines.add("End: "+if(stop.get()) "USER STOP" else if(android.os.SystemClock.elapsedRealtime()>=deadline) "TIME LIMIT" else "PROFILES FINISHED")
        reportLines.add("Eligible verified samples: "+completed)
        reportLines.add("Fastest observed profile: "+bestLabel)
        if(best>0) reportLines.add("Estimated full copy + verify minutes: "+fmt(plan.bytes/1048576.0/best/60))
        else reportLines.add("Insufficient verified data for estimate")
        reportLines.add("Short samples; NAS cache and network variation may affect estimates. No automatic buffer changes. No boot test. Time limit cooperative; I/O and cleanup can exceed it.")
        saveReport(reportLines.joinToString("\n"))
    }


    private fun diagnosticsDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        AlertDialog.Builder(this).setTitle("SMB Diagnostics • READ ONLY USB")
            .setItems(arrayOf("5 นาที (แนะนำ)","10 นาที")) { _,i ->
                task { diagnostics(ctx,d,dir,if(i==0) 5 else 10) }
            }.setNegativeButton("ยกเลิก",null).show()
    }

    private fun diagnostics(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,minutes:Int) {
        val plan=prefixPlan(d)
        val start=android.os.SystemClock.elapsedRealtime()
        val deadline=start+minutes*60000L
        val chunk=262144
        val sample=minOf(plan.bytes,if(minutes==5) 32L*1048576 else 64L*1048576)
        val lines=mutableListOf("SMB DIAGNOSTICS / SAMPLE ONLY / NOT A BACKUP","USB READ ONLY","Sample bytes per mode: "+sample,"Target minutes: "+minutes,"SMB configured: 2.0.2–3.1.1; signing enforced; negotiated dialect not measured")
        fun active()=!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline
        fun guard(){ require(active()) { "Stopped or time limit" } }
        fun rate(n:Long,ns:Long)=if(ns>0) n*1e9/ns/1048576 else 0.0
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        fun stage(s:String){ runOnUiThread { if(!isDestroyed) progress.text=s } }
        var usbRate=0.0; var smbRate=0.0; var nasRate=0.0
        var seq=0.0; var pipe=0.0
        try {
            stage("Diagnostics: USB only")
            UsbRawDevice.open(usb,d).use { raw ->
                raw.init(); require(raw.blockSize==512 && raw.capacityBytes==plan.capacity)
                val b=ByteArray(chunk); var pos=0L; val t=System.nanoTime()
                while(pos<sample && active()) {
                    val n=minOf(chunk.toLong(),sample-pos).toInt()
                    raw.blockDevice.read(pos/512,java.nio.ByteBuffer.wrap(b,0,n)); pos+=n
                }
                usbRate=rate(pos,System.nanoTime()-t)
                lines.add("USB only: "+fmt(usbRate)+" MiB/s; bytes="+pos)
            }
            for(mode in listOf("SMB_ONLY","SEQUENTIAL","PIPELINE")) {
                if(!active()) break
                stage("Diagnostics: "+mode)
                val path=dir.trimEnd('/')+"/diagnostics-"+java.util.UUID.randomUUID()+".partial"
                var owned=false; var pos=0L; var checked=0L
                var copyNs=0L; var verifyNs=0L
                var status="INCOMPLETE"
                try {
                    SmbFile(path,ctx).use { temp ->
                        temp.createNewFile(); owned=true
                        val md=MessageDigest.getInstance("SHA-256")
                        val t=System.nanoTime()
                        java.io.BufferedOutputStream(temp.outputStream,1048576).use { out ->
                            if(mode=="SMB_ONLY") {
                                val b=ByteArray(chunk)
                                java.util.Random(701L).nextBytes(b)
                                while(pos<sample) {
                                    guard(); val n=minOf(chunk.toLong(),sample-pos).toInt()
                                    md.update(b,0,n); out.write(b,0,n); pos+=n
                                }
                            } else UsbRawDevice.open(usb,d).use { raw ->
                                raw.init(); require(raw.blockSize==512 && raw.capacityBytes==plan.capacity)
                                if(mode=="SEQUENTIAL") {
                                    val b=ByteArray(chunk)
                                    while(pos<sample) {
                                        guard(); val n=minOf(chunk.toLong(),sample-pos).toInt()
                                        raw.blockDevice.read(pos/512,java.nio.ByteBuffer.wrap(b,0,n))
                                        md.update(b,0,n); out.write(b,0,n); pos+=n
                                    }
                                } else {
                                    val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
                                    try {
                                        var current=ByteArray(chunk); var next=ByteArray(chunk)
                                        var n=minOf(chunk.toLong(),sample).toInt()
                                        guard()
                                        raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(current,0,n))
                                        while(pos<sample) {
                                            guard()
                                            val nextPos=pos+n
                                            val nextN=minOf(chunk.toLong(),sample-nextPos).toInt()
                                            val target=next
                                            val future=if(nextN>0) executor.submit(java.util.concurrent.Callable {
                                                raw.blockDevice.read(nextPos/512,java.nio.ByteBuffer.wrap(target,0,nextN))
                                            }) else null
                                            try {
                                                md.update(current,0,n); out.write(current,0,n); pos+=n
                                            } finally { future?.get() }
                                            val swap=current; current=next; next=swap; n=nextN
                                        }
                                    } finally {
                                        executor.shutdown()
                                        while(!executor.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                                    }
                                }
                            }
                            out.flush()
                        }
                        copyNs=System.nanoTime()-t
                        val expected=hex(md)
                        val verifyMd=MessageDigest.getInstance("SHA-256")
                        val b=ByteArray(1048576)
                        val vt=System.nanoTime()
                        temp.inputStream.use { input ->
                            while(checked<pos) {
                                guard()
                                val n=input.read(b,0,minOf(b.size.toLong(),pos-checked).toInt())
                                require(n>0) { "Unexpected EOF" }
                                verifyMd.update(b,0,n); checked+=n
                            }
                        }
                        verifyNs=System.nanoTime()-vt
                        status=if(pos==sample && checked==pos && temp.length()==pos && hex(verifyMd)==expected) "MATCH" else "MISMATCH"
                    }
                } catch(e:Exception) { status="ERROR / INCOMPLETE: "+e.javaClass.simpleName+" "+(e.message ?: "").take(160) }
                finally {
                    if(owned && runCatching { SmbFile(path,ctx).use { it.delete() } }.isFailure) lines.add("Cleanup failed: "+path)
                    val w=rate(pos,copyNs); val r=rate(checked,verifyNs)
                    lines.add(mode+" | "+status+" | bytes="+pos+" verified="+checked+" | copy="+fmt(w)+" verify="+fmt(r)+" MiB/s")
                    if(status=="MATCH" && w>0 && r>0) {
                        if(mode=="SMB_ONLY") { smbRate=w; nasRate=r }
                        else if(mode=="SEQUENTIAL") seq=1/(1/w+1/r)
                        else pipe=1/(1/w+1/r)
                    }
                }
            }
        } catch(e:Exception) { lines.add("Error: "+e.javaClass.simpleName+" "+e.message) }
        if(usbRate>0 && smbRate>0) lines.add("Observed bottleneck: "+if(usbRate>smbRate*1.5) "SMB write path (network/server/storage not isolated)" else "Not clearly isolated")
        if(seq>0 && pipe>0) {
            lines.add("Pipeline relative throughput: "+fmt((pipe/seq-1)*100)+"%")
            lines.add("Sequential estimated minutes: "+fmt(plan.bytes/1048576.0/seq/60))
            lines.add("Pipeline estimated minutes: "+fmt(plan.bytes/1048576.0/pipe/60))
            lines.add("Fastest observed: "+if(pipe>seq) "PIPELINE" else "SEQUENTIAL")
        } else lines.add("Insufficient matched samples for pipeline comparison")
        lines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-start)/1000)
        lines.add("End: "+if(stop.get()) "USER STOP" else if(!active()) "TIME LIMIT" else "FINISHED")
        lines.add("SMB_ONLY uses repeated synthetic data plus SHA; cache/compression may bias results. No NAS settings changed. No automatic production changes. I/O may exceed time limit.")
        saveReport(lines.joinToString("\n"))
    }


    private fun advancedSmbDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        AlertDialog.Builder(this).setTitle("Advanced SMB Benchmark")
            .setMessage("ทดสอบโฟลเดอร์ที่เลือกด้วยข้อมูลจำลอง ไม่ต้องเสียบ USB; SMB signing คงเดิม")
            .setPositiveButton("5 นาที") { _,_ -> task { advancedSmb(ctx,dir,5) } }
            .setNeutralButton("10 นาที") { _,_ -> task { advancedSmb(ctx,dir,10) } }
            .setNegativeButton("ยกเลิก",null).show()
    }

    private fun advancedSmb(ctx:CIFSContext,dir:String,minutes:Int) {
        val start=android.os.SystemClock.elapsedRealtime()
        val deadline=start+minutes*60000L
        val lines=mutableListOf("ADVANCED SMB BENCHMARK / SYNTHETIC SAMPLE ONLY","Folder: "+dir,"Target minutes: "+minutes,"SMB signing enforced; configured SMB202–SMB311")
        fun active()=!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline
        fun guard(){ require(active()) { "Stopped or time limit" } }
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        fun rate(n:Long,ns:Long)=if(ns>0) n*1e9/ns/1048576 else 0.0
        fun stage(s:String){ runOnUiThread { if(!isDestroyed) progress.text=s } }
        try {
            val cm=getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val caps=cm.getNetworkCapabilities(cm.activeNetwork)
            lines.add("Active network Wi-Fi: "+(caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)))
            lines.add("Android estimated link bandwidth kbps down/up: "+caps?.linkDownstreamBandwidthKbps+"/"+caps?.linkUpstreamBandwidthKbps)
            val wm=applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
            val wi=wm.connectionInfo
            lines.add("Wi-Fi frequency MHz: "+wi.frequency+"; RSSI dBm: "+wi.rssi+"; link Mbps: "+wi.linkSpeed)
        } catch(e:Exception) { lines.add("Wi-Fi metrics unavailable: "+e.javaClass.simpleName) }
        val sample=if(minutes==5) 16*1048576 else 32*1048576
        val payload=ByteArray(sample)
        java.util.Random(710L).nextBytes(payload)
        val expected=hex(MessageDigest.getInstance("SHA-256").apply { update(payload) })
        var best=0.0; var bestLabel="NONE"
        for((send,receive,workers) in listOf(65536 to 65536,262144 to 262144,1048576 to 1048576).map { Triple(it.first,it.second,1) }+listOf(Triple(1048576,1048576,2))) {
            if(!active()) break
            val label="Requested send/receive "+send/1024+"/"+receive/1024+" KiB; streams="+workers
            stage(label)
            val props=Properties().apply {
                setProperty("jcifs.smb.client.minVersion","SMB202")
                setProperty("jcifs.smb.client.maxVersion","SMB311")
                setProperty("jcifs.smb.client.signingEnforced","true")
                setProperty("jcifs.smb.client.responseTimeout","60000")
                setProperty("jcifs.smb.client.soTimeout","90000")
                setProperty("jcifs.smb.client.connTimeout","15000")
                setProperty("jcifs.smb.client.snd_buf_size",send.toString())
                setProperty("jcifs.smb.client.rcv_buf_size",receive.toString())
            }
            val base=BaseContext(PropertyConfiguration(props))
            val test=base.withCredentials(ctx.credentials)
            val paths=List(workers){dir.trimEnd('/')+"/smb-bench-"+java.util.UUID.randomUUID()+".partial"}
            val owned=java.util.Collections.synchronizedList(mutableListOf<String>())
            val executor=java.util.concurrent.Executors.newFixedThreadPool(workers)
            try {
                lines.add(label+" | config send/receive bytes="+test.config.sendBufferSize+"/"+test.config.receiveBufferSize)
                val t=System.nanoTime()
                val writes=paths.map { path -> executor.submit(java.util.concurrent.Callable {
                    SmbFile(path,test).use { file ->
                        guard(); file.createNewFile(); owned.add(path)
                        file.outputStream.use { out ->
                            var pos=0
                            while(pos<sample) {
                                guard(); val n=minOf(1048576,sample-pos)
                                out.write(payload,pos,n); pos+=n
                            }
                            out.flush()
                        }
                    }
                    true
                }) }
                writes.forEach { it.get() }
                val writeNs=System.nanoTime()-t
                val vt=System.nanoTime()
                val reads=paths.map { path -> executor.submit(java.util.concurrent.Callable {
                    SmbFile(path,test).use { file ->
                        val md=MessageDigest.getInstance("SHA-256")
                        val b=ByteArray(1048576); var pos=0L
                        file.inputStream.use { input ->
                            while(pos<sample) {
                                guard(); val n=input.read(b,0,minOf(b.size.toLong(),sample-pos).toInt())
                                require(n>0); md.update(b,0,n); pos+=n
                            }
                        }
                        pos==sample.toLong() && file.length()==pos && hex(md)==expected
                    }
                }) }
                val match=reads.map { it.get() }.all { it }
                val readNs=System.nanoTime()-vt
                val bytes=sample.toLong()*workers
                val w=rate(bytes,writeNs); val r=rate(bytes,readNs)
                lines.add(label+" | "+(if(match) "MATCH" else "MISMATCH")+" | bytes="+bytes+" | write="+fmt(w)+" verify="+fmt(r)+" MiB/s")
                if(match && w>0 && r>0) {
                    val combined=1/(1/w+1/r)
                    if(combined>best){best=combined;bestLabel=label}
                }
            } catch(e:Exception) { lines.add(label+" | INCOMPLETE: "+e.javaClass.simpleName+" "+(e.message ?: "").take(160)) }
            finally {
                executor.shutdown()
                while(!executor.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                owned.forEach { path -> if(runCatching { SmbFile(path,test).use { it.delete() } }.isFailure) lines.add("Cleanup failed: "+path) }
                runCatching { base.close() }
            }
        }
        lines.add("Fastest observed verified profile: "+bestLabel)
        if(best>0) lines.add("Aggregate write+verify throughput: "+fmt(best)+" MiB/s")
        lines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-start)/1000)
        lines.add("Configured buffers only; negotiated dialect and actual wire request sizes not measured. Parallel streams may share transport; aggregate throughput is not single IMG speed.")
        lines.add("Repeat in a different NAS folder for storage comparison. No NAS settings changed. No production changes. I/O may exceed time limit.")
        saveReport(lines.joinToString("\n"))
    }


    private data class AdaptiveProfile(val send:Int,val receive:Int,val buffered:Boolean,val parallel:Boolean=false)
    private fun adaptiveDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        AlertDialog.Builder(this).setTitle("Adaptive SMB • USB READ ONLY")
            .setMessage("ทดสอบข้อมูลจริงจาก USB 64 MiB (5 นาที) หรือ 128 MiB (10 นาที) ในไฟล์ชั่วคราวเท่านั้น")
            .setPositiveButton("5 นาที") { _,_ -> task { adaptiveSmb(ctx,d,dir,5) } }
            .setNeutralButton("10 นาที") { _,_ -> task { adaptiveSmb(ctx,d,dir,10) } }
            .setNegativeButton("ยกเลิก",null).show()
    }
    private fun adaptiveSmb(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,minutes:Int) {
        val plan=prefixPlan(d)
        val start=android.os.SystemClock.elapsedRealtime()
        val deadline=start+minutes*60000L
        val lines=mutableListOf("ADAPTIVE SMB BENCHMARK / SAMPLE ONLY / USB READ ONLY","Folder: "+dir,"Target minutes: "+minutes,"SMB signing enforced; no production changes")
        fun active()=!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline
        fun guard(){ require(active()) { "Stopped or time limit" } }
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        fun stage(s:String){ runOnUiThread { if(!isDestroyed) progress.text=s } }
        val sample=minOf(plan.bytes,(if(minutes==5) 64L else 128L)*1048576).toInt()
        val payload=ByteArray(sample)
        stage("Reading USB sample")
        val ut=System.nanoTime()
        UsbRawDevice.open(usb,d).use { raw ->
            raw.init(); require(raw.blockSize==512 && raw.capacityBytes==plan.capacity)
            val first=ByteArray(512)
            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(first))
            require(first.contentEquals(plan.mbr)) { "USB MBR changed between preflight and sample open; stopped before NAS write" }
            val scratch=ByteArray(262144)
            var pos=0
            while(pos<sample) {
                guard(); val n=minOf(scratch.size,sample-pos)
                raw.blockDevice.read(pos/512L,java.nio.ByteBuffer.wrap(scratch,0,n))
                if(pos==0) require(scratch.copyOfRange(0,512).contentEquals(first)) { "USB bulk read MBR differs from single-sector read; stopped before NAS write" }
                System.arraycopy(scratch,0,payload,pos,n)
                pos+=n
            }
            val last=ByteArray(512)
            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(last))
            require(last.contentEquals(first)) { "USB MBR changed during sample read; stopped before NAS write" }
        }
        require(payload.copyOfRange(0,512).contentEquals(plan.mbr)) { "Sample assembly MBR mismatch; stopped before NAS write" }
        lines.add("USB MBR checks: MATCH (preflight / single sector / bulk / assembled / final)")
        val usbSeconds=(System.nanoTime()-ut)/1e9
        val expected=hex(MessageDigest.getInstance("SHA-256").apply { update(payload) })
        lines.add("USB sample bytes="+sample+"; read seconds="+fmt(usbSeconds)+"; SHA-256="+expected)
        val shortSize=minOf(sample,16*1048576)
        val shortHash=hex(MessageDigest.getInstance("SHA-256").apply { update(payload,0,shortSize) })
        val results=mutableListOf<Pair<AdaptiveProfile,Double>>()
        fun trial(p:AdaptiveProfile,n:Int,phase:String):Double? {
            if(!active()) return null
            val label=phase+" send/receive="+p.send+"/"+p.receive+" KiB; "+(if(p.parallel) "SAME FILE 2 offsets" else if(p.buffered) "BUFFERED" else "DIRECT")
            stage(label)
            val props=Properties().apply {
                setProperty("jcifs.smb.client.minVersion","SMB202")
                setProperty("jcifs.smb.client.maxVersion","SMB311")
                setProperty("jcifs.smb.client.signingEnforced","true")
                setProperty("jcifs.smb.client.responseTimeout","60000")
                setProperty("jcifs.smb.client.soTimeout","90000")
                setProperty("jcifs.smb.client.connTimeout","15000")
                setProperty("jcifs.smb.client.snd_buf_size",(p.send*1024).toString())
                setProperty("jcifs.smb.client.rcv_buf_size",(p.receive*1024).toString())
            }
            val base=BaseContext(PropertyConfiguration(props))
            val test=base.withCredentials(ctx.credentials)
            val path=dir.trimEnd('/')+"/adaptive-"+java.util.UUID.randomUUID()+".partial"
            var owned=false
            try {
                SmbFile(path,test).use { file ->
                    guard(); file.createNewFile(); owned=true
                    val t=System.nanoTime()
                    if(p.parallel) {
                        jcifs.smb.SmbRandomAccessFile(file,"rw").use { it.setLength(n.toLong()) }
                        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
                        try {
                            val half=(n/2/512)*512
                            val jobs=listOf(0 to half,half to n).map { (from,to) ->
                                pool.submit(java.util.concurrent.Callable {
                                    SmbFile(path,test).use { part ->
                                        jcifs.smb.SmbRandomAccessFile(part,"rw").use { raf ->
                                            raf.seek(from.toLong()); var pos=from
                                            while(pos<to) {
                                                guard(); val count=minOf(262144,to-pos)
                                                raf.write(payload,pos,count); pos+=count
                                            }
                                        }
                                    }; true
                                })
                            }
                            jobs.forEach { it.get() }
                        } finally {
                            pool.shutdown()
                            while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                        }
                    } else {
                        val stream=file.outputStream
                        val out=if(p.buffered) java.io.BufferedOutputStream(stream,1048576) else stream
                        out.use {
                            var pos=0
                            while(pos<n) {
                                guard(); val count=minOf(262144,n-pos)
                                it.write(payload,pos,count); pos+=count
                            }
                            it.flush()
                        }
                    }
                    val ws=(System.nanoTime()-t)/1e9
                    val vt=System.nanoTime()
                    val md=MessageDigest.getInstance("SHA-256")
                    var pos=0L
                    file.inputStream.use { input ->
                        val b=ByteArray(1048576)
                        while(pos<n) {
                            guard(); val count=input.read(b,0,minOf(b.size.toLong(),n-pos).toInt())
                            require(count>0); md.update(b,0,count); pos+=count
                        }
                    }
                    val rs=(System.nanoTime()-vt)/1e9
                    val match=pos==n.toLong() && file.length()==pos && hex(md)==(if(n==sample) expected else shortHash)
                    val mib=n/1048576.0
                    val score=mib/(ws+rs)
                    lines.add(label+" | "+(if(match) "MATCH" else "MISMATCH")+" | bytes="+n+" | write="+fmt(mib/ws)+" verify="+fmt(mib/rs)+" combined="+fmt(score)+" MiB/s")
                    return if(match) score else null
                }
            } catch(e:Exception) {
                lines.add(label+" | INCOMPLETE: "+e.javaClass.simpleName+" "+(e.message ?: "").take(160))
                return null
            } finally {
                if(owned && runCatching { SmbFile(path,test).use { it.delete() } }.isFailure) lines.add("Cleanup failed: "+path)
                runCatching { base.close() }
            }
        }
        val profiles=listOf(32,64,128,256,512,1024).map { AdaptiveProfile(it,it,true) }+
            listOf(AdaptiveProfile(64,256,true),AdaptiveProfile(256,64,true),AdaptiveProfile(64,64,false),AdaptiveProfile(64,64,false,true))
        for(p in profiles) {
            if(!active()) break
            trial(p,shortSize,"SCREEN")?.let { results.add(p to it) }
        }
        val finalists=results.sortedByDescending { it.second }.take(2)
        val confirmed=mutableListOf<Pair<AdaptiveProfile,Double>>()
        for((p,_) in finalists) {
            if(!active()) break
            val a=trial(p,sample,"CONFIRM 1")
            val b=trial(p,sample,"CONFIRM 2")
            if(a!=null && b!=null) confirmed.add(p to minOf(a,b))
        }
        val best=confirmed.maxByOrNull { it.second }
        if(best!=null) {
            lines.add("Recommended verified profile (slower of 2 full sample runs): "+best.first)
            lines.add("Estimated full IMG write+verify minutes excluding USB read: "+fmt(plan.bytes/1048576.0/best.second/60))
        } else lines.add("No confirmed recommendation; two matching full sample trials required")
        lines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-start)/1000)
        lines.add("Sample cached in RAM; USB read excluded from transfer rates. Short samples and NAS cache may bias results. Parallel offsets experimental only. Configured buffers not wire sizes. No automatic production changes. I/O may exceed time limit.")
        saveReport(lines.joinToString("\n"))
    }


    private fun streamingDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        AlertDialog.Builder(this).setTitle("Parallel Streaming • USB READ ONLY")
            .setMessage("ทดสอบ 1–4 writers กับไฟล์ชั่วคราว 128/256 MiB; ไม่เปลี่ยนระบบสำรองจริง")
            .setPositiveButton("5 นาที") { _,_ -> task { streamingBenchmark(ctx,d,dir,5) } }
            .setNeutralButton("10 นาที") { _,_ -> task { streamingBenchmark(ctx,d,dir,10) } }
            .setNegativeButton("ยกเลิก",null).show()
    }
    private fun streamingBenchmark(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,minutes:Int) {
        val plan=prefixPlan(d)
        val started=android.os.SystemClock.elapsedRealtime()
        val deadline=started+minutes*60000L
        val sample=minOf(plan.bytes,(if(minutes==5) 128L else 256L)*1048576)
        val chunk=262144
        val lines=mutableListOf("PARALLEL STREAMING BENCHMARK / SAMPLE ONLY / USB READ ONLY","Folder: "+dir,"Sample bytes per profile: "+sample,"SMB signing enforced; configured send/receive 64 KiB")
        fun guard(){ require(!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline) { "Stopped or time limit" } }
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        fun stage(s:String){ runOnUiThread { if(!isDestroyed) progress.text=s } }
        val props=Properties().apply {
            setProperty("jcifs.smb.client.minVersion","SMB202")
            setProperty("jcifs.smb.client.maxVersion","SMB311")
            setProperty("jcifs.smb.client.signingEnforced","true")
            setProperty("jcifs.smb.client.responseTimeout","60000")
            setProperty("jcifs.smb.client.soTimeout","90000")
            setProperty("jcifs.smb.client.connTimeout","15000")
            setProperty("jcifs.smb.client.snd_buf_size","65536")
            setProperty("jcifs.smb.client.rcv_buf_size","65536")
        }
        var best=0.0; var bestWorkers=0
        for(workers in 1..4) {
            if(stop.get() || android.os.SystemClock.elapsedRealtime()>=deadline) break
            val base=BaseContext(PropertyConfiguration(props))
            val test=base.withCredentials(ctx.credentials)
            val path=dir.trimEnd('/')+"/stream-"+java.util.UUID.randomUUID()+".partial"
            var owned=false
            val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
            try {
                stage("Streaming "+workers+" writers")
                SmbFile(path,test).use { file ->
                    guard(); file.createNewFile(); owned=true
                    val t=System.nanoTime()
                    jcifs.smb.SmbRandomAccessFile(file,"rw").use { it.setLength(sample) }
                    val md=MessageDigest.getInstance("SHA-256")
                    val buffers=List(workers){ByteArray(chunk)}
                    val pending=arrayOfNulls<java.util.concurrent.Future<Boolean>>(workers)
                    val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                    try {
                        repeat(workers){ handles.add(jcifs.smb.SmbRandomAccessFile(file,"rw")) }
                        UsbRawDevice.open(usb,d).use { raw ->
                            raw.init()
                            require(raw.blockSize==512 && raw.capacityBytes==plan.capacity) { "USB geometry changed" }
                            val m=ByteArray(512)
                            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
                            require(m.contentEquals(plan.mbr)) { "USB MBR changed" }
                            var pos=0L; var index=0; var tick=0L
                            while(pos<sample) {
                                guard()
                                val slot=index%workers
                                pending[slot]?.get()
                                val b=buffers[slot]; val n=minOf(chunk.toLong(),sample-pos).toInt()
                                raw.blockDevice.read(pos/512,java.nio.ByteBuffer.wrap(b,0,n))
                                if(pos==0L) require(b.copyOfRange(0,512).contentEquals(m)) { "USB bulk MBR mismatch" }
                                md.update(b,0,n)
                                val offset=pos
                                pending[slot]=pool.submit(java.util.concurrent.Callable {
                                    guard(); val h=handles[slot]; h.seek(offset); h.write(b,0,n); true
                                })
                                pos+=n; index++
                                val now=android.os.SystemClock.elapsedRealtime()
                                if(now-tick>=500) { stage("Writers "+workers+" • USB queued "+pos/1048576+" / "+sample/1048576+" MiB"); tick=now }
                            }
                            pending.forEach { it?.get() }
                            val last=ByteArray(512)
                            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(last))
                            require(last.contentEquals(m)) { "USB MBR changed during read" }
                        }
                    } finally {
                        pool.shutdown()
                        while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                        var closeError:Exception?=null
                        handles.forEach { try { it.close() } catch(e:Exception) { closeError=e } }
                        closeError?.let { throw it }
                    }
                    val copySeconds=(System.nanoTime()-t)/1e9
                    val expected=hex(md)
                    stage("Verify "+workers+" writers")
                    val vt=System.nanoTime()
                    val verify=MessageDigest.getInstance("SHA-256")
                    var pos=0L
                    file.inputStream.use { input ->
                        val b=ByteArray(1048576)
                        while(pos<sample) {
                            guard(); val n=input.read(b,0,minOf(b.size.toLong(),sample-pos).toInt())
                            require(n>0) { "Unexpected NAS EOF" }
                            verify.update(b,0,n); pos+=n
                        }
                        require(input.read()==-1) { "Unexpected extra NAS bytes" }
                    }
                    val verifySeconds=(System.nanoTime()-vt)/1e9
                    val actual=hex(verify)
                    val match=pos==sample && file.length()==sample && expected==actual
                    val mib=sample/1048576.0
                    val score=mib/(copySeconds+verifySeconds)
                    lines.add("Writers="+workers+" | "+(if(match) "MATCH" else "MISMATCH")+" | bytes="+pos+" | USB+write="+fmt(mib/copySeconds)+" verify="+fmt(mib/verifySeconds)+" combined="+fmt(score)+" MiB/s")
                    lines.add("Source SHA-256: "+expected+"; NAS SHA-256: "+actual)
                    if(match && score>best){best=score;bestWorkers=workers}
                }
            } catch(e:Exception) { lines.add("Writers="+workers+" | INCOMPLETE: "+e.javaClass.simpleName+" "+(e.message ?: "").take(200)) }
            finally {
                pool.shutdown()
                while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                if(owned && runCatching { SmbFile(path,test).use { it.delete() } }.isFailure) lines.add("Cleanup failed: "+path)
                runCatching { base.close() }
            }
        }
        lines.add("Fastest observed verified writers: "+bestWorkers)
        if(best>0) lines.add("Estimated full IMG USB+write+verify minutes: "+fmt(plan.bytes/1048576.0/best/60))
        lines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-started)/1000)
        lines.add("Single USB reader; ordered source SHA; bounded reusable 256 KiB buffers; disjoint file offsets; sequential full sample verification. Parallel verification not implemented. Sample only; no automatic production changes. I/O may exceed time limit.")
        saveReport(lines.joinToString("\n"))
    }

    private fun optimizationDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        AlertDialog.Builder(this).setTitle("Parallel Read & Write • USB READ ONLY")
            .setMessage("ทดสอบ 4/6/8 writers และ 1–4 readers; ตัวอย่าง 64/128 MiB; ไม่เปลี่ยนระบบสำรองจริง")
            .setPositiveButton("5 นาที") { _,_ -> task { optimizationBenchmark(ctx,d,dir,5) } }
            .setNeutralButton("10 นาที") { _,_ -> task { optimizationBenchmark(ctx,d,dir,10) } }
            .setNegativeButton("ยกเลิก",null).show()
    }
    private fun optimizationBenchmark(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,minutes:Int) {
        val plan=prefixPlan(d)
        val started=android.os.SystemClock.elapsedRealtime()
        val deadline=started+minutes*60000L
        val sample=minOf(plan.bytes,(if(minutes==5) 64L else 128L)*1048576)
        val chunk=262144
        val lines=mutableListOf("PARALLEL READ WRITE OPTIMIZATION / SAMPLE ONLY / USB READ ONLY","Folder: "+dir,"Sample bytes per profile: "+sample,"SMB signing enforced; configured send/receive 64 KiB")
        fun guard(){ require(!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline) { "Stopped or time limit" } }
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        fun stage(s:String){ runOnUiThread { if(!isDestroyed) progress.text=s } }
        val props=Properties().apply {
            setProperty("jcifs.smb.client.minVersion","SMB202")
            setProperty("jcifs.smb.client.maxVersion","SMB311")
            setProperty("jcifs.smb.client.signingEnforced","true")
            setProperty("jcifs.smb.client.responseTimeout","60000")
            setProperty("jcifs.smb.client.soTimeout","90000")
            setProperty("jcifs.smb.client.connTimeout","15000")
            setProperty("jcifs.smb.client.snd_buf_size","65536")
            setProperty("jcifs.smb.client.rcv_buf_size","65536")
        }
        var best=0.0; var bestWorkers=0; var bestReaders=0
        val candidates=mutableListOf<Triple<Int,Int,Double>>()
        var reference:String?=null
        val profiles=mutableListOf(4,6,8)
        var indexProfile=0
        while(indexProfile<profiles.size) {
            val workers=profiles[indexProfile++]
            val confirming=indexProfile>3
            val readerProfiles=if(confirming) listOf(bestReaders) else listOf(1,2,3,4)
            if(stop.get() || android.os.SystemClock.elapsedRealtime()>=deadline) break
            val base=BaseContext(PropertyConfiguration(props))
            val test=base.withCredentials(ctx.credentials)
            val path=dir.trimEnd('/')+"/stream-"+java.util.UUID.randomUUID()+".partial"
            var owned=false
            val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
            try {
                stage("Streaming "+workers+" writers")
                SmbFile(path,test).use { file ->
                    guard(); file.createNewFile(); owned=true
                    val t=System.nanoTime()
                    jcifs.smb.SmbRandomAccessFile(file,"rw").use { it.setLength(sample) }
                    val md=MessageDigest.getInstance("SHA-256")
                    val buffers=List(workers){ByteArray(chunk)}
                    val pending=arrayOfNulls<java.util.concurrent.Future<Boolean>>(workers)
                    val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                    try {
                        repeat(workers){ handles.add(jcifs.smb.SmbRandomAccessFile(file,"rw")) }
                        UsbRawDevice.open(usb,d).use { raw ->
                            raw.init()
                            require(raw.blockSize==512 && raw.capacityBytes==plan.capacity) { "USB geometry changed" }
                            val m=ByteArray(512)
                            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
                            require(m.contentEquals(plan.mbr)) { "USB MBR changed" }
                            var pos=0L; var index=0; var tick=0L
                            while(pos<sample) {
                                guard()
                                val slot=index%workers
                                pending[slot]?.get()
                                val b=buffers[slot]; val n=minOf(chunk.toLong(),sample-pos).toInt()
                                raw.blockDevice.read(pos/512,java.nio.ByteBuffer.wrap(b,0,n))
                                if(pos==0L) require(b.copyOfRange(0,512).contentEquals(m)) { "USB bulk MBR mismatch" }
                                md.update(b,0,n)
                                val offset=pos
                                pending[slot]=pool.submit(java.util.concurrent.Callable {
                                    guard(); val h=handles[slot]; h.seek(offset); h.write(b,0,n); true
                                })
                                pos+=n; index++
                                val now=android.os.SystemClock.elapsedRealtime()
                                if(now-tick>=500) { stage("Writers "+workers+" • USB queued "+pos/1048576+" / "+sample/1048576+" MiB"); tick=now }
                            }
                            pending.forEach { it?.get() }
                            val last=ByteArray(512)
                            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(last))
                            require(last.contentEquals(m)) { "USB MBR changed during read" }
                        }
                    } finally {
                        pool.shutdown()
                        while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                        var closeError:Exception?=null
                        handles.forEach { try { it.close() } catch(e:Exception) { closeError=e } }
                        closeError?.let { throw it }
                    }
                    val copySeconds=(System.nanoTime()-t)/1e9
                    val expected=hex(md)
                    if(reference==null) reference=expected
                    require(reference==expected) { "USB sample SHA changed between profiles" }
                    require(file.length()==sample) { "NAS length mismatch" }
                    for(readers in readerProfiles) {
                        if(stop.get() || android.os.SystemClock.elapsedRealtime()>=deadline) break
                        stage("Verify "+workers+" writers / "+readers+" readers")
                        val vt=System.nanoTime()
                        val verify=MessageDigest.getInstance("SHA-256")
                        val readChunk=1048576
                        val rb=List(readers){ByteArray(readChunk)}
                        val rh=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                        val rp=java.util.concurrent.Executors.newFixedThreadPool(readers)
                        var pos=0L
                        try {
                            repeat(readers){rh.add(jcifs.smb.SmbRandomAccessFile(file,"r"))}
                            while(pos<sample) {
                                guard()
                                val batch=mutableListOf<Pair<Int,java.util.concurrent.Future<Boolean>>>()
                                var next=pos
                                for(slot in 0 until readers) {
                                    if(next>=sample) break
                                    val offset=next
                                    val n=minOf(readChunk.toLong(),sample-next).toInt()
                                    batch.add(n to rp.submit(java.util.concurrent.Callable {
                                        guard(); val h=rh[slot]; h.seek(offset); h.readFully(rb[slot],0,n); true
                                    }))
                                    next+=n
                                }
                                for((slot,entry) in batch.withIndex()) {
                                    entry.second.get()
                                    verify.update(rb[slot],0,entry.first)
                                    pos+=entry.first
                                }
                            }
                        } finally {
                            rp.shutdown()
                            while(!rp.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                            var closeError:Exception?=null
                            rh.forEach { try { it.close() } catch(e:Exception){closeError=e} }
                            closeError?.let { throw it }
                        }
                        val verifySeconds=(System.nanoTime()-vt)/1e9
                        val actual=hex(verify)
                        val match=pos==sample && file.length()==sample && expected==actual
                        val mib=sample/1048576.0
                        val score=mib/(copySeconds+verifySeconds)
                        lines.add((if(confirming) "CONFIRM " else "SCREEN ")+"Writers="+workers+" Readers="+readers+" | "+(if(match) "MATCH" else "MISMATCH")+" | bytes="+pos+" | USB+write="+fmt(mib/copySeconds)+" verify="+fmt(mib/verifySeconds)+" combined="+fmt(score)+" MiB/s")
                        lines.add("Source SHA-256: "+expected+"; NAS SHA-256: "+actual)
                        if(match && !confirming) candidates.add(Triple(workers,readers,score))
                        if(confirming) {
                            if(match) {best=minOf(best,score);lines.add("Confirmed profile: "+workers+"/"+readers)}
                            else {best=0.0;lines.add("Confirmation failed")}
                        }
                    }

                }
            } catch(e:Exception) { lines.add("Writers="+workers+" | INCOMPLETE: "+e.javaClass.simpleName+" "+(e.message ?: "").take(200)) }
            finally {
                pool.shutdown()
                while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                if(owned && runCatching { SmbFile(path,test).use { it.delete() } }.isFailure) lines.add("Cleanup failed: "+path)
                runCatching { base.close() }
            }
            if(indexProfile==3 && candidates.isNotEmpty()) {
                val winner=candidates.maxByOrNull { it.third }!!
                bestWorkers=winner.first;bestReaders=winner.second;best=winner.third
                profiles.add(bestWorkers)
            }
        }
        val confirmed=lines.any { it.startsWith("Confirmed profile:") }
        lines.add("Fastest observed verified writers/readers: "+bestWorkers+"/"+bestReaders)
        lines.add("Confirmation: "+if(confirmed) "MATCH" else "NOT COMPLETED; no confirmed recommendation")
        if(best>0 && confirmed) lines.add("Estimated full IMG USB+write+verify minutes: "+fmt(plan.bytes/1048576.0/best/60))
        lines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-started)/1000)
        lines.add("Single USB reader; ordered source SHA; bounded reusable 256 KiB buffers; disjoint file offsets; ordered parallel full sample verification; reusable 1 MiB per reader. Read tests reuse the same temporary file; cache and order may bias results. Sample only; no automatic production changes. I/O may exceed time limit.")
        saveReport(lines.joinToString("\n"))
    }

    private fun enduranceDialog() {
        if(busy) return
        val ctx=context ?: return show("เชื่อมต่อ NAS ก่อน")
        val dir=folder
        if(dir.isEmpty() || dir==rootUrl) return show("เลือกโฟลเดอร์แชร์ก่อน")
        val d=usbSelected ?: return show("เลือก Flash Drive ก่อน")
        AlertDialog.Builder(this).setTitle("Endurance • USB READ ONLY")
            .setMessage("ทดสอบ 8/4 และ 6/4; ตัวอย่าง 512 MiB / 1 GiB ต่อรอบ; ไม่เปลี่ยนระบบสำรองจริง")
            .setPositiveButton("5 นาที") { _,_ -> task { enduranceBenchmark(ctx,d,dir,5) } }
            .setNeutralButton("10 นาที") { _,_ -> task { enduranceBenchmark(ctx,d,dir,10) } }
            .setNegativeButton("ยกเลิก",null).show()
    }
    private fun enduranceBenchmark(ctx:CIFSContext,d:android.hardware.usb.UsbDevice,dir:String,minutes:Int) {
        val plan=prefixPlan(d)
        val started=android.os.SystemClock.elapsedRealtime()
        val deadline=started+minutes*60000L
        val sample=minOf(plan.bytes,(if(minutes==5) 512L else 1024L)*1048576)
        val chunk=262144
        val lines=mutableListOf("PARALLEL ENDURANCE BENCHMARK / SAMPLE ONLY / USB READ ONLY","Folder: "+dir,"Sample bytes per profile: "+sample,"SMB signing enforced; configured send/receive 64 KiB")
        fun guard(){ require(!stop.get() && android.os.SystemClock.elapsedRealtime()<deadline) { "Stopped or time limit" } }
        fun fmt(v:Double)=String.format(java.util.Locale.US,"%.2f",v)
        fun stage(s:String){ runOnUiThread { if(!isDestroyed) progress.text=s } }
        val props=Properties().apply {
            setProperty("jcifs.smb.client.minVersion","SMB202")
            setProperty("jcifs.smb.client.maxVersion","SMB311")
            setProperty("jcifs.smb.client.signingEnforced","true")
            setProperty("jcifs.smb.client.responseTimeout","60000")
            setProperty("jcifs.smb.client.soTimeout","90000")
            setProperty("jcifs.smb.client.connTimeout","15000")
            setProperty("jcifs.smb.client.snd_buf_size","65536")
            setProperty("jcifs.smb.client.rcv_buf_size","65536")
        }
        var usbFailed=false
        var usbStage="preflight"
        var usbLba=0L
        try {
            UsbRawDevice.open(usb,d).use { raw ->
                raw.init()
                require(raw.blockSize==512 && raw.capacityBytes==plan.capacity) { "USB geometry changed" }
                val m=ByteArray(512)
                raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
                require(m.contentEquals(plan.mbr)) { "USB MBR mismatch" }
                val b=ByteArray(262144)
                for(lba in listOf(0L,(sample-262144)/512)) {
                    usbLba=lba
                    raw.blockDevice.read(lba,java.nio.ByteBuffer.wrap(b))
                    if(lba==0L) require(b.copyOfRange(0,512).contentEquals(m)) { "USB bulk MBR mismatch" }
                }
            }
            lines.add("USB preflight: MATCH (geometry, MBR, two sample reads; not hardware health certification)")
        } catch(e:Exception) {
            lines.add("USB PREFLIGHT FAILED LBA="+usbLba+" "+e.javaClass.simpleName+" "+e.message)
            saveReport(lines.joinToString("\n")); return
        }
        var best=0.0; var bestWorkers=0; var bestReaders=0
        val candidates=mutableListOf<Triple<Int,Int,Double>>()
        var reference:String?=null
        val profiles=mutableListOf(8,6)
        var indexProfile=0
        while(indexProfile<profiles.size) {
            val workers=profiles[indexProfile++]
            val confirming=false
            val readerProfiles=listOf(4)
            if(usbFailed || stop.get() || android.os.SystemClock.elapsedRealtime()>=deadline) break
            val base=BaseContext(PropertyConfiguration(props))
            val test=base.withCredentials(ctx.credentials)
            val path=dir.trimEnd('/')+"/stream-"+java.util.UUID.randomUUID()+".partial"
            var owned=false
            val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
            try {
                stage("Streaming "+workers+" writers")
                SmbFile(path,test).use { file ->
                    guard(); file.createNewFile(); owned=true
                    val t=System.nanoTime()
                    jcifs.smb.SmbRandomAccessFile(file,"rw").use { it.setLength(sample) }
                    val md=MessageDigest.getInstance("SHA-256")
                    val buffers=List(workers){ByteArray(chunk)}
                    val pending=arrayOfNulls<java.util.concurrent.Future<Boolean>>(workers)
                    val handles=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                    try {
                        repeat(workers){ handles.add(jcifs.smb.SmbRandomAccessFile(file,"rw")) }
                        usbStage="USB open/init"; usbLba=0L
                        UsbRawDevice.open(usb,d).use { raw ->
                            raw.init()
                            require(raw.blockSize==512 && raw.capacityBytes==plan.capacity) { "USB geometry changed" }
                            val m=ByteArray(512)
                            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(m))
                            require(m.contentEquals(plan.mbr)) { "USB MBR changed" }
                            var pos=0L; var index=0; var tick=0L
                            while(pos<sample) {
                                guard()
                                val slot=index%workers
                                usbStage="SMB writer wait"
                                pending[slot]?.get()
                                val b=buffers[slot]; val n=minOf(chunk.toLong(),sample-pos).toInt()
                                usbStage="USB bulk read"; usbLba=pos/512
                                raw.blockDevice.read(pos/512,java.nio.ByteBuffer.wrap(b,0,n))
                                usbStage="SMB dispatch"
                                if(pos==0L) require(b.copyOfRange(0,512).contentEquals(m)) { "USB bulk MBR mismatch" }
                                md.update(b,0,n)
                                val offset=pos
                                pending[slot]=pool.submit(java.util.concurrent.Callable {
                                    guard(); val h=handles[slot]; h.seek(offset); h.write(b,0,n); true
                                })
                                pos+=n; index++
                                val now=android.os.SystemClock.elapsedRealtime()
                                if(now-tick>=500) { stage("Writers "+workers+" • USB queued "+pos/1048576+" / "+sample/1048576+" MiB • "+fmt(pos/1048576.0/((System.nanoTime()-t)/1e9))+" MiB/s"); tick=now }
                            }
                            usbStage="SMB final writer wait"
                            pending.forEach { it?.get() }
                            val last=ByteArray(512)
                            usbStage="USB final MBR"; usbLba=0L
                            raw.blockDevice.read(0,java.nio.ByteBuffer.wrap(last))
                            require(last.contentEquals(m)) { "USB MBR changed during read" }
                        }
                    } finally {
                        pool.shutdown()
                        while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                        var closeError:Exception?=null
                        handles.forEach { try { it.close() } catch(e:Exception) { closeError=e } }
                        closeError?.let { throw it }
                    }
                    usbStage="NAS verification"
                    val copySeconds=(System.nanoTime()-t)/1e9
                    val expected=hex(md)
                    if(reference==null) reference=expected
                    require(reference==expected) { "USB sample SHA changed between profiles" }
                    require(file.length()==sample) { "NAS length mismatch" }
                    for(readers in readerProfiles) {
                        if(stop.get() || android.os.SystemClock.elapsedRealtime()>=deadline) break
                        stage("Verify "+workers+" writers / "+readers+" readers")
                        val vt=System.nanoTime()
                        val verify=MessageDigest.getInstance("SHA-256")
                        val readChunk=1048576
                        val rb=List(readers){ByteArray(readChunk)}
                        val rh=mutableListOf<jcifs.smb.SmbRandomAccessFile>()
                        val rp=java.util.concurrent.Executors.newFixedThreadPool(readers)
                        var pos=0L
                        try {
                            repeat(readers){rh.add(jcifs.smb.SmbRandomAccessFile(file,"r"))}
                            while(pos<sample) {
                                guard()
                                val batch=mutableListOf<Pair<Int,java.util.concurrent.Future<Boolean>>>()
                                var next=pos
                                for(slot in 0 until readers) {
                                    if(next>=sample) break
                                    val offset=next
                                    val n=minOf(readChunk.toLong(),sample-next).toInt()
                                    batch.add(n to rp.submit(java.util.concurrent.Callable {
                                        guard(); val h=rh[slot]; h.seek(offset); h.readFully(rb[slot],0,n); true
                                    }))
                                    next+=n
                                }
                                for((slot,entry) in batch.withIndex()) {
                                    entry.second.get()
                                    verify.update(rb[slot],0,entry.first)
                                    pos+=entry.first
                                    if(pos% (16L*1048576)==0L || pos==sample) stage("Verify "+readers+" readers • "+pos/1048576+" / "+sample/1048576+" MiB • "+fmt(pos/1048576.0/((System.nanoTime()-vt)/1e9))+" MiB/s")
                                }
                            }
                        } finally {
                            rp.shutdown()
                            while(!rp.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                            var closeError:Exception?=null
                            rh.forEach { try { it.close() } catch(e:Exception){closeError=e} }
                            closeError?.let { throw it }
                        }
                        val verifySeconds=(System.nanoTime()-vt)/1e9
                        val actual=hex(verify)
                        val match=pos==sample && file.length()==sample && expected==actual
                        val mib=sample/1048576.0
                        val score=mib/(copySeconds+verifySeconds)
                        lines.add((if(confirming) "CONFIRM " else "SCREEN ")+"Writers="+workers+" Readers="+readers+" | "+(if(match) "MATCH" else "MISMATCH")+" | bytes="+pos+" | USB+write="+fmt(mib/copySeconds)+" verify="+fmt(mib/verifySeconds)+" combined="+fmt(score)+" MiB/s")
                        lines.add("Source SHA-256: "+expected+"; NAS SHA-256: "+actual)
                        if(match && !confirming) candidates.add(Triple(workers,readers,score))
                        if(confirming) {
                            if(match) {best=minOf(best,score);lines.add("Confirmed profile: "+workers+"/"+readers)}
                            else {best=0.0;lines.add("Confirmation failed")}
                        }
                    }

                }
            } catch(e:Exception) { if(usbStage.startsWith("USB") || e.message.orEmpty().contains("MAX_RECOVERY_ATTEMPTS")) usbFailed=true; lines.add("Writers="+workers+" | INCOMPLETE: stage="+usbStage+" last USB LBA="+usbLba+" "+e.javaClass.simpleName+" "+(e.message ?: "").take(200)); if(usbFailed) lines.add("USB failure: stopped remaining profiles; reattach before retry") }
            finally {
                pool.shutdown()
                while(!pool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS)) { }
                if(owned && runCatching { SmbFile(path,test).use { it.delete() } }.isFailure) lines.add("Cleanup failed: "+path)
                runCatching { base.close() }
            }
        }
        val winner=candidates.maxByOrNull { it.third }
        lines.add("Verified profiles: "+candidates.size+"/2")
        lines.add("Fastest observed verified writers/readers: "+(winner?.first ?: 0)+"/"+(winner?.second ?: 0))
        if(winner!=null) lines.add("Estimated full IMG USB+write+verify minutes: "+fmt(plan.bytes/1048576.0/winner.third/60))
        lines.add("End: "+if(usbFailed) "USB FAILURE" else if(candidates.size==2) "BOTH PROFILES MATCH" else "INCOMPLETE")
        lines.add("Elapsed seconds: "+(android.os.SystemClock.elapsedRealtime()-started)/1000)
        lines.add("Single USB reader; ordered source SHA; bounded reusable 256 KiB buffers; disjoint file offsets; ordered parallel full sample verification; reusable 1 MiB per reader. Read tests reuse the same temporary file; cache and order may bias results. Sample only; no automatic production changes. I/O may exceed time limit.")
        saveReport(lines.joinToString("\n"))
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
                            saveReport("PASS FULL RAW\n" + final.path + "\nBytes: " + a.first + "\nSHA-256: " + a.second)
                        }
                    }
                }
            }.show()
    }
    override fun onDestroy() { stop.set(true); super.onDestroy() }
}
