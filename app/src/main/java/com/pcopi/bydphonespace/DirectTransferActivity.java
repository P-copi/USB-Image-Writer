package com.pcopi.bydphonespace;

import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.*;
import android.net.*;
import android.provider.DocumentsContract;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static com.pcopi.bydphonespace.DirectTransferProtocol.*;

public final class DirectTransferActivity extends Activity {
    private static final int FILES=101, SOURCE=102, DEST=103, EXPORT=104;
    private static final int BG=0xff07101b, CARD=0xff16273a, TEXT=0xfff2f7fc, MUTED=0xffb5c8dc, CYAN=0xff4dc4ff;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<DirectTransferStorage.Item> selected=new ArrayList<>();
    private DirectTransferStorage storage;
    private DirectTransferStorage.Node root,exportNode;
    private Uri destination;
    private TextView selection,destinationLabel,status,explorerPath;
    private ProgressBar progress;
    private EditText host,code,pin;
    private LinearLayout body,explorerList;
    private Spinner bindAddress;
    private final List<Button> actions=new ArrayList<>();
    private volatile boolean busy,cancelled;
    private volatile Socket activeSocket;
    private volatile ServerSocket activeServer;
    private volatile CountDownLatch confirmation;
    private volatile boolean accepted;
    private volatile Thread taskThread;
    private boolean atHome;
    private AlertDialog confirmDialog;
    private boolean receiverMode;
    private long transferred,total,updateAt;
    private String current="";
    private int good,skipped,folders;
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}

    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        storage=new DirectTransferStorage(this);
        String saved=getPreferences(0).getString("destination",null);
        if(saved!=null)destination=Uri.parse(saved);
        try{root=destination==null?defaultRoot():storage.treeRoot(destination);}
        catch(Exception e){destination=null;try{root=defaultRoot();}catch(Exception ignored){}}
        home();
    }
    private DirectTransferStorage.Node defaultRoot()throws IOException{
        File base=getExternalFilesDir(null);
        if(base==null)base=getFilesDir();
        return storage.localRoot(new File(base,"BYD Transfer"));
    }
    private TextView label(String s,int size,int color){
        TextView t=new TextView(this);t.setText(s);t.setTextColor(color);t.setTextSize(size);t.setPadding(0,dp(5),0,dp(5));t.setTextIsSelectable(true);return t;
    }
    private void title(String s){body.addView(label(s,25,TEXT));}
    private Button button(String name,Runnable click,boolean lock){
        Button b=new Button(this);b.setAllCaps(false);b.setText(name);b.setTextSize(16);b.setMinHeight(dp(52));
        b.setOnClickListener(v->click.run());
        body.addView(b,new LinearLayout.LayoutParams(-1,-2));if(lock)actions.add(b);return b;
    }
    private void layout(){
        actions.clear();status=null;progress=null;explorerList=null;
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(BG);scroll.setFillViewport(true);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(20),dp(16),dp(20),dp(24));scroll.addView(body);
        setContentView(scroll);
        if(Build.VERSION.SDK_INT>=30)body.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(dp(20)+bars.left,dp(16)+bars.top,dp(20)+bars.right,dp(24)+bars.bottom);
            return insets;
        });
    }
    private void home(){
        layout();atHome=true;title("ส่งไฟล์ผ่าน Wi-Fi");
        body.addView(label("BYD Phone Space V0.7.5 • Direct Transfer",14,CYAN));
        body.addView(label("เปิด Hotspot ที่มือถือ แล้วเชื่อม Wi-Fi จากจอรถ ใช้แอปเดียวกันทั้งสองเครื่อง ควรจอดรถก่อนใช้งาน",16,MUTED));
        button("ส่งจากมือถือ",()->showMode(false),false);
        button("รับที่จอรถ",()->showMode(true),false);
        button("Explorer • ดูไฟล์ที่รับ",()->showExplorer(root,new ArrayList<>()),false);
        button("กลับเมนูหลัก",this::finish,false);
    }
    private EditText edit(String hint,String initial){
        EditText e=new EditText(this);e.setSingleLine(true);e.setTextColor(TEXT);e.setHintTextColor(MUTED);e.setHint(hint);e.setText(initial);body.addView(e);return e;
    }
    private void showMode(boolean receive){
        receiverMode=receive;layout();atHome=false;title(receive?"รับไฟล์ที่จอรถ":"ส่งไฟล์จากมือถือ");
        body.addView(label(receive?"เชื่อม Hotspot ของมือถือก่อน แล้วกรอก IP / รหัสที่แสดงบนมือถือ":"เลือกไฟล์หรือโฟลเดอร์ แล้วเปิดรอรับการเชื่อมต่อจากรถ",15,MUTED));
        if(receive){
            destinationLabel=label(destinationText(),15,TEXT);body.addView(destinationLabel);
            button("เลือกโฟลเดอร์ปลายทาง",()->pickTree(DEST,true),true);
            button("ใช้พื้นที่จัดเก็บของแอป",()->{
                try{root=defaultRoot();destination=null;getPreferences(0).edit().remove("destination").apply();destinationLabel.setText(destinationText());}
                catch(Exception e){error(e);}
            },true);
            host=edit("IP ของมือถือ",wifiGateway());
            host.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
            body.addView(label("พอร์ต "+PORT+" • IP สามารถดูจากหน้าส่งบนมือถือ",13,MUTED));
            code=edit("รหัส TLS 16 ตัว (A–F / 0–9)","");
            code.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            pin=edit("PIN 6 หลัก","");pin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            button("เชื่อมต่อและรับไฟล์",this::startReceive,true);
            button("Explorer • ดูไฟล์ที่รับ",()->showExplorer(root,new ArrayList<>()),true);
        }else{
            selection=label(summary(),15,TEXT);body.addView(selection);
            button("เลือกไฟล์ / รูป / APK (หลายไฟล์)",this::pickFiles,true);
            button("เลือกทั้งโฟลเดอร์ (รวมโฟลเดอร์ย่อย)",()->pickTree(SOURCE,false),true);
            button("ล้างรายการที่เลือก",()->{selected.clear();selection.setText(summary());},true);
            body.addView(label("IP ที่ใช้เชื่อมต่อ",14,MUTED));
            List<String> addresses=localAddresses();
            addresses.add(0,"อัตโนมัติ (IP Gateway ของรถ)");
            bindAddress=new Spinner(this);ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,addresses);
            bindAddress.setAdapter(adapter);body.addView(bindAddress);
            button("เริ่มส่ง • แสดงรหัสจับคู่",this::startSend,true);
        }
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(1000);body.addView(progress);
        status=label("พร้อม",16,TEXT);body.addView(status);
        button("หยุด / ยกเลิก",this::cancel,false);
        button("กลับ",()->{if(!busy)home();else toast("กรุณาหยุดการทำงานก่อน");},false);
    }
    private String destinationText(){
        return root==null?"ยังไม่มีโฟลเดอร์ปลายทาง":"ปลายทาง: "+(destination==null?"BYD Transfer (พื้นที่ของแอป)":root.name+" (โฟลเดอร์ที่เลือก)");
    }
    private void pickFiles(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(i,FILES);}catch(Exception e){error(e);}
    }
    private void pickTree(int request,boolean write){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|(write?Intent.FLAG_GRANT_WRITE_URI_PERMISSION:0));
        try{startActivityForResult(i,request);}catch(Exception e){
            toast("เครื่องนี้ไม่เปิดตัวเลือกโฟลเดอร์ Android • ใช้พื้นที่จัดเก็บของแอปแทน");
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null)return;
        if(request==DEST){
            Uri u=data.getData();if(u==null)return;
            try{
                DirectTransferStorage.Node next=storage.treeRoot(u);
                if(!next.dir)throw new IOException("กรุณาเลือกโฟลเดอร์");
                int grants=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if((grants&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0)throw new IOException("ไม่ได้รับสิทธิ์เขียน");
                getContentResolver().takePersistableUriPermission(u,grants);
                root=next;destination=u;getPreferences(0).edit().putString("destination",u.toString()).apply();
                destinationLabel.setText(destinationText());
            }catch(Exception e){error(e);}
        }else if(request==FILES||request==SOURCE){
            final List<Uri> uris=new ArrayList<>();
            if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());
            else if(data.getData()!=null)uris.add(data.getData());
            if(uris.isEmpty())return;
            runJob(()->{
                List<DirectTransferStorage.Item> next=new ArrayList<>();
                for(Uri u:uris){check();if(request==SOURCE)next.addAll(storage.folder(u));else next.add(storage.source(u));}
                validateEntries(entries(next));check();
                selected.clear();selected.addAll(next);
                ui(()->selection.setText(summary()));
                return "เลือกแล้ว "+next.size()+" รายการ (แทนที่รายการที่เลือกก่อนหน้า)";
            });
        }else if(request==EXPORT&&exportNode!=null&&data.getData()!=null){
            final DirectTransferStorage.Node item=exportNode;final Uri output=data.getData();
            runJob(()->{
                try(InputStream in=storage.open(item);OutputStream out=getContentResolver().openOutputStream(output,"w")){
                    if(out==null)throw new IOException("เปิดไฟล์ปลายทางไม่ได้");
                    DirectTransferStorage.copy(in,out);
                }return "ส่งออกไฟล์แล้ว";
            });
        }
    }
    private String summary(){
        int n=0,d=0;long size=0;boolean unknown=false;
        for(DirectTransferStorage.Item item:selected){if(item.entry.directory)d++;else{n++;if(item.entry.size<0)unknown=true;else size+=item.entry.size;}}
        StringBuilder s=new StringBuilder(n+" ไฟล์ • "+d+" โฟลเดอร์ • "+human(size)+(unknown?" + ขนาดไม่ทราบ":""));
        for(int i=0;i<Math.min(7,selected.size());i++)s.append("\n").append(selected.get(i).entry.path);
        if(selected.size()>7)s.append("\n…");
        return s.toString();
    }
    private static List<Entry> entries(List<DirectTransferStorage.Item> selected){
        List<Entry> result=new ArrayList<>();for(DirectTransferStorage.Item i:selected)result.add(i.entry);return result;
    }
    private static String human(long n){return String.format(Locale.ROOT,"%.2f MB",n/1048576.0);}
    private static List<String> localAddresses(){
        List<String> a=new ArrayList<>();
        try{
            for(Enumeration<NetworkInterface> en=NetworkInterface.getNetworkInterfaces();en.hasMoreElements();){
                NetworkInterface ni=en.nextElement();
                if(!ni.isUp()||ni.isLoopback())continue;
                for(Enumeration<InetAddress> ip=ni.getInetAddresses();ip.hasMoreElements();){
                    InetAddress addr=ip.nextElement();
                    if(privateV4(addr)&&!a.contains(addr.getHostAddress()))a.add(addr.getHostAddress());
                }
            }
        }catch(Exception ignored){}
        return a;
    }
    private static boolean privateV4(InetAddress address){return address instanceof Inet4Address&&address.isSiteLocalAddress();}
    private Network wifiNetwork(){
        try{
            ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            for(Network n:cm.getAllNetworks()){
                NetworkCapabilities c=cm.getNetworkCapabilities(n);
                if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return n;
            }
        }catch(Exception ignored){}
        return null;
    }
    private String wifiGateway(){
        try{
            ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);Network wifi=wifiNetwork();
            if(wifi!=null){
                LinkProperties props=cm.getLinkProperties(wifi);
                if(props!=null)for(RouteInfo route:props.getRoutes())
                    if(route.isDefaultRoute()&&privateV4(route.getGateway()))return route.getGateway().getHostAddress();
            }
        }catch(Exception ignored){}
        return "";
    }
    private void startSend(){
        if(selected.isEmpty()){toast("กรุณาเลือกไฟล์ก่อน");return;}
        final ArrayList<DirectTransferStorage.Item> batch=new ArrayList<>(selected);
        final Object address=bindAddress.getSelectedItem();
        final String ip=address==null?"":address.toString();
        runJob(()->sendBatch(batch,ip));
    }
    private void startReceive(){
        if(root==null){toast("กรุณาเลือกโฟลเดอร์ปลายทาง");return;}
        final DirectTransferStorage.Node target=root;
        String ip=host.getText().toString().trim(),fingerprint=code.getText().toString().trim().replace("-","").replace(" ","").toUpperCase(Locale.ROOT),secret=pin.getText().toString().trim();
        if(!ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")||!fingerprint.matches("[0-9A-F]{16}")||!secret.matches("[0-9]{6}")){
            toast("กรุณากรอก IP, รหัส TLS 16 ตัว และ PIN 6 หลักให้ครบ");return;
        }
        runJob(()->receiveBatch(target,ip,fingerprint,secret));
    }
    private interface Job{String go()throws Exception;}
    private void runJob(Job job){
        if(busy)return;
        busy=true;cancelled=false;accepted=false;transferred=0;total=0;updateAt=0;good=skipped=folders=0;current="";
        for(Button b:actions)b.setEnabled(false);
        if(progress!=null){progress.setProgress(0);progress.setIndeterminate(true);}
        report("กำลังเตรียม...");
        worker.submit(()->{
            taskThread=Thread.currentThread();
            String outcome;
            try {outcome=job.go();}
            catch(Exception e){outcome=(cancelled?"ยกเลิกแล้ว":"ไม่สำเร็จ: "+describe(e))+"\nรับ/ส่งสำเร็จ "+good+" • ข้าม "+skipped+" • โฟลเดอร์ "+folders;}
            finally{
                closeNetwork();confirmation=null;taskThread=null;Thread.interrupted();
            }
            final String result=outcome;
            ui(()->{
                busy=false;
                for(Button b:actions)b.setEnabled(true);
                if(progress!=null)progress.setIndeterminate(false);
                report(result);
            });
        });
    }
    private String sendBatch(List<DirectTransferStorage.Item> batch,String ip)throws Exception{
        List<Entry> manifest=entries(batch);validateEntries(manifest);setTotal(manifest);
        try(DirectTransferTls tls=new DirectTransferTls()){
            try(SSLServerSocket server=(SSLServerSocket)tls.context.getServerSocketFactory().createServerSocket()){
                activeServer=server;server.setReuseAddress(true);server.setEnabledProtocols(DirectTransferTls.protocols(server.getSupportedProtocols()));
                InetAddress bind=ip.startsWith("อัตโนมัติ")?null:InetAddress.getByName(ip);
                if(bind!=null&&!privateV4(bind))throw new IOException("เลือก IP เครือข่ายส่วนตัวเท่านั้น");
                check();server.bind(new InetSocketAddress(bind,PORT),1);server.setSoTimeout(1000);
                report("รอจอรถเชื่อมต่อ (ไม่เกิน 10 นาที)\nIP: "+(bind==null?"ใช้ IP Gateway บนจอรถ":ip)+"\nพอร์ต: "+PORT+"\nรหัส TLS: "+tls.fingerprint+"\nPIN: "+tls.pin+"\nห้ามส่งรหัสให้ผู้อื่น");
                long deadline=SystemClock.elapsedRealtime()+600000;int attempts=0;
                while(SystemClock.elapsedRealtime()<deadline&&attempts<5){
                    check();SSLSocket peer;
                    try{peer=(SSLSocket)server.accept();}catch(SocketTimeoutException timeout){continue;}
                    activeSocket=peer;
                    try(SSLSocket s=peer){
                        if(!privateV4(s.getInetAddress())||!privateV4(s.getLocalAddress()))continue;
                        s.setSoTimeout(15000);s.setEnabledProtocols(DirectTransferTls.protocols(s.getSupportedProtocols()));s.startHandshake();
                        DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
                        DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                        boolean auth=MAGIC.equals(in.readUTF())&&MessageDigest.isEqual(tls.pin.getBytes(java.nio.charset.StandardCharsets.US_ASCII),in.readUTF().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                        out.writeBoolean(auth);out.flush();
                        if(!auth){attempts++;continue;}
                        // Pairing succeeded: close the listener and transfer to this one peer only.
                        server.close();s.setSoTimeout(120000);
                        writeManifest(out,manifest);
                        if(!in.readBoolean())return "จอรถยกเลิกการรับไฟล์";
                        for(DirectTransferStorage.Item item:batch){
                            check();Entry entry=item.entry;current=entry.path;int decision=in.readUnsignedByte();
                            if(decision==0){if(entry.directory)folders++;else skipped++;continue;}
                            if(decision!=1||entry.directory)throw new IOException("จอรถไม่สามารถเตรียมปลายทางได้");
                            try(InputStream source=storage.open(item.uri)){sendFile(source,out,entry.size,this::bytes);}
                            if(!in.readBoolean())throw new IOException("จอรถตรวจสอบหรือบันทึกไฟล์ไม่สำเร็จ: "+entry.path);
                            good++;report("ยืนยัน SHA-256 แล้ว: "+entry.path+"\nผ่าน "+good+" • ข้าม "+skipped);
                        }
                        if(!in.readBoolean())throw new IOException("จอรถไม่ได้ยืนยันการจบงาน");
                        return finishText();
                    }catch(Exception e){
                        if(server.isClosed()||cancelled)throw e;
                        attempts++;
                        // Failed handshake/authentication does not reveal files.
                    }finally{activeSocket=null;}
                }
                throw new IOException(attempts>=5?"จับคู่ไม่สำเร็จ 5 ครั้ง":"หมดเวลารอการเชื่อมต่อ");
            }
        }
    }
    private String receiveBatch(DirectTransferStorage.Node root,String ip,String fingerprint,String secret)throws Exception{
        InetAddress address=InetAddress.getByName(ip);
        if(!privateV4(address))throw new IOException("IP ต้องอยู่ในเครือข่ายส่วนตัว");
        Network wifi=wifiNetwork();Socket raw=wifi==null?new Socket():wifi.getSocketFactory().createSocket();
        activeSocket=raw;check();
        try(Socket socket=raw){
            socket.connect(new InetSocketAddress(address,PORT),15000);socket.setSoTimeout(15000);
            SSLContext context=DirectTransferTls.client(fingerprint);
            try(SSLSocket s=(SSLSocket)context.getSocketFactory().createSocket(socket,ip,PORT,true)){
                activeSocket=s;s.setEnabledProtocols(DirectTransferTls.protocols(s.getSupportedProtocols()));s.setSoTimeout(120000);s.startHandshake();check();
                DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
                out.writeUTF(MAGIC);out.writeUTF(secret);out.flush();
                if(!in.readBoolean())throw new IOException("PIN ไม่ถูกต้อง");
                List<Entry> manifest=readManifest(in);setTotal(manifest);
                boolean approved=confirm(manifest);out.writeBoolean(approved);out.flush();
                if(!approved)return "ยกเลิกโดยยังไม่ได้รับไฟล์";
                File cache=getExternalCacheDir();if(cache==null)cache=getCacheDir();
                for(Entry e:manifest){
                    check();current=e.path;
                    if(e.directory){
                        storage.ensureDirectory(root,e.path);folders++;out.writeByte(0);out.flush();continue;
                    }
                    DirectTransferStorage.Target target=storage.target(root,e.path);
                    if(target==null){out.writeByte(0);out.flush();skipped++;continue;}
                    if(e.size>=0&&cache.getUsableSpace()<e.size)throw new IOException("พื้นที่พักไฟล์ไม่เพียงพอ");
                    File stage=File.createTempFile("byd-transfer-",".part",cache);
                    try{
                        out.writeByte(1);out.flush();byte[] digest;
                        try(FileOutputStream stream=new FileOutputStream(stage)){
                            digest=receiveFile(in,stream,e.size,this::bytes);stream.getFD().sync();
                        }
                        check();report("กำลังตรวจสอบและบันทึก: "+e.path);storage.publish(target,stage,e.mime,digest);good++;
                        out.writeBoolean(true);out.flush();
                        report("รับและตรวจ SHA-256 แล้ว: "+e.path+"\nผ่าน "+good+" • ข้าม "+skipped);
                    }finally{stage.delete();}
                }
                out.writeBoolean(true);out.flush();return finishText();
            }
        }
    }
    private boolean confirm(List<Entry> manifest)throws InterruptedException{
        int files=0,dirs=0;StringBuilder preview=new StringBuilder();
        for(Entry e:manifest){if(e.directory)dirs++;else files++;if(preview.length()<400)preview.append(e.path).append("\n");}
        final String message=files+" ไฟล์ • "+dirs+" โฟลเดอร์ • "+(total<0?"ไม่ทราบขนาดทั้งหมด":human(total))+"\n\n"+preview+"\nจะข้ามชื่อที่มีอยู่แล้ว ไม่เขียนทับ";
        CountDownLatch latch=new CountDownLatch(1);confirmation=latch;accepted=false;
        ui(()->{
            if(cancelled){latch.countDown();return;}
            confirmDialog=new AlertDialog.Builder(this).setTitle("ยืนยันรับไฟล์").setMessage(message)
                .setPositiveButton("รับไฟล์",(d,w)->{accepted=true;latch.countDown();})
                .setNegativeButton("ยกเลิก",(d,w)->latch.countDown()).setOnCancelListener(d->latch.countDown()).show();
        });
        boolean completed=latch.await(90,TimeUnit.SECONDS);
        ui(()->{if(confirmDialog!=null){confirmDialog.dismiss();confirmDialog=null;}});
        confirmation=null;return completed&&accepted&&!cancelled;
    }
    private void setTotal(List<Entry> manifest){
        total=0;for(Entry e:manifest){if(e.size<0){total=-1;break;}total+=e.size;}
    }
    private void bytes(long n)throws IOException {
        check();transferred+=n;
        if(transferred>MAX_TOTAL)throw new IOException("เกินขนาดรวมที่อนุญาต");
        long now=SystemClock.elapsedRealtime();
        if(now-updateAt<300)return;updateAt=now;
        final String line=current+"\nโอนแล้ว "+human(transferred)+" • ผ่าน "+good+" • ข้าม "+skipped;
        final int value=total>0?(int)Math.min(1000L,transferred*1000L/total):0;final boolean indeterminate=total<=0;
        ui(()->{if(progress!=null){progress.setIndeterminate(indeterminate);progress.setProgress(value);}report(line);});
    }
    private String finishText(){
        ui(()->{if(progress!=null){progress.setIndeterminate(false);progress.setProgress(1000);}});
        return "เสร็จสิ้น\nSHA-256 ผ่าน "+good+" ไฟล์ • ข้ามชื่อซ้ำ "+skipped+" • โฟลเดอร์ "+folders+"\nโอนข้อมูล "+human(transferred);
    }
    private void check()throws IOException{if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");}
    private void closeNetwork(){
        Socket s=activeSocket;ServerSocket server=activeServer;
        try{if(s!=null)s.close();}catch(Exception ignored){}
        try{if(server!=null)server.close();}catch(Exception ignored){}
        activeSocket=null;activeServer=null;
    }
    private void cancel(){
        if(!busy)return;cancelled=true;CountDownLatch latch=confirmation;if(latch!=null)latch.countDown();
        closeNetwork();Thread t=taskThread;if(t!=null)t.interrupt();if(confirmDialog!=null){confirmDialog.dismiss();confirmDialog=null;}
        report("กำลังหยุด…");
    }
    private void showExplorer(DirectTransferStorage.Node folder,List<DirectTransferStorage.Node> parents){
        if(folder==null){toast("ไม่พบโฟลเดอร์");return;}
        layout();atHome=false;title("Explorer • ไฟล์ที่รับ");
        StringBuilder p=new StringBuilder();
        for(DirectTransferStorage.Node n:parents)p.append(n.name).append(" / ");
        p.append(folder.name);explorerPath=label(p.toString(),16,CYAN);body.addView(explorerPath);
        if(!parents.isEmpty())button("↑ โฟลเดอร์ก่อนหน้า",()->{
            List<DirectTransferStorage.Node> path=new ArrayList<>(parents);DirectTransferStorage.Node previous=path.remove(path.size()-1);showExplorer(previous,path);
        },true);
        button("รีเฟรช",()->showExplorer(folder,parents),true);
        button("กลับหน้าแรก",()->{if(!busy)home();},true);
        explorerList=new LinearLayout(this);explorerList.setOrientation(LinearLayout.VERTICAL);body.addView(explorerList);
        status=label("กำลังอ่านรายการ...",14,MUTED);body.addView(status);progress=null;
        runJob(()->{
            List<DirectTransferStorage.Node> nodes=storage.children(folder);check();
            ui(()->renderExplorerPage(folder,parents,nodes,0));
            return nodes.size()+" รายการ";
        });
    }
    private void renderExplorerPage(DirectTransferStorage.Node folder,List<DirectTransferStorage.Node> parents,List<DirectTransferStorage.Node> nodes,int page){
        explorerList.removeAllViews();
        final int pageSize=100; int from=page*pageSize,end=Math.min(nodes.size(),from+pageSize);
        if(nodes.size()>pageSize){
            TextView info=label("หน้า "+(page+1)+" / "+((nodes.size()+pageSize-1)/pageSize),14,CYAN);
            explorerList.addView(info);
            LinearLayout buttons=new LinearLayout(this);
            Button prev=new Button(this),next=new Button(this);
            prev.setText("ก่อนหน้า");next.setText("ถัดไป");prev.setEnabled(page>0);next.setEnabled(end<nodes.size());
            prev.setOnClickListener(v->renderExplorerPage(folder,parents,nodes,page-1));
            next.setOnClickListener(v->renderExplorerPage(folder,parents,nodes,page+1));
            buttons.addView(prev,new LinearLayout.LayoutParams(0,-2,1));buttons.addView(next,new LinearLayout.LayoutParams(0,-2,1));explorerList.addView(buttons);
        }
        for(DirectTransferStorage.Node node:nodes.subList(from,end)){
                    Button b=new Button(this);b.setAllCaps(false);b.setTextSize(16);b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                    b.setText((node.dir?"📁 ":"• ")+node.name+(node.dir?"":"\n"+(node.size<0?"ขนาดไม่ทราบ":human(node.size))));
                    b.setMinHeight(dp(52));explorerList.addView(b,new LinearLayout.LayoutParams(-1,-2));
                    b.setOnClickListener(v->{
                        if(busy)return;
                        if(node.dir){List<DirectTransferStorage.Node> path=new ArrayList<>(parents);path.add(folder);showExplorer(node,path);}
                        else showItem(node);
                    });
        }
    }
    private void showItem(DirectTransferStorage.Node node){
        new AlertDialog.Builder(this).setTitle(node.name).setMessage(node.mime+"\n"+(node.size<0?"":human(node.size)))
            .setPositiveButton(node.mime.startsWith("image/")?"ดูรูป":"ส่งออกไฟล์",(d,w)->{if(node.mime.startsWith("image/"))preview(node);else export(node);})
            .setNeutralButton(node.mime.startsWith("image/")?"ส่งออกไฟล์":"ปิด",(d,w)->{if(node.mime.startsWith("image/"))export(node);})
            .setNegativeButton("ยกเลิก",null).show();
    }
    private void preview(DirectTransferStorage.Node node){
        runJob(()->{
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
            try(InputStream in=storage.open(node)){BitmapFactory.decodeStream(in,null,options);}
            if(options.outWidth<=0||options.outHeight<=0)throw new IOException("ไม่สามารถอ่านรูปนี้ได้");
            int scale=1;while(options.outWidth/scale>2000||options.outHeight/scale>2000)scale*=2;
            options.inJustDecodeBounds=false;options.inSampleSize=scale;Bitmap bmp;
            try(InputStream in=storage.open(node)){bmp=BitmapFactory.decodeStream(in,null,options);}
            if(bmp==null)throw new IOException("ไม่สามารถแสดงรูปนี้ได้");
            ui(()->{
                ImageView view=new ImageView(this);view.setImageBitmap(bmp);view.setAdjustViewBounds(true);view.setScaleType(ImageView.ScaleType.FIT_CENTER);
                view.setMaxHeight(getResources().getDisplayMetrics().heightPixels*2/3);
                AlertDialog d=new AlertDialog.Builder(this).setTitle(node.name).setView(view).setPositiveButton("ปิด",null).create();
                d.setOnDismissListener(x->{view.setImageDrawable(null);bmp.recycle();});d.show();
            });
            return node.name;
        });
    }
    private void export(DirectTransferStorage.Node node){
        exportNode=node;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType(node.mime);i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_TITLE,node.name);
        try{startActivityForResult(i,EXPORT);}catch(Exception e){error(e);}
    }
    private void ui(Runnable r){runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())r.run();});}
    private void report(String s){ui(()->{if(status!=null)status.setText(s);});}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void error(Exception e){toast(describe(e));}
    private String describe(Exception e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    @Override public void onBackPressed(){if(busy){cancel();return;}if(atHome)finish();else home();}
    @Override protected void onStop(){super.onStop();if(busy)cancel();}
    @Override protected void onDestroy(){cancel();worker.shutdownNow();super.onDestroy();}
}
