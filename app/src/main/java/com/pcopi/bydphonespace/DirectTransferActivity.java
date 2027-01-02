package com.pcopi.bydphonespace;

import android.app.*;
import android.os.*;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.LruCache;
import android.content.*;
import android.graphics.*;
import android.net.*;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static com.pcopi.bydphonespace.DirectTransferProtocol.*;

public final class DirectTransferActivity extends Activity {
    private static final int FILES=101, SOURCE=102, DEST=103, BROWSE_TREE=105, COPY_TREE=106, SHARED_ACCESS=107;
    private static final int BG=0xff07101b, CARD=0xff16273a, TEXT=0xfff2f7fc, MUTED=0xffb5c8dc, CYAN=0xff4dc4ff;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<DirectTransferStorage.Item> selected=new ArrayList<>();
    private DirectTransferStorage storage;
    private DirectTransferStorage.Node root,pendingCopy;
    private String destinationKind="app";
    private final Map<Uri,Integer> sessionTreeGrants=new HashMap<>();
    private Uri destination;
    private TextView selection,destinationLabel,status,explorerPath;
    private ProgressBar progress;
    private LinearLayout body;
    private GridView galleryGrid;
    private DirectTransferGallery galleryAdapter;
    private DirectTransferStorage.Node galleryFolder;
    private List<DirectTransferStorage.Node> galleryParents=new ArrayList<>(),galleryNodes=new ArrayList<>();
    private int galleryPosition;
    private boolean inGallery,inViewer,inFolderPicker,inCoverPicker;
    private DirectTransferCoverIndex coverIndex;
    private DirectTransferStorage.Node coverOwner;
    private List<DirectTransferStorage.Node> coverCandidates=new ArrayList<>();
    private static final String COVER_PREFS="byd_folder_covers_v1";
    private Uri sourceTree;
    private boolean sharedPicker;
    private File sharedScope;
    private String sharedScopeKey=Environment.DIRECTORY_DOWNLOADS;
    private final Map<String,Boolean> checkedKinds=new HashMap<>();
    private List<DirectTransferStorage.Node> sourceTrail=new ArrayList<>(),sourceFolders=new ArrayList<>();
    private final DirectTransferFolderPlan.Selection folderChecks=new DirectTransferFolderPlan.Selection();
    private ListView sourceList;
    private CheckBox currentFolderCheck;
    private TextView sourcePathLabel,checkedLabel;
    private DirectTransferSourceAdapter sourceAdapter;
    private int sourcePosition,sourceOffset;
    private Button sourceApply,sourceAdd,sourceSelectAll,sourceClear,sourceUp;
    private boolean updatingChecks;
    private final ExecutorService thumbnailWorker=new ThreadPoolExecutor(2,2,0L,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<Runnable>(96));
    private final ExecutorService viewerWorker=Executors.newSingleThreadExecutor();
    private final LruCache<String,Bitmap> thumbnailCache=DirectTransferGallery.newCache();
    private Future<?> viewerTask;
    private int viewerGeneration,viewerIndex;
    private List<DirectTransferStorage.Node> viewerImages=new ArrayList<>();
    private ZoomImageView viewerImage;
    private TextView viewerTitle,viewerInfo;
    private Button viewerPrev,viewerNext,viewerScan;
    private LinearLayout viewerBar,viewerBottom;
    private boolean viewerFromSource,scanMode;
    private float previousBrightness;
    private int previousSystemUi;
    private DirectTransferGallery.Detail viewerDetail;
    private Bitmap viewerBitmap;
    private final List<Button> actions=new ArrayList<>();
    private volatile boolean busy,cancelled;
    private volatile Socket activeSocket;
    private volatile ServerSocket activeServer;
    private volatile CountDownLatch confirmation;
    private volatile boolean accepted;
    private volatile Thread taskThread;
    private boolean atHome,directEntry;
    private AlertDialog confirmDialog;
    private long transferred,total,updateAt;
    private String current="";
    private int good,skipped,folders;
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}

    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        storage=new DirectTransferStorage(this);
        coverIndex=new DirectTransferCoverIndex(getSharedPreferences(COVER_PREFS,MODE_PRIVATE).getAll());
        String saved=getPreferences(0).getString("destination",null);
        if(saved!=null)destination=Uri.parse(saved);
        destinationKind=getPreferences(0).getString("destination_kind",destination==null?"app":"folder");
        try{
            if("downloads".equals(destinationKind))root=storage.downloadsRoot();
            else if("folder".equals(destinationKind)&&destination!=null)root=storage.treeRoot(destination);
            else if("usb_direct".equals(destinationKind))root=restoreUsb(getPreferences(0).getString("usb_key",""));
            else root=restoreAppFolder();
        }catch(Exception e){root=null;/* do not silently redirect a missing USB to internal storage */}
        String mode=getIntent()==null?null:getIntent().getStringExtra("direct_mode");
        directEntry="explorer".equals(mode)||"send".equals(mode)||"receive".equals(mode);
        if("explorer".equals(mode)){home();openExplorer();}else if("send".equals(mode))showMode(false);
        else if("receive".equals(mode))showMode(true);else home();
    }
    private DirectTransferStorage.Node defaultRoot()throws IOException{
        File base=getExternalFilesDir(null);
        if(base==null)base=getFilesDir();
        return storage.localRoot(new File(base,"BYD Transfer"));
    }
    private DirectTransferStorage.Node restoreAppFolder()throws IOException{
        File base=defaultRoot().file;
        String path=getPreferences(0).getString("app_receive_folder","");
        return storage.localRoot(DirectTransferFileOps.resolveFolder(base,path));
    }
    private boolean isAppNode(DirectTransferStorage.Node node){
        try{return node!=null&&node.file!=null&&DirectTransferFileOps.managed(defaultRoot().file,node.file,true)!=null;}
        catch(Exception e){return false;}
    }
    private String appPath(DirectTransferStorage.Node folder)throws IOException{
        String relative=DirectTransferFileOps.relativeFolder(defaultRoot().file,folder.file);
        return "BYD Transfer"+(relative.isEmpty()?"":" / "+relative.replace("/"," / "));
    }
    private void useAppDestination(DirectTransferStorage.Node folder)throws IOException{
        String relative=DirectTransferFileOps.relativeFolder(defaultRoot().file,folder.file);
        if(!relative.isEmpty())validatePath(relative);
        root=folder;destination=null;destinationKind="app";
        getPreferences(0).edit().putString("destination_kind","app").putString("app_receive_folder",relative)
            .remove("destination").remove("usb_key").apply();
        if(destinationLabel!=null)destinationLabel.setText(destinationText());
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
    private Button primary(String name,Runnable click,boolean lock){
        Button b=button(name,click,lock);
        b.setTextSize(19);b.setMinHeight(dp(62));
        b.setTextColor(0xff07101b);
        b.setBackgroundTintList(new android.content.res.ColorStateList(
            new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
            new int[]{0xff718096,CYAN}));
        return b;
    }
    private void closeGallery(){
        if(galleryAdapter!=null){galleryAdapter.close();galleryAdapter=null;}
        if(galleryGrid!=null){galleryGrid.setAdapter(null);galleryGrid=null;}
        if(thumbnailWorker instanceof ThreadPoolExecutor)((ThreadPoolExecutor)thumbnailWorker).purge();
    }
    private void closeViewer(){
        if(scanMode)setScanMode(false);
        viewerGeneration++;
        if(viewerTask!=null){viewerTask.cancel(true);viewerTask=null;}
        if(viewerImage!=null){viewerImage.setImageDrawable(null);viewerImage=null;}
        if(viewerBitmap!=null){viewerBitmap.recycle();viewerBitmap=null;}
        inViewer=false;viewerDetail=null;viewerFromSource=false;viewerBar=null;viewerBottom=null;viewerScan=null;viewerTitle=null;viewerInfo=null;viewerPrev=null;viewerNext=null;
    }
    private void closeSourcePicker(){
        if(sourceAdapter!=null){sourceAdapter.close();sourceAdapter=null;}
        if(sourceList!=null){sourceList.setAdapter(null);sourceList=null;}
        if(thumbnailWorker instanceof ThreadPoolExecutor)((ThreadPoolExecutor)thumbnailWorker).purge();
    }
    private void clearScreens(){
        closeSourcePicker();closeGallery();closeViewer();inGallery=false;inFolderPicker=false;inCoverPicker=false;
        actions.clear();status=null;progress=null;
    }
    private void applyInsets(View view,int left,int top,int right,int bottom){
        view.setPadding(dp(left),dp(top),dp(right),dp(bottom));
        if(Build.VERSION.SDK_INT>=30)view.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(dp(left)+bars.left,dp(top)+bars.top,dp(right)+bars.right,dp(bottom)+bars.bottom);return insets;
        });
    }
    private void layout(){
        clearScreens();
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
        body.addView(label("BYD Phone Space V0.7.12 • ดูรูปและสแกน QR",14,CYAN));
        body.addView(label("เปิด Hotspot ที่มือถือ แล้วเชื่อม Wi-Fi จากจอรถ ใช้แอปเดียวกันทั้งสองเครื่อง ควรจอดรถก่อนใช้งาน",16,MUTED));
        primary("Explorer • ดูรูป / QR ชาร์จ EV",this::openExplorer,false);
        primary("ส่งจากมือถือ",()->showMode(false),false);
        primary("รับที่จอรถ",()->showMode(true),false);
        button("กลับเมนูหลัก",this::finish,false);
    }
    private void showMode(boolean receive){
        layout();atHome=false;title(receive?"รับไฟล์ที่จอรถ":"ส่งไฟล์จากมือถือ");
        body.addView(label(receive?"เชื่อม Hotspot ของมือถือ แล้วกดค้นหามือถืออัตโนมัติ ไม่ต้องกรอก IP หรือรหัส":"เลือกไฟล์หรือโฟลเดอร์ แล้วกดพร้อมส่ง จากนั้นค้นหาจากจอรถ",15,MUTED));
        if(receive){
            destinationLabel=label(destinationText(),15,TEXT);body.addView(destinationLabel);
            primary("เลือกโฟลเดอร์รับไฟล์ในแอป",this::pickReceiveFolder,true);
            primary("ค้นหามือถืออัตโนมัติ",()->startReceive(null),true);
            body.addView(label("เมื่อพบมือถือ ให้ตรวจว่ารหัส 6 หลักตรงกันทั้งสองหน้าจอ แล้วกดตรงกัน ไม่ต้องพิมพ์รหัส",14,CYAN));
            button("⋯ เครื่องมือรับไฟล์เพิ่มเติม",()->transferTools(true),true);
            button("Explorer • ดูรูปและไฟล์",this::openExplorer,true);
        }else{
            selection=label(summary(),15,TEXT);body.addView(selection);
            primary("เลือกไฟล์และโฟลเดอร์ ✓",this::openSharedPicker,true);
            body.addView(label("เปิด Download / DCIM โดยตรง • ติ๊กหลายรายการแล้วกดตกลง",14,CYAN));
            button("ล้างรายการที่เลือก",()->{selected.clear();selection.setText(summary());},true);
            primary("พร้อมส่ง • รอจอรถค้นหา",this::startSend,true);
            body.addView(label("ไม่ต้องเลือก IP • รอรหัสยืนยันที่แสดงบนทั้งสองเครื่อง",14,CYAN));
            button("⋯ เครื่องมือส่งไฟล์เพิ่มเติม",()->transferTools(false),true);
        }
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(1000);body.addView(progress);
        status=label("พร้อม",16,TEXT);body.addView(status);
        button("หยุด / ยกเลิก",this::cancel,false);
        button("กลับ",()->{if(!busy)returnToMain();else toast("กรุณาหยุดการทำงานก่อน");},false);
    }
    private void returnToMain(){if(directEntry)finish();else home();}
    private void transferTools(boolean receive){
        if(busy)return;
        if(receive){
            String[] names={"รับที่ BYD Transfer (โฟลเดอร์หลัก)","ที่เก็บอื่น (ถ้ารถอนุญาต)","เชื่อมต่อด้วย IP เอง (สำรอง)"};
            new AlertDialog.Builder(this).setTitle("เครื่องมือรับไฟล์").setItems(names,(d,w)->{
                if(w==0){try{useAppDestination(defaultRoot());toast("รับที่โฟลเดอร์หลักแล้ว");}catch(Exception e){error(e);}}
                else if(w==1)chooseStorage(DEST,null);else manualReceive();
            }).setNegativeButton("ปิด",null).show();
        }else{
            String[] names={"เลือกไฟล์ผ่าน Android (สำรอง)","เลือกโฟลเดอร์ผ่าน Android (สำรอง)","ดู IP สำหรับกรณีค้นหาไม่พบ"};
            new AlertDialog.Builder(this).setTitle("เครื่องมือส่งไฟล์").setItems(names,(d,w)->{
                if(w==0)pickFiles();else if(w==1)openFolderPicker();else showAddresses();
            }).setNegativeButton("ปิด",null).show();
        }
    }
    private String destinationText(){
        if(root==null)return "ปลายทางเดิมไม่พร้อม • กรุณาเลือกที่เก็บใหม่";
        if("downloads".equals(destinationKind))return "ปลายทาง: Downloads / BYD Transfer (ไฟล์เดี่ยว/หลายไฟล์)";
        if("usb_direct".equals(destinationKind))return "ปลายทาง: Flash Drive / BYD Transfer";
        if("folder".equals(destinationKind))return "ปลายทาง: "+root.name+" (โฟลเดอร์ที่เลือก)";
        try{return "ปลายทาง: "+appPath(root);}
        catch(Exception e){return "ปลายทางในแอปไม่พร้อม • กรุณาเลือกใหม่";}
    }
    private void openExplorer(){
        try{showExplorer(defaultRoot(),new ArrayList<>());}catch(Exception e){error(e);}
    }
    private void chooseStorage(int request,DirectTransferStorage.Node source){
        if(busy)return;
        if(request==COPY_TREE)pendingCopy=source;
        List<String> options=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        options.add("ในเครื่อง • BYD Transfer (พื้นที่แอป)");
        actions.add(()->selectRoot(request,"app",null,null));
        if(Build.VERSION.SDK_INT>=29){
            options.add("ในเครื่อง • Downloads / BYD Transfer (ไฟล์)");
            actions.add(()->selectRoot(request,"downloads",null,null));
        }
        if(request==BROWSE_TREE&&root!=null){
            options.add("ปลายทางที่ใช้อยู่ • "+root.name);
            actions.add(()->showExplorer(root,new ArrayList<>()));
        }
        String previous=getPreferences(0).getString("last_tree_uri",destination==null?null:destination.toString());
        if(previous!=null){
            options.add("โฟลเดอร์ที่เลือกไว้ครั้งก่อน");
            actions.add(()->selectRoot(request,"folder",Uri.parse(previous),null));
        }
        options.add("Flash Drive / USB • เลือกโฟลเดอร์");
        actions.add(()->chooseUsb(request));
        options.add("เลือกโฟลเดอร์อื่นจากระบบ");
        actions.add(()->launchTree(request,null));
        String title=request==COPY_TREE?"คัดลอกไฟล์ไปที่":request==DEST?"เลือกที่เก็บไฟล์":"เปิดพื้นที่จัดเก็บ";
        new AlertDialog.Builder(this).setTitle(title).setItems(options.toArray(new String[0]),(d,w)->actions.get(w).run())
            .setNegativeButton("ยกเลิก",null).show();
    }
    private List<StorageVolume> removableVolumes(){
        ArrayList<StorageVolume> result=new ArrayList<>();
        try{
            StorageManager manager=(StorageManager)getSystemService(STORAGE_SERVICE);
            if(manager!=null)for(StorageVolume v:manager.getStorageVolumes())
                if(v.isRemovable()&&!v.isPrimary()&&(Environment.MEDIA_MOUNTED.equals(v.getState())||Environment.MEDIA_MOUNTED_READ_ONLY.equals(v.getState())))result.add(v);
        }catch(Exception ignored){}
        return result;
    }
    private void chooseUsb(int request){
        List<StorageVolume> volumes=removableVolumes();
        if(volumes.isEmpty()){
            new AlertDialog.Builder(this).setTitle("เลือก Flash Drive")
                .setMessage("Android ยังไม่แสดงรายการพื้นที่ถอดได้ • หากเสียบ Flash Drive แล้ว ลองเปิดตัวเลือกโฟลเดอร์ของระบบและเลือก USB จากแถบด้านข้าง")
                .setPositiveButton("เปิดตัวเลือกโฟลเดอร์",(d,w)->launchTree(request,null)).setNegativeButton("ยกเลิก",null).show();
            return;
        }
        String[] names=new String[volumes.size()];
        for(int i=0;i<names.length;i++)names[i]=volumes.get(i).getDescription(this)+" • "+volumes.get(i).getState();
        if(volumes.size()==1)usbOptions(request,volumes.get(0));
        else new AlertDialog.Builder(this).setTitle("เลือก Flash Drive / พื้นที่ถอดได้").setItems(names,(d,w)->usbOptions(request,volumes.get(w))).setNegativeButton("ยกเลิก",null).show();
    }
    private void usbOptions(int request,StorageVolume v){
        if(Build.VERSION.SDK_INT>=30&&v.getDirectory()!=null&&v.getDirectory().canWrite()&&Environment.MEDIA_MOUNTED.equals(v.getState())){
            new AlertDialog.Builder(this).setTitle(v.getDescription(this))
                .setItems(new String[]{"เลือกโฟลเดอร์บน USB (แนะนำ)","ใช้โฟลเดอร์ BYD Transfer บน USB โดยตรง"},(d,w)->{
                    if(w==0)launchTree(request,v);
                    else selectRoot(request,"usb_direct",null,usbKey(v));
                }).setNegativeButton("ยกเลิก",null).show();
        }else launchTree(request,v);
    }
    private String usbKey(StorageVolume v){
        if(v.getUuid()!=null)return "uuid:"+v.getUuid();
        if(Build.VERSION.SDK_INT>=30&&v.getDirectory()!=null)return "path:"+v.getDirectory().getAbsolutePath();
        return "";
    }
    private DirectTransferStorage.Node restoreUsb(String key)throws IOException{
        if(Build.VERSION.SDK_INT<30||key==null||key.isEmpty())throw new IOException("กรุณาเลือก Flash Drive ผ่านตัวเลือกโฟลเดอร์");
        for(StorageVolume v:removableVolumes())if(key.equals(usbKey(v))&&Environment.MEDIA_MOUNTED.equals(v.getState())){
            File base=v.getDirectory();
            if(base==null||!base.isDirectory()||!base.canWrite())break;
            File target=new File(base.getCanonicalFile(),"BYD Transfer");
            if(!target.getCanonicalFile().equals(target.getAbsoluteFile()))throw new IOException("ไม่ใช้โฟลเดอร์ลิงก์บน USB");
            return storage.localRoot(target);
        }
        throw new IOException("Flash Drive ไม่พร้อมหรือ Android ไม่อนุญาตให้เขียน • กรุณาเสียบใหม่/เลือกโฟลเดอร์ผ่านระบบ");
    }
    private void launchTree(int request,StorageVolume volume){
        Intent i;
        try{
            i=volume!=null&&Build.VERSION.SDK_INT>=29?volume.createOpenDocumentTreeIntent():new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        }catch(Exception ignored){i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);}
        i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|
            (request==BROWSE_TREE?0:Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        try{startActivityForResult(i,request);}catch(Exception e){toast("ระบบรถไม่เปิดตัวเลือกโฟลเดอร์ • ยังใช้พื้นที่แอปหรือ Downloads ได้");}
    }
    private void selectRoot(int request,String kind,Uri uri,String usb){
        try{
            DirectTransferStorage.Node next;
            if("app".equals(kind))next=defaultRoot();
            else if("downloads".equals(kind))next=storage.downloadsRoot();
            else if("usb_direct".equals(kind))next=restoreUsb(usb);
            else{
                if(uri==null)throw new IOException("กรุณาเลือกโฟลเดอร์");
                int session=sessionTreeGrants.getOrDefault(uri,0);
                boolean canRead=(session&Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0,canWrite=(session&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0;
                for(android.content.UriPermission grant:getContentResolver().getPersistedUriPermissions())if(uri.equals(grant.getUri())){
                    canRead|=grant.isReadPermission();canWrite|=grant.isWritePermission();
                }
                if(!canRead||(request!=BROWSE_TREE&&!canWrite))throw new IOException("สิทธิ์โฟลเดอร์ไม่พร้อม • กรุณาเลือก Flash Drive/โฟลเดอร์ใหม่");
                next=storage.treeRoot(uri);if(!next.dir)throw new IOException("กรุณาเลือกโฟลเดอร์");
            }
            if(request==DEST){
                if("app".equals(kind)){useAppDestination(next);return;}
                root=next;destination=uri;destinationKind=kind;
                android.content.SharedPreferences.Editor prefs=getPreferences(0).edit().putString("destination_kind",kind);
                if(uri==null)prefs.remove("destination");else prefs.putString("destination",uri.toString()).putString("last_tree_uri",uri.toString());
                if(usb==null)prefs.remove("usb_key");else prefs.putString("usb_key",usb);
                prefs.apply();
                if(destinationLabel!=null)destinationLabel.setText(destinationText());
            }else if(request==BROWSE_TREE){
                showExplorer(next,new ArrayList<>());
            }else if(request==COPY_TREE){
                DirectTransferStorage.Node source=pendingCopy;pendingCopy=null;
                if(source==null)throw new IOException("กรุณาเลือกไฟล์อีกครั้ง");
                copyTo(source,next);
            }
        }catch(Exception e){error(e);}
    }
    private void copyTo(DirectTransferStorage.Node source,DirectTransferStorage.Node target){
        new AlertDialog.Builder(this).setTitle("คัดลอกไฟล์")
            .setMessage(source.name+"\nไปยัง "+target.name+"\nต้นฉบับยังคงอยู่ และจะไม่เขียนทับชื่อเดิม")
            .setPositiveButton("คัดลอก",(dialog,which)->runJob(()->{
                File cache=getExternalCacheDir();if(cache==null)cache=getCacheDir();
                boolean copied=storage.copyVerified(source,target,cache);
                String result=copied?"คัดลอกสำเร็จ • SHA-256 ตรงกัน • "+source.name:"ข้าม: มีไฟล์ชื่อนี้ที่ปลายทางแล้ว";
                ui(()->toast(result));return result;
            })).setNegativeButton("ยกเลิก",null).show();
    }
    private void pickFiles(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(i,FILES);}catch(Exception e){error(e);}
    }
    /** SAF fallback: reuse only the user-approved READ grant. */
    private boolean readableTree(Uri tree){
        if(tree==null)return false;
        if((sessionTreeGrants.getOrDefault(tree,0)&Intent.FLAG_GRANT_READ_URI_PERMISSION)!=0)return true;
        for(UriPermission grant:getContentResolver().getPersistedUriPermissions())
            if(tree.equals(grant.getUri())&&grant.isReadPermission())return true;
        return false;
    }
    private void openSharedPicker(){
        if(busy)return;
        if(Build.VERSION.SDK_INT<30){
            toast("Android รุ่นนี้ใช้ตัวเลือกโฟลเดอร์ของระบบแทน");openFolderPicker();return;
        }
        if(DirectTransferStorage.sharedAccess()){
            loadSharedScope(getPreferences(0).getString("shared_source_scope",Environment.DIRECTORY_DOWNLOADS));return;
        }
        new AlertDialog.Builder(this).setTitle("เปิด Download โดยตรง")
            .setMessage("Android ต้องให้สิทธิ์เข้าถึงไฟล์ทั้งหมด (All files access) เพื่อแสดงไฟล์และหลายโฟลเดอร์ใน Download สิทธิ์ระบบนี้ครอบคลุมการอ่านและเขียนไฟล์ที่ใช้ร่วมกัน แต่ตัวเลือกส่งไฟล์ของแอปจะอ่านรายการที่คุณเลือกส่งเท่านั้น ไม่แก้ไขหรือลบต้นทาง และไม่ต้องให้สิทธิ์นี้บนรถเพื่อรับไฟล์")
            .setPositiveButton("ไปอนุญาต",(d,w)->requestSharedAccess())
            .setNeutralButton("ใช้ตัวเลือกเดิม",(d,w)->openFolderPicker())
            .setNegativeButton("ยกเลิก",null).show();
    }
    private void requestSharedAccess(){
        if(Build.VERSION.SDK_INT<30)return;
        try{
            Intent settings=new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName()));
            startActivityForResult(settings,SHARED_ACCESS);
        }catch(Exception first){
            try{startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),SHARED_ACCESS);}
            catch(Exception e){toast("ระบบไม่เปิดหน้าสิทธิ์ไฟล์ • ใช้ตัวเลือก Android สำรองได้");}
        }
    }
    private boolean knownScope(String key){
        return key.isEmpty()||Environment.DIRECTORY_DOWNLOADS.equals(key)||Environment.DIRECTORY_DCIM.equals(key)
            ||Environment.DIRECTORY_PICTURES.equals(key)||Environment.DIRECTORY_DOCUMENTS.equals(key)
            ||Environment.DIRECTORY_MOVIES.equals(key);
    }
    private void loadSharedScope(String key){
        if(busy)return;
        if(!DirectTransferStorage.sharedAccess()){openSharedPicker();return;}
        sharedPicker=true;sharedScope=null;
        sharedScopeKey=key!=null&&knownScope(key)?key:Environment.DIRECTORY_DOWNLOADS;
        final String requested=sharedScopeKey;
        sourceTrail=new ArrayList<>();sourceFolders=new ArrayList<>();clearSourceChecks();
        folderPickerShell();
        runJob(()->{
            DirectTransferSharedSource source=storage.sharedSource();
            File scope=requested.isEmpty()?source.root:source.directory(new File(source.root,requested));
            DirectTransferStorage.Node rootNode=storage.sharedNode(scope);
            List<DirectTransferStorage.Node> items=storage.sharedChildren(scope);
            check();ui(()->{
                sharedScope=scope;sourceTrail.add(rootNode);sourceFolders=items;
                getPreferences(0).edit().putString("shared_source_scope",requested).apply();
                bindFolderChoices();
            });
            return "ติ๊กไฟล์และโฟลเดอร์ที่ต้องการ แล้วกดตกลง";
        });
    }
    private void chooseSharedLocation(){
        if(busy)return;
        final String[] keys={Environment.DIRECTORY_DOWNLOADS,Environment.DIRECTORY_DCIM,Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_DOCUMENTS,Environment.DIRECTORY_MOVIES,""};
        final String[] names={"Download • ดาวน์โหลด","DCIM • กล้อง","Pictures • รูปภาพ","Documents • เอกสาร","Movies • วิดีโอ","ที่เก็บข้อมูลในเครื่อง"};
        new AlertDialog.Builder(this).setTitle("ไปยังตำแหน่ง").setItems(names,(d,w)->switchSharedScope(keys[w]))
            .setNeutralButton("ตัวเลือก Android",(d,w)->{
                if(folderChecks.size()>0)new AlertDialog.Builder(this).setTitle("เปลี่ยนตัวเลือกไฟล์?")
                    .setMessage("ช่องติ๊กหน้านี้จะถูกล้าง แต่รายการส่งที่ยืนยันไว้แล้วจะยังอยู่")
                    .setPositiveButton("เปลี่ยน",(x,y)->openFolderPicker()).setNegativeButton("ยกเลิก",null).show();
                else openFolderPicker();
            }).setNegativeButton("ยกเลิก",null).show();
    }
    private void switchSharedScope(String key){
        if(key.equals(sharedScopeKey)&&sourceTrail.size()==1)return;
        if(folderChecks.size()>0)new AlertDialog.Builder(this).setTitle("เปลี่ยนตำแหน่ง?")
            .setMessage("ช่องติ๊กปัจจุบันจะถูกล้าง แต่รายการส่งที่ยืนยันไว้แล้วจะยังอยู่ หากต้องการรวมหลายตำแหน่ง ให้กดตกลงก่อน แล้วเลือกตำแหน่งใหม่และกดเพิ่มในรายการเดิม")
            .setPositiveButton("เปลี่ยน",(d,w)->loadSharedScope(key)).setNegativeButton("ยกเลิก",null).show();
        else loadSharedScope(key);
    }
    private void clearSourceChecks(){folderChecks.clear();checkedKinds.clear();}
    private boolean wholeStorage(){
        return sharedPicker&&sharedScopeKey.isEmpty()&&sourceTrail.size()==1;
    }
    private void setSourceCheck(String path,boolean checked,DirectTransferStorage.Node node)throws IOException{
        if(sharedPicker&&sharedScopeKey.isEmpty()&&path.isEmpty())throw new IOException("กรุณาเลือกเฉพาะไฟล์หรือโฟลเดอร์ ไม่เลือกทั้งเครื่อง");
        folderChecks.set(path,checked);
        checkedKinds.keySet().retainAll(new HashSet<>(folderChecks.paths()));
        if(checked&&folderChecks.explicit(path))checkedKinds.put(path,node.dir);
    }
    private void openFolderPicker(){
        if(busy)return;
        String last=getPreferences(0).getString("source_tree_uri",null);
        Uri remembered=last==null?null:Uri.parse(last);
        if(readableTree(remembered))loadSourceTree(remembered);
        else if(readableTree(sourceTree))loadSourceTree(sourceTree);
        else chooseSourceLocation();
    }
    private void chooseSourceLocation(){
        if(busy)return;
        new AlertDialog.Builder(this).setTitle("เลือกโฟลเดอร์หลักบนมือถือ")
            .setMessage("เลือกโฟลเดอร์ที่รวมสถานีทั้งหมด เช่น DCIM / DormCamera แล้วกด ใช้โฟลเดอร์นี้ จากนั้นจะมีหน้าติ๊กเลือกหลายโฟลเดอร์ในแอป"+(inFolderPicker&&folderChecks.size()>0?"\n\nการเปลี่ยนตำแหน่งจะล้างเฉพาะช่องติ๊กในหน้านี้ รายการที่เพิ่มไว้แล้วจะยังอยู่":""))
            .setPositiveButton("เปิดตัวเลือก Android",(d,w)->pickTree(SOURCE,false))
            .setNegativeButton("ยกเลิก",null).show();
    }
    private void loadSourceTree(Uri tree){
        if(busy)return;
        sharedPicker=false;sharedScope=null;
        sourceTree=tree;sourceTrail=new ArrayList<>();sourceFolders=new ArrayList<>();clearSourceChecks();
        folderPickerShell();
        runJob(()->{
            DirectTransferStorage.Node rootNode=storage.treeRoot(tree);
            if(!rootNode.dir)throw new IOException("กรุณาเลือกโฟลเดอร์หลัก");
            validateName(rootNode.name);
            List<DirectTransferStorage.Node> dirs=readFolderChoices(rootNode);
            check();ui(()->{
                sourceTrail.add(rootNode);sourceFolders=dirs;bindFolderChoices();
            });
            return "เลือกหลายโฟลเดอร์ได้ • แตะ เปิด เพื่อดูโฟลเดอร์ย่อย";
        });
    }
    private List<DirectTransferStorage.Node> readFolderChoices(DirectTransferStorage.Node node)throws IOException{
        if(sharedPicker)return storage.sharedChildren(node.file);
        List<DirectTransferStorage.Node> result=new ArrayList<>();
        for(DirectTransferStorage.Node child:storage.children(node)){
            check();if(child.dir){validateName(child.name);result.add(child);}
        }
        return result;
    }
    private String relativeSourcePath(List<DirectTransferStorage.Node> trail)throws IOException{
        String path="";
        for(int i=1;i<trail.size();i++)path=DirectTransferFolderPlan.childPath(path,trail.get(i).name);
        return path;
    }
    private String relativeSourcePath(){
        try{return relativeSourcePath(sourceTrail);}
        catch(Exception ex){throw new IllegalStateException(ex);}
    }
    private void loadSourceTrail(List<DirectTransferStorage.Node> trail){
        if(busy||trail.isEmpty())return;
        try{relativeSourcePath(trail);}catch(Exception e){error(e);return;}
        sourceTrail=new ArrayList<>(trail);sourceFolders=new ArrayList<>();folderPickerShell();
        final DirectTransferStorage.Node folder=trail.get(trail.size()-1);
        runJob(()->{
            List<DirectTransferStorage.Node> dirs=readFolderChoices(folder);
            check();ui(()->{sourceFolders=dirs;bindFolderChoices();});
            return dirs.isEmpty()?"โฟลเดอร์นี้ว่าง • ติ๊กส่งทั้งโฟลเดอร์นี้ได้":sharedPicker?"ติ๊กไฟล์และโฟลเดอร์ที่ต้องการ แล้วกดตกลง":"เลือกได้หลายโฟลเดอร์ • รวมไฟล์และโฟลเดอร์ย่อยทั้งหมด";
        });
    }
    private void sourceBack(){
        if(busy)return;
        if(sourceTrail.size()>1)loadSourceTrail(new ArrayList<>(sourceTrail.subList(0,sourceTrail.size()-1)));
        else showMode(false);
    }
    private void openSourceChild(DirectTransferStorage.Node child){
        if(busy||!child.dir)return;
        List<DirectTransferStorage.Node> path=new ArrayList<>(sourceTrail);path.add(child);loadSourceTrail(path);
    }
    private void folderPickerShell(){
        clearScreens();inFolderPicker=true;atHome=false;
        LinearLayout screen=new LinearLayout(this);screen.setOrientation(LinearLayout.VERTICAL);screen.setBackgroundColor(BG);applyInsets(screen,12,8,12,8);
        TextView head=label(sharedPicker?"เลือกไฟล์และโฟลเดอร์":"เลือกโฟลเดอร์ที่จะส่ง",23,TEXT);head.setTypeface(Typeface.DEFAULT_BOLD);screen.addView(head);
        LinearLayout top=new LinearLayout(this);
        sourceUp=compact(top,"‹ ขึ้น",()->{if(sharedPicker&&sourceTrail.size()==1&&!sharedScopeKey.isEmpty())switchSharedScope("");else sourceBack();},1,false);
        compact(top,sharedPicker?"ตำแหน่ง ▾":"เปลี่ยนโฟลเดอร์หลัก",sharedPicker?this::chooseSharedLocation:this::chooseSourceLocation,2,false);
        compact(top,"กลับหน้าส่ง",()->showMode(false),1,false);
        screen.addView(top,new LinearLayout.LayoutParams(-1,-2));
        sourcePathLabel=label("",14,CYAN);sourcePathLabel.setMaxLines(3);screen.addView(sourcePathLabel);
        currentFolderCheck=new CheckBox(this);currentFolderCheck.setTextSize(17);currentFolderCheck.setTextColor(TEXT);
        currentFolderCheck.setButtonTintList(android.content.res.ColorStateList.valueOf(CYAN));
        screen.addView(currentFolderCheck,new LinearLayout.LayoutParams(-1,-2));
        currentFolderCheck.setOnCheckedChangeListener((v,checked)->{
            if(updatingChecks||busy||sourceTrail.isEmpty())return;
            try{setSourceCheck(relativeSourcePath(),checked,sourceTrail.get(sourceTrail.size()-1));refreshFolderChecks();}catch(Exception e){error(e);refreshFolderChecks();}
        });
        LinearLayout selectTools=new LinearLayout(this);
        sourceSelectAll=compact(selectTools,sharedPicker?"✓ เลือกทั้งหมดในหน้านี้":"✓ เลือกทุกโฟลเดอร์ในหน้านี้",this::selectAllVisibleFolders,2,true);
        sourceClear=compact(selectTools,"ล้างที่ติ๊ก",()->{clearSourceChecks();refreshFolderChecks();},1,false);
        screen.addView(selectTools,new LinearLayout.LayoutParams(-1,-2));
        sourceList=new ListView(this);sourceList.setDivider(new android.graphics.drawable.ColorDrawable(0xff22354a));sourceList.setDividerHeight(dp(1));
        screen.addView(sourceList,new LinearLayout.LayoutParams(-1,0,1));
        checkedLabel=label("",14,TEXT);checkedLabel.setMaxLines(2);screen.addView(checkedLabel);
        status=label("แตะรูปเพื่อขยาย • ติ๊กเพื่อเลือกส่ง",13,MUTED);status.setMaxLines(2);screen.addView(status);
        LinearLayout bottom=new LinearLayout(this);
        sourceApply=compact(bottom,sharedPicker?"ตกลง • ใช้รายการที่ติ๊ก":"ใช้รายการที่ติ๊ก",()->applyFolderChecks(false),2,true);
        sourceAdd=compact(bottom,"เพิ่มในรายการเดิม",()->applyFolderChecks(true),2,false);
        if(selected.isEmpty())sourceAdd.setVisibility(View.GONE);
        screen.addView(bottom,new LinearLayout.LayoutParams(-1,-2));
        setContentView(screen);bindFolderChoices();
    }
    private void bindFolderChoices(){
        if(!inFolderPicker||sourceList==null)return;
        if(sourceAdapter!=null)sourceAdapter.close();
        if(thumbnailWorker instanceof ThreadPoolExecutor)((ThreadPoolExecutor)thumbnailWorker).purge();
        sourceAdapter=new DirectTransferSourceAdapter(this,storage,sourceFolders,thumbnailWorker,thumbnailCache,new DirectTransferSourceAdapter.Actions(){
            public String path(DirectTransferStorage.Node node)throws IOException{return DirectTransferFolderPlan.childPath(relativeSourcePath(),node.name);}
            public boolean checked(String path){return folderChecks.checked(path);}
            public boolean covered(String path){return folderChecks.covered(path);}
            public boolean partial(String path){return folderChecks.partial(path);}
            public boolean busy(){return busy;}
            public void set(String path,boolean checked,DirectTransferStorage.Node node){
                try{setSourceCheck(path,checked,node);}catch(Exception e){error(e);}
                refreshFolderChecks();
            }
            public void open(DirectTransferStorage.Node node){
                if(busy)return;
                if(node.dir)openSourceChild(node);else if(node.isImage())openSourceViewer(node);
            }
            public String size(long bytes){return bytes<0?"ไม่ทราบขนาด":human(bytes);}
        });
        sourceList.setAdapter(sourceAdapter);refreshFolderChecks();
    }
    private void openSourceViewer(DirectTransferStorage.Node node){
        if(!inFolderPicker||busy||!node.isImage())return;
        sourcePosition=sourceList.getFirstVisiblePosition();
        View first=sourceList.getChildAt(0);sourceOffset=first==null?0:first.getTop();
        openViewer(node,true);
    }
    private void refreshFolderChecks(){
        if(!inFolderPicker||checkedLabel==null)return;
        updatingChecks=true;
        boolean loaded=!sourceTrail.isEmpty();
        String path=loaded?relativeSourcePath():"";
        if(loaded){
            String base=sharedPicker&&sharedScopeKey.isEmpty()?"ที่เก็บข้อมูลในเครื่อง":sourceTrail.get(0).name;
            String current=sourceTrail.get(sourceTrail.size()-1).name;
            sourcePathLabel.setText("ตำแหน่ง: "+base+(path.isEmpty()?"":" / "+path.replace("/"," / ")));
            currentFolderCheck.setText("ส่งทั้งโฟลเดอร์นี้: "+current+(folderChecks.covered(path)?" (รวมแล้ว)":""));
            currentFolderCheck.setChecked(folderChecks.checked(path));
            currentFolderCheck.setVisibility(wholeStorage()?View.GONE:View.VISIBLE);
            currentFolderCheck.setEnabled(!wholeStorage()&&!folderChecks.covered(path));
        }else{
            sourcePathLabel.setText("ยังไม่พบโฟลเดอร์หลัก • สามารถเปลี่ยนตำแหน่งได้");
            currentFolderCheck.setText("ส่งทั้งโฟลเดอร์นี้");currentFolderCheck.setChecked(false);currentFolderCheck.setEnabled(false);
        }
        updatingChecks=false;
        int checkedDirs=0,checkedFiles=0;
        for(String key:folderChecks.paths()){if(Boolean.FALSE.equals(checkedKinds.get(key)))checkedFiles++;else checkedDirs++;}
        StringBuilder summary=new StringBuilder(sharedPicker?"เลือก "+checkedDirs+" โฟลเดอร์ • "+checkedFiles+" ไฟล์":"ติ๊กแล้ว "+folderChecks.size()+" โฟลเดอร์");
        if(loaded){
            int i=0;
            for(String selectedPath:folderChecks.paths()){
                if(i++==3){summary.append("\n…");break;}
                summary.append("\n✓ ").append(selectedPath.isEmpty()?sourceTrail.get(0).name:selectedPath);
            }
        }
        checkedLabel.setText(summary.toString());
        sourceApply.setEnabled(loaded&&folderChecks.size()>0&&!busy);
        sourceAdd.setEnabled(loaded&&folderChecks.size()>0&&!selected.isEmpty()&&!busy);
        sourceSelectAll.setVisibility(wholeStorage()?View.GONE:View.VISIBLE);
        sourceSelectAll.setEnabled(loaded&&!wholeStorage()&&!sourceFolders.isEmpty()&&!folderChecks.checked(path)&&!busy);
        sourceClear.setEnabled(folderChecks.size()>0&&!busy);
        if(sourceAdapter!=null)sourceAdapter.notifyDataSetChanged();
    }
    private void selectAllVisibleFolders(){
        if(busy||sourceTrail.isEmpty()||wholeStorage())return;
        try{
            for(DirectTransferStorage.Node node:sourceFolders)setSourceCheck(DirectTransferFolderPlan.childPath(relativeSourcePath(),node.name),true,node);
        }catch(Exception e){error(e);}
        refreshFolderChecks();
    }
    private void applyFolderChecks(boolean append){
        if(busy||(sharedPicker?sharedScope==null:sourceTree==null)||sourceTrail.isEmpty()||folderChecks.size()==0){toast("กรุณาติ๊กไฟล์หรือโฟลเดอร์ก่อน");return;}
        final boolean direct=sharedPicker;final File scope=sharedScope;
        final Uri tree=sourceTree;final List<String> paths=folderChecks.paths();
        final Map<String,Boolean> kinds=new HashMap<>(checkedKinds);
        final List<DirectTransferStorage.Item> old=append?new ArrayList<>(selected):Collections.emptyList();
        runJob(()->{
            report("กำลังตรวจสอบชื่อโฟลเดอร์ ไฟล์ และโฟลเดอร์ย่อยทั้งหมด…");
            List<DirectTransferStorage.Item> scanned=direct?storage.sharedItems(scope,paths,kinds):storage.folders(tree,paths);
            LinkedHashMap<String,DirectTransferStorage.Item> merged=new LinkedHashMap<>();
            for(DirectTransferStorage.Item item:old)merged.put(item.entry.path,item);
            for(DirectTransferStorage.Item item:scanned){
                check();DirectTransferStorage.Item previous=merged.get(item.entry.path);
                if(previous!=null){
                    if(!Objects.equals(previous.uri,item.uri)||previous.entry.directory!=item.entry.directory
                        ||previous.entry.size!=item.entry.size||!previous.entry.mime.equals(item.entry.mime))
                        throw new IOException("ชื่อซ้ำกับรายการเดิม: "+item.entry.path+" • กรุณาเลือกแยกชุด");
                }else merged.put(item.entry.path,item);
                if(merged.size()>MAX_FILES)throw new IOException("จำนวนรายการเกินขีดจำกัด");
            }
            List<DirectTransferStorage.Item> next=new ArrayList<>(merged.values());
            validateEntries(entries(next));check();
            selected.clear();selected.addAll(next);
            ui(()->{clearSourceChecks();showMode(false);});
            return "พร้อมส่งทั้งโฟลเดอร์และโฟลเดอร์ย่อย • "+next.size()+" รายการ";
        });
    }
    private void pickTree(int request,boolean write){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|(write?Intent.FLAG_GRANT_WRITE_URI_PERMISSION:0));
        if(request==SOURCE&&sourceTree!=null&&readableTree(sourceTree)){
            try{i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,sourceTree);}catch(Exception ignored){}
        }
        try{startActivityForResult(i,request);}catch(Exception e){
            toast("เครื่องนี้ไม่เปิดตัวเลือกโฟลเดอร์ Android • ใช้พื้นที่จัดเก็บของแอปแทน");
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==SHARED_ACCESS){
            if(DirectTransferStorage.sharedAccess())loadSharedScope(getPreferences(0).getString("shared_source_scope",Environment.DIRECTORY_DOWNLOADS));
            else toast("ยังไม่ได้อนุญาต • ใช้ตัวเลือก Android สำรองได้");
            return;
        }
        if(result!=RESULT_OK||data==null)return;
        if(request==DEST||request==BROWSE_TREE||request==COPY_TREE){
            Uri u=data.getData();if(u==null)return;
            try{
                int grants=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if((grants&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0||(request!=BROWSE_TREE&&(grants&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0))
                    throw new IOException("ไม่ได้รับสิทธิ์โฟลเดอร์ที่จำเป็น");
                sessionTreeGrants.put(u,grants);
                try{getContentResolver().takePersistableUriPermission(u,grants);}
                catch(SecurityException e){toast("ระบบให้สิทธิ์ชั่วคราว • อาจต้องเลือกโฟลเดอร์ใหม่เมื่อปิดแอป");}
                getPreferences(0).edit().putString("last_tree_uri",u.toString()).apply();
                selectRoot(request,"folder",u,null);
            }catch(Exception e){error(e);}
        }else if(request==SOURCE){
            Uri tree=data.getData();if(tree==null){toast("ไม่พบโฟลเดอร์ที่เลือก");return;}
            try{
                int grants=data.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION;
                if(grants==0)throw new IOException("Android ไม่ได้อนุญาตให้อ่านโฟลเดอร์");
                sessionTreeGrants.put(tree,sessionTreeGrants.getOrDefault(tree,0)|grants);
                try{getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    getPreferences(0).edit().putString("source_tree_uri",tree.toString()).apply();
                }catch(SecurityException e){toast("สิทธิ์อ่านชั่วคราว • อาจต้องเลือกโฟลเดอร์ใหม่เมื่อเปิดแอป");}
                loadSourceTree(tree);
            }catch(Exception e){error(e);}
        }else if(request==FILES){
            final List<Uri> uris=new ArrayList<>();
            if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());
            else if(data.getData()!=null)uris.add(data.getData());
            if(uris.isEmpty())return;
            runJob(()->{
                List<DirectTransferStorage.Item> next=new ArrayList<>();
                for(Uri u:uris){check();next.add(storage.source(u));}
                validateEntries(entries(next));check();
                selected.clear();selected.addAll(next);
                ui(()->selection.setText(summary()));
                return "เลือกแล้ว "+next.size()+" รายการ (แทนที่รายการที่เลือกก่อนหน้า)";
            });
        }
    }
    private String summary(){
        int n=0,d=0;long size=0;boolean unknown=false;
        for(DirectTransferStorage.Item item:selected){if(item.entry.directory)d++;else{n++;if(item.entry.size<0)unknown=true;else size+=item.entry.size;}}
        StringBuilder s=new StringBuilder(n+" ไฟล์ • "+d+" โฟลเดอร์ • "+human(size)+(unknown?" + ขนาดไม่ทราบ":""));
        LinkedHashSet<String> roots=new LinkedHashSet<>();
        for(DirectTransferStorage.Item item:selected)if(item.entry.directory){
            String path=item.entry.path;int slash=path.indexOf('/');roots.add(slash<0?path:path.substring(0,slash));
        }
        if(!roots.isEmpty()){
            s.append("\nส่งทั้งโฟลเดอร์หลัก ").append(roots.size()).append(" รายการ");
            int shown=0;for(String name:roots){if(shown++==5){s.append("\n…");break;}s.append("\n📁 ").append(name);}
        }
        if(roots.isEmpty()){
            for(int i=0;i<Math.min(5,selected.size());i++)s.append("\n").append(selected.get(i).entry.path);
            if(selected.size()>5)s.append("\n…");
        }else s.append("\nรวมไฟล์และโฟลเดอร์ย่อยทั้งหมด • คงชื่อเดิม");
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
    private static final class Endpoint{
        final Network network;final String ip;
        Endpoint(Network n,String i){network=n;ip=i;}
    }
    private List<Endpoint> wifiEndpoints(String manual){
        List<Endpoint> endpoints=new ArrayList<>();
        List<Network> wifiNetworks=new ArrayList<>();
        try{
            ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            for(Network network:cm.getAllNetworks()){
                NetworkCapabilities caps=cm.getNetworkCapabilities(network);
                if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue;
                wifiNetworks.add(network);
                if(manual!=null){endpoints.add(new Endpoint(network,manual));continue;}
                LinkProperties props=cm.getLinkProperties(network);
                if(props!=null)for(RouteInfo route:props.getRoutes()){
                    if(route.isDefaultRoute()&&privateV4(route.getGateway()))
                        addEndpoint(endpoints,network,route.getGateway().getHostAddress());
                }
            }
        }catch(Exception ignored){}
        // Older BYD builds may expose DHCP only, rather than ConnectivityManager routes.
        if(manual==null){
            try{
                android.net.wifi.WifiManager wm=(android.net.wifi.WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
                android.net.DhcpInfo info=wm==null?null:wm.getDhcpInfo();
                if(wm!=null&&wm.isWifiEnabled()&&info!=null&&info.gateway!=0){
                    int g=info.gateway;
                    String ip=(g&255)+"."+((g>>>8)&255)+"."+((g>>>16)&255)+"."+((g>>>24)&255);
                    if(privateV4(InetAddress.getByName(ip))){
                        for(Network w:wifiNetworks)addEndpoint(endpoints,w,ip);
                        if(wifiNetworks.isEmpty())addEndpoint(endpoints,null,ip);
                    }
                }
            }catch(Exception ignored){}
        }else if(wifiNetworks.isEmpty()){
            addEndpoint(endpoints,null,manual);
        }
        return endpoints;
    }
    private static void addEndpoint(List<Endpoint> endpoints,Network network,String ip){
        for(Endpoint e:endpoints)if(Objects.equals(network,e.network)&&ip.equals(e.ip))return;
        endpoints.add(new Endpoint(network,ip));
    }
    private void showAddresses(){
        List<String> addresses=localAddresses();
        new AlertDialog.Builder(this).setTitle("IP สำหรับวิเคราะห์การเชื่อมต่อ")
            .setMessage(addresses.isEmpty()?"ระบบไม่แสดง IP ของ Hotspot ให้ใช้ Gateway อัตโนมัติบนจอรถ":String.join("\n",addresses)+"\n\nอาจมี IP ของมือถือ/เครือข่ายหลายตัว ไม่ใช่ทุกตัวที่เป็น Hotspot")
            .setPositiveButton("ปิด",null).show();
    }
    private void manualReceive(){
        if(busy)return;
        EditText ip=new EditText(this);ip.setSingleLine(true);ip.setHint("IP ของมือถือ เช่น 192.168.43.1");
        ip.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        List<Endpoint> known=wifiEndpoints(null);if(!known.isEmpty())ip.setText(known.get(0).ip);
        new AlertDialog.Builder(this).setTitle("เชื่อมต่อด้วย IP (กรณีสำรอง)").setView(ip)
            .setPositiveButton("เชื่อมต่อ",(d,w)->{
                String value=ip.getText().toString().trim();
                try{
                    if(!value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")||!privateV4(InetAddress.getByName(value)))
                        throw new IOException("กรุณากรอก IPv4 ของ Hotspot");
                    startReceive(value);
                }catch(Exception e){error(e);}
            }).setNegativeButton("ยกเลิก",null).show();
    }
    private void startSend(){
        if(selected.isEmpty()){toast("กรุณาเลือกไฟล์ก่อน");return;}
        for(DirectTransferStorage.Item item:selected)if(item.sharedFile!=null&&!DirectTransferStorage.sharedAccess()){
            toast("สิทธิ์เข้าถึงไฟล์ถูกยกเลิก • กรุณาอนุญาตใหม่หรือเลือกผ่าน Android");return;
        }
        final ArrayList<DirectTransferStorage.Item> batch=new ArrayList<>(selected);
        runJob(()->sendBatch(batch));
    }
    private void startReceive(String manual){
        if(root==null){toast("กรุณาเลือกโฟลเดอร์ปลายทาง");return;}
        if("app".equals(destinationKind)){
            try{root=restoreAppFolder();}catch(Exception e){root=null;if(destinationLabel!=null)destinationLabel.setText(destinationText());error(e);return;}
        }
        if("usb_direct".equals(destinationKind)){
            try{root=restoreUsb(getPreferences(0).getString("usb_key",""));}catch(Exception e){error(e);return;}
        }
        final DirectTransferStorage.Node target=root;
        runJob(()->receiveBatch(target,manual));
    }
    private Socket connectPhone(String manual)throws Exception{
        List<Endpoint> endpoints=wifiEndpoints(manual);
        if(endpoints.isEmpty())throw new IOException("ไม่พบ Gateway ของ Wi-Fi • ตรวจว่าจอรถเชื่อม Hotspot แล้วจึงลองใหม่ (หรือใช้ IP สำรอง)");
        String last="";
        for(Endpoint endpoint:endpoints){
            check();InetAddress address=InetAddress.getByName(endpoint.ip);
            if(!privateV4(address))continue;
            report("กำลังค้นหามือถือผ่าน Wi-Fi: "+endpoint.ip);
            Socket raw=null;
            try{
                raw=endpoint.network==null?new Socket():endpoint.network.getSocketFactory().createSocket();
                activeSocket=raw;check();raw.connect(new InetSocketAddress(address,PORT),5500);
                if(!privateV4(raw.getLocalAddress()))throw new IOException("ไม่ได้เชื่อมผ่านเครือข่ายส่วนตัว");
                raw.setSoTimeout(15000);return raw;
            }catch(Exception e){
                last=endpoint.ip+" • "+describe(e);
                if(raw!=null)try{raw.close();}catch(Exception ignored){}
                activeSocket=null;check();
            }
        }
        throw new IOException("ค้นหามือถือไม่สำเร็จ • ให้มือถือกดพร้อมส่งและตรวจ Hotspot\n"+last);
    }
    private interface Job{String go()throws Exception;}
    private void runJob(Job job){runJob(job,null);}
    private void runJob(Job job,Runnable after){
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
                updateViewerButtons();
                if(inFolderPicker)refreshFolderChecks();
                if(progress!=null)progress.setIndeterminate(false);
                report(result);
                if(after!=null)after.run();
            });
        });
    }
    private String sendBatch(List<DirectTransferStorage.Item> batch)throws Exception{
        List<Entry> manifest=entries(batch);validateEntries(manifest);setTotal(manifest);
        report("กำลังเปิดการเชื่อมต่อที่เข้ารหัส...");
        try(DirectTransferTls tls=new DirectTransferTls()){
            try(SSLServerSocket server=(SSLServerSocket)tls.context.getServerSocketFactory().createServerSocket()){
                activeServer=server;server.setReuseAddress(true);
                server.setEnabledProtocols(DirectTransferTls.protocols(server.getSupportedProtocols()));
                server.setEnabledCipherSuites(DirectTransferTls.ciphers(server.getSupportedCipherSuites()));
                // All IPv4 interfaces, but accept only private addresses, only while user is sending.
                check();server.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"),PORT),1);server.setSoTimeout(1000);
                report("พร้อมส่ง • รอจอรถกดค้นหามือถืออัตโนมัติ\nเมื่อพบ ให้ตรวจว่ารหัสบนสองหน้าจอตรงกัน (รอได้ 10 นาที)");
                long deadline=SystemClock.elapsedRealtime()+600000;int attempts=0;String last="";
                while(SystemClock.elapsedRealtime()<deadline&&attempts<5){
                    check();SSLSocket peer;
                    try{peer=(SSLSocket)server.accept();}catch(SocketTimeoutException timeout){continue;}
                    activeSocket=peer;String stage="ตรวจเครือข่าย";
                    try(SSLSocket s=peer){
                        if(!privateV4(s.getInetAddress())||!privateV4(s.getLocalAddress()))throw new IOException("ไม่ใช่เครือข่ายส่วนตัว");
                        stage="เปิด TLS";
                        s.setSoTimeout(15000);s.setEnabledProtocols(DirectTransferTls.protocols(s.getSupportedProtocols()));
                        s.setEnabledCipherSuites(DirectTransferTls.ciphers(s.getSupportedCipherSuites()));s.startHandshake();
                        DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
                        DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                        stage="จับคู่";
                        String number=DirectTransferPairing.server(in,out,tls.certificateHash);
                        s.setSoTimeout(120000);
                        boolean local=confirmPair(number,"จอรถ");
                        if(!DirectTransferPairing.bothConfirmed(in,out,local))
                            return "ยกเลิกการจับคู่ • ยังไม่ได้ส่งข้อมูล";
                        // No file details disclosed before both devices explicitly approve.
                        server.close();report("จับคู่สำเร็จ • รอจอรถยืนยันรายการไฟล์");
                        writeManifest(out,manifest);
                        if(!in.readBoolean())return "จอรถยกเลิกการรับไฟล์";
                        for(DirectTransferStorage.Item item:batch){
                            check();Entry entry=item.entry;current=entry.path;int decision=in.readUnsignedByte();
                            if(decision==0){if(entry.directory)folders++;else skipped++;continue;}
                            if(decision!=1||entry.directory)throw new IOException("จอรถไม่สามารถเตรียมปลายทางได้");
                            try(InputStream source=storage.open(item)){sendFile(source,out,entry.size,this::bytes);}
                            if(!in.readBoolean())throw new IOException("จอรถตรวจสอบหรือบันทึกไฟล์ไม่สำเร็จ: "+entry.path);
                            good++;report("ยืนยัน SHA-256 แล้ว: "+entry.path+"\nผ่าน "+good+" • ข้าม "+skipped);
                        }
                        if(!in.readBoolean())throw new IOException("จอรถไม่ได้ยืนยันการจบงาน");
                        return finishText();
                    }catch(Exception e){
                        if(server.isClosed()||cancelled)throw e;
                        attempts++;last=stage+": "+describe(e);
                        report("จับคู่ยังไม่สำเร็จ ("+attempts+"/5) • "+last+"\nให้จอรถลองค้นหาอีกครั้ง");
                    }finally{activeSocket=null;}
                }
                throw new IOException((attempts>=5?"จับคู่ไม่สำเร็จ 5 ครั้ง":"หมดเวลารอการเชื่อมต่อ")+(last.isEmpty()?"":"\nสาเหตุล่าสุด: "+last));
            }
        }
    }
    private String receiveBatch(DirectTransferStorage.Node root,String manual)throws Exception{
        Socket raw=connectPhone(manual);activeSocket=raw;check();
        String phase="เปิด TLS";
        try(Socket socket=raw){
            SSLContext context=DirectTransferTls.client();
            String ip=socket.getInetAddress().getHostAddress();
            report("พบมือถือ "+ip+" • กำลังเข้ารหัสการเชื่อมต่อ");
            try(SSLSocket s=(SSLSocket)context.getSocketFactory().createSocket(socket,ip,PORT,true)){
                activeSocket=s;s.setEnabledProtocols(DirectTransferTls.protocols(s.getSupportedProtocols()));
                s.setEnabledCipherSuites(DirectTransferTls.ciphers(s.getSupportedCipherSuites()));
                s.setSoTimeout(15000);s.startHandshake();check();
                DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
                phase="จับคู่";
                String number=DirectTransferPairing.client(in,out,DirectTransferTls.peerCertificateHash(s));
                s.setSoTimeout(120000);
                boolean local=confirmPair(number,"มือถือ");
                if(!DirectTransferPairing.bothConfirmed(in,out,local))
                    return "ยกเลิกการจับคู่ • ยังไม่ได้รับข้อมูล";
                phase="รับไฟล์";report("จับคู่สำเร็จ • กำลังอ่านรายการไฟล์");
                List<Entry> manifest=readManifest(in);setTotal(manifest);
                try{storage.validateDestination(root,manifest);}catch(IOException ex){out.writeBoolean(false);out.flush();throw ex;}
                boolean approved=confirm(manifest,root);out.writeBoolean(approved);out.flush();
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
        }catch(Exception e){
            if(cancelled)throw e;
            throw new IOException(phase+": "+describe(e),e);
        }
    }
    private boolean confirmPair(String number,String other)throws InterruptedException{
        report("รหัสจับคู่: "+number+"\nตรวจว่าตรงกับ"+other+" แล้วกดตรงกันทั้งสองเครื่อง");
        CountDownLatch latch=new CountDownLatch(1);confirmation=latch;accepted=false;
        ui(()->{
            if(cancelled){latch.countDown();return;}
            LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(24),dp(10),dp(24),dp(8));
            TextView numberView=new TextView(this);numberView.setText(number);numberView.setTextSize(40);
            numberView.setGravity(Gravity.CENTER);numberView.setTypeface(Typeface.DEFAULT_BOLD);
            numberView.setTextColor(0xff13804f);content.addView(numberView);
            TextView hint=new TextView(this);hint.setText("เปรียบเทียบกับรหัสบน"+other+"\nกดตรงกันเฉพาะเมื่อเลขทั้ง 6 หลักเหมือนกัน");
            hint.setTextSize(17);hint.setGravity(Gravity.CENTER);content.addView(hint);
            confirmDialog=new AlertDialog.Builder(this).setTitle("ยืนยันการจับคู่").setView(content)
                .setPositiveButton("ตรงกัน",(d,w)->{accepted=true;latch.countDown();})
                .setNegativeButton("ไม่ตรงกัน / ยกเลิก",(d,w)->latch.countDown())
                .setOnCancelListener(d->latch.countDown()).show();
        });
        boolean completed=latch.await(90,TimeUnit.SECONDS);
        ui(()->{if(confirmDialog!=null){confirmDialog.dismiss();confirmDialog=null;}});
        confirmation=null;
        boolean ok=completed&&accepted&&!cancelled;
        if(ok)report("ยืนยันแล้ว • รอ"+other+"กดตรงกัน");
        return ok;
    }
    private boolean confirm(List<Entry> manifest,DirectTransferStorage.Node target)throws InterruptedException{
        int files=0,dirs=0;StringBuilder preview=new StringBuilder();LinkedHashSet<String> roots=new LinkedHashSet<>();
        for(Entry e:manifest){
            if(e.directory){dirs++;int slash=e.path.indexOf('/');roots.add(slash<0?e.path:e.path.substring(0,slash));}else files++;
            if(preview.length()<400)preview.append(e.directory?"📁 ":"").append(e.path).append("\n");
        }
        StringBuilder folderSummary=new StringBuilder();
        if(!roots.isEmpty()){
            folderSummary.append("\nสร้าง/รวมโฟลเดอร์หลัก ").append(roots.size()).append(" รายการ:");
            int shown=0;for(String name:roots){if(shown++==5){folderSummary.append("\n…");break;}folderSummary.append("\n📁 ").append(name);}
        }
        String folderName=target.name;
        try{if(isAppNode(target))folderName=appPath(target);}catch(Exception ignored){}
        final String message="จัดเก็บที่: "+folderName+"\n\n"+files+" ไฟล์ • "+dirs+" โฟลเดอร์ • "+(total<0?"ไม่ทราบขนาดทั้งหมด":human(total))+folderSummary+"\n\n"+preview+"\nจะรักษาโครงสร้างโฟลเดอร์เดิม และข้ามไฟล์ชื่อที่มีอยู่แล้ว ไม่เขียนทับ";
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
    private Button compact(LinearLayout row,String name,Runnable click,int weight,boolean accent){
        Button b=new Button(this);b.setAllCaps(false);b.setText(name);b.setTextSize(14);b.setMinHeight(dp(48));
        b.setTextColor(accent?BG:TEXT);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(accent?CYAN:CARD));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(weight==0?-2:0,-2,weight);params.setMargins(dp(3),0,dp(3),0);
        row.addView(b,params);b.setOnClickListener(v->{if(!busy)click.run();});actions.add(b);return b;
    }
    private void galleryBack(){
        if(!galleryParents.isEmpty()){
            ArrayList<DirectTransferStorage.Node> parents=new ArrayList<>(galleryParents);
            DirectTransferStorage.Node previous=parents.remove(parents.size()-1);
            showExplorer(previous,parents);
        }else returnToMain();
    }
    private void showExplorer(DirectTransferStorage.Node folder,List<DirectTransferStorage.Node> parents){
        if(folder==null){toast("ไม่พบโฟลเดอร์");return;}
        galleryFolder=folder;galleryParents=new ArrayList<>(parents);galleryNodes=new ArrayList<>();galleryPosition=0;
        thumbnailCache.evictAll();
        galleryShell();
        runJob(()->{
            List<DirectTransferStorage.Node> nodes=storage.children(folder);check();
            ui(()->{
                galleryNodes=new ArrayList<>(nodes);bindGallery();
            });
            return gallerySummary(nodes);
        });
    }
    private String gallerySummary(List<DirectTransferStorage.Node> nodes){
        int pictures=0,apks=0,dirs=0,other=0;
        for(DirectTransferStorage.Node n:nodes){if(n.dir)dirs++;else if(n.isImage())pictures++;else if(n.isApk())apks++;else other++;}
        return pictures+" รูป • "+dirs+" โฟลเดอร์ • "+apks+" APK"+(other==0?"":" • "+other+" ไฟล์อื่น")
            +(nodes.isEmpty()?"":"  |  แตะ ⋯ หรือกดค้างเพื่อจัดการ");
    }
    private void galleryShell(){
        clearScreens();inGallery=true;atHome=false;
        LinearLayout screen=new LinearLayout(this);screen.setOrientation(LinearLayout.VERTICAL);screen.setBackgroundColor(BG);applyInsets(screen,12,7,12,8);
        TextView heading=label("Explorer • รูปและไฟล์",22,TEXT);heading.setTypeface(Typeface.DEFAULT_BOLD);
        screen.addView(heading);
        StringBuilder path=new StringBuilder();
        for(DirectTransferStorage.Node n:galleryParents){if(path.length()>0)path.append(" / ");path.append(n.name);}
        if(path.length()>0)path.append(" / ");path.append(galleryFolder.name);
        explorerPath=label(path.toString(),14,CYAN);explorerPath.setMaxLines(2);screen.addView(explorerPath);
        LinearLayout toolbar=new LinearLayout(this);toolbar.setOrientation(LinearLayout.HORIZONTAL);
        compact(toolbar,galleryParents.isEmpty()?"กลับ":"↑ โฟลเดอร์ก่อนหน้า",this::galleryBack,1,false);
        compact(toolbar,"รีเฟรช",this::refreshGallery,1,false);
        compact(toolbar,"⋯ เครื่องมือ",this::galleryTools,1,false);
        screen.addView(toolbar,new LinearLayout.LayoutParams(-1,-2));
        galleryGrid=new GridView(this);
        galleryGrid.setNumColumns(GridView.AUTO_FIT);galleryGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        int width=getResources().getConfiguration().screenWidthDp;
        galleryGrid.setColumnWidth(dp(width>=800?184:width>=600?158:142));
        galleryGrid.setHorizontalSpacing(dp(8));galleryGrid.setVerticalSpacing(dp(8));
        galleryGrid.setPadding(0,dp(7),0,dp(7));galleryGrid.setClipToPadding(false);
        galleryGrid.setGravity(Gravity.CENTER);galleryGrid.setVerticalScrollBarEnabled(true);
        screen.addView(galleryGrid,new LinearLayout.LayoutParams(-1,0,1));
        status=label("กำลังอ่านรายการ...",14,MUTED);status.setGravity(Gravity.CENTER_VERTICAL);screen.addView(status);
        setContentView(screen);
    }
    private void galleryTools(){
        if(busy||!inGallery)return;
        List<String> names=new ArrayList<>();List<Runnable> items=new ArrayList<>();
        if(isAppNode(galleryFolder)){
            names.add("สร้างโฟลเดอร์");items.add(()->createFolderDialog(galleryFolder,newFolder->refreshGallery()));
            names.add("สร้างสถานีชาร์จ");items.add(this::createStationDialog);
            names.add("ตั้งรับไฟล์ในโฟลเดอร์นี้");items.add(this::receiveHere);
        }
        names.add("เปิดที่เก็บอื่น (ถ้ารถอนุญาต)");items.add(()->chooseStorage(BROWSE_TREE,null));
        new AlertDialog.Builder(this).setTitle("เครื่องมือ Explorer").setItems(names.toArray(new String[0]),(d,w)->items.get(w).run())
            .setNegativeButton("ปิด",null).show();
    }
    private void bindGallery(){
        if(!inGallery||galleryGrid==null)return;
        if(galleryAdapter!=null)galleryAdapter.close();
        final int width=getResources().getConfiguration().screenWidthDp;
        galleryAdapter=new DirectTransferGallery(this,storage,galleryNodes,thumbnailWorker,thumbnailCache,width>=800?148:width>=600?132:117,
            this::customCoverFor,node->{if(!busy&&inGallery){galleryPosition=galleryGrid.getFirstVisiblePosition();showItem(node);}},null);
        galleryGrid.setAdapter(galleryAdapter);
        galleryGrid.setOnItemClickListener((parent,view,pos,id)->{
            if(busy||pos<0||pos>=galleryNodes.size())return;
            galleryPosition=galleryGrid.getFirstVisiblePosition();
            DirectTransferStorage.Node node=galleryNodes.get(pos);
            if(node.dir){
                List<DirectTransferStorage.Node> p=new ArrayList<>(galleryParents);p.add(galleryFolder);showExplorer(node,p);
            }else if(node.isImage())openViewer(node);
            else showItem(node);
        });
        galleryGrid.setOnItemLongClickListener((parent,view,pos,id)->{
            if(!busy&&pos>=0&&pos<galleryNodes.size()){galleryPosition=galleryGrid.getFirstVisiblePosition();showItem(galleryNodes.get(pos));return true;}
            return false;
        });
        if(!galleryNodes.isEmpty())galleryGrid.setSelection(Math.min(galleryPosition,galleryNodes.size()-1));
        status.setText(galleryNodes.isEmpty()?"ยังไม่มีไฟล์ในที่เก็บนี้":gallerySummary(galleryNodes));
    }
    private void openViewer(DirectTransferStorage.Node requested){openViewer(requested,false);}
    private void openViewer(DirectTransferStorage.Node requested,boolean fromSource){
        viewerImages=new ArrayList<>();
        for(DirectTransferStorage.Node n:fromSource?sourceFolders:galleryNodes)if(n.isImage())viewerImages.add(n);
        int index=viewerImages.indexOf(requested);if(index<0)return;
        clearScreens();inViewer=true;viewerFromSource=fromSource;atHome=false;viewerIndex=index;
        LinearLayout screen=new LinearLayout(this);screen.setOrientation(LinearLayout.VERTICAL);screen.setBackgroundColor(0xff050a11);applyInsets(screen,3,3,3,3);
        viewerBar=new LinearLayout(this);viewerBar.setGravity(Gravity.CENTER_VERTICAL);
        compact(viewerBar,"‹ กลับ",this::backToGallery,0,false);
        LinearLayout headings=new LinearLayout(this);headings.setOrientation(LinearLayout.VERTICAL);headings.setPadding(dp(6),0,dp(4),0);
        viewerTitle=label("",16,TEXT);viewerTitle.setSingleLine(true);viewerTitle.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        viewerInfo=label("",12,CYAN);viewerInfo.setMaxLines(2);headings.addView(viewerTitle);headings.addView(viewerInfo);
        viewerBar.addView(headings,new LinearLayout.LayoutParams(0,-2,1));
        if(!fromSource)viewerScan=compact(viewerBar,"สแกน QR",()->setScanMode(true),0,true);
        compact(viewerBar,"⋯",this::viewerTools,0,false);
        screen.addView(viewerBar,new LinearLayout.LayoutParams(-1,-2));
        viewerImage=new ZoomImageView(this);viewerImage.setBackgroundColor(0xff050a11);
        viewerImage.setSwipeListener(new ZoomImageView.SwipeListener(){
            @Override public void onSwipeLeft(){shiftViewer(1);}
            @Override public void onSwipeRight(){shiftViewer(-1);}
        });
        viewerImage.enableDetailGestures(()->{if(scanMode)setScanMode(false);});
        screen.addView(viewerImage,new LinearLayout.LayoutParams(-1,0,1));
        viewerBottom=new LinearLayout(this);
        viewerPrev=compact(viewerBottom,"‹ ก่อนหน้า",()->shiftViewer(-1),1,false);
        if(fromSource)compact(viewerBottom,"✓ เลือก / ยกเลิก",this::toggleViewerSelection,2,true);
        else compact(viewerBottom,"พอดีจอ",()->viewerImage.resetZoom(),1,false);
        viewerNext=compact(viewerBottom,"ถัดไป ›",()->shiftViewer(1),1,false);
        screen.addView(viewerBottom,new LinearLayout.LayoutParams(-1,-2));
        status=label("กำลังโหลดรูป…",12,MUTED);status.setMaxLines(2);screen.addView(status);
        setContentView(screen);loadViewerImage();
    }
    private void toggleViewerSelection(){
        if(!viewerFromSource||busy)return;
        DirectTransferStorage.Node node=viewerImages.get(viewerIndex);
        try{
            String path=DirectTransferFolderPlan.childPath(relativeSourcePath(),node.name);
            if(folderChecks.covered(path)){toast("รูปนี้รวมอยู่ในโฟลเดอร์ที่เลือกแล้ว");return;}
            boolean next=!folderChecks.checked(path);setSourceCheck(path,next,node);
            updateViewerInfo(node);toast(next?"เลือกส่งรูปนี้แล้ว":"ยกเลิกการเลือกรูปนี้แล้ว");
        }catch(Exception e){error(e);}
    }
    private void viewerTools(){
        if(busy||!inViewer||viewerImages.isEmpty())return;
        List<String> names=new ArrayList<>();List<Runnable> choices=new ArrayList<>();
        names.add("ขยาย +");choices.add(()->viewerImage.zoomBy(1.5f));
        names.add("ย่อ −");choices.add(()->viewerImage.zoomBy(1f/1.5f));
        names.add("พอดีจอ");choices.add(()->viewerImage.resetZoom());
        names.add("ขนาดพิกเซล 1:1");choices.add(()->viewerImage.zoomToPixels());
        names.add("รายละเอียดรูป");choices.add(()->{
            DirectTransferStorage.Node n=viewerImages.get(viewerIndex);
            new AlertDialog.Builder(this).setTitle(n.name).setMessage(viewerInfo.getText()+"\n"+(n.size<0?"ไม่ทราบขนาด":human(n.size)))
                .setPositiveButton("ปิด",null).show();
        });
        if(viewerFromSource){names.add("เลือก / ยกเลิกการเลือกรูป");choices.add(this::toggleViewerSelection);}
        else{
            names.add("สแกน QR เต็มจอ");choices.add(()->setScanMode(true));
            names.add("จัดการรูป / เปลี่ยนชื่อ / ย้าย / ลบ");choices.add(()->showItem(viewerImages.get(viewerIndex)));
        }
        new AlertDialog.Builder(this).setTitle("เครื่องมือดูรูป").setItems(names.toArray(new String[0]),(d,w)->choices.get(w).run())
            .setNegativeButton("ปิด",null).show();
    }
    private void setScanMode(boolean enable){
        if(enable==scanMode)return;
        if(enable&&(!inViewer||viewerFromSource||viewerBitmap==null)){toast("รอให้โหลดรูปเสร็จก่อน");return;}
        Window window=getWindow();View decor=window.getDecorView();
        WindowManager.LayoutParams attrs=window.getAttributes();
        if(enable){previousBrightness=attrs.screenBrightness;previousSystemUi=decor.getSystemUiVisibility();attrs.screenBrightness=1f;}
        else attrs.screenBrightness=previousBrightness;
        window.setAttributes(attrs);scanMode=enable;
        int visibility=enable?View.GONE:View.VISIBLE;
        if(viewerBar!=null)viewerBar.setVisibility(visibility);
        if(viewerBottom!=null)viewerBottom.setVisibility(visibility);
        if(status!=null)status.setVisibility(visibility);
        if(Build.VERSION.SDK_INT>=30&&window.getInsetsController()!=null){
            if(enable){
                window.getInsetsController().setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                window.getInsetsController().hide(WindowInsets.Type.systemBars());
            }else window.getInsetsController().show(WindowInsets.Type.systemBars());
        }else decor.setSystemUiVisibility(enable?View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:previousSystemUi);
        if(enable)toast("สแกน QR • แตะรูปหรือกดกลับเพื่อออกจากเต็มจอ");
    }
    private void updateViewerInfo(DirectTransferStorage.Node node){
        String dimensions="";
        if(viewerDetail!=null){
            dimensions=" • "+viewerDetail.originalWidth+" × "+viewerDetail.originalHeight;
            if(viewerDetail.sample==1)dimensions+=" • ต้นฉบับ";
            else dimensions+=" • แสดง "+viewerDetail.bitmap.getWidth()+" × "+viewerDetail.bitmap.getHeight()+" (ตาม RAM)";
        }
        String checked="";
        if(viewerFromSource)try{
            String path=DirectTransferFolderPlan.childPath(relativeSourcePath(),node.name);
            checked=folderChecks.checked(path)?" • ✓ เลือกแล้ว":" • ยังไม่เลือก";
        }catch(Exception ignored){}
        viewerInfo.setText((viewerIndex+1)+" / "+viewerImages.size()+dimensions+checked);
    }
    private void shiftViewer(int delta){
        if(!inViewer||busy)return;
        int next=viewerIndex+delta;
        if(next<0||next>=viewerImages.size())return;
        viewerIndex=next;loadViewerImage();
    }
    private void updateViewerButtons(){
        if(inViewer&&viewerPrev!=null&&viewerNext!=null){
            viewerPrev.setEnabled(!busy&&viewerIndex>0);viewerNext.setEnabled(!busy&&viewerIndex+1<viewerImages.size());
        }
    }
    private void loadViewerImage(){
        if(!inViewer||viewerImage==null)return;
        DirectTransferStorage.Node node=viewerImages.get(viewerIndex);
        int token=++viewerGeneration;
        if(viewerTask!=null)viewerTask.cancel(true);
        viewerImage.setImageDrawable(null);viewerDetail=null;
        if(viewerBitmap!=null){viewerBitmap.recycle();viewerBitmap=null;}
        viewerTitle.setText(node.name);updateViewerInfo(node);
        report("กำลังโหลดรูป…");updateViewerButtons();
        viewerTask=viewerWorker.submit(()->{
            DirectTransferGallery.Detail detail=null;String failure="";
            try{detail=DirectTransferGallery.decodeDetail(storage,node);}
            catch(Exception|OutOfMemoryError ex){failure="ไม่สามารถเปิดรูปนี้ได้: "+(ex.getMessage()==null?ex.getClass().getSimpleName():ex.getMessage());}
            final DirectTransferGallery.Detail result=detail;final String message=failure;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||!inViewer||viewerGeneration!=token||viewerImage==null){
                    if(result!=null)result.bitmap.recycle();return;
                }
                if(result==null){if(scanMode)setScanMode(false);report(message);return;}
                viewerDetail=result;viewerBitmap=result.bitmap;viewerImage.setImageBitmap(viewerBitmap);viewerImage.resetZoom();updateViewerInfo(node);
                report("ปัดเพื่อเปลี่ยนรูป • สองนิ้วหรือแตะสองครั้งเพื่อซูม");
            });
        });
    }
    private void backToGallery(){
        if(!inViewer)return;
        if(scanMode){setScanMode(false);return;}
        if(viewerFromSource){
            int position=sourcePosition,offset=sourceOffset;folderPickerShell();
            sourceList.setSelectionFromTop(position,offset);
            report("แตะรูปเพื่อขยาย • ติ๊กเพื่อเลือกส่ง");
        }else{galleryShell();bindGallery();}
    }
    private void refreshGallery(){
        if(galleryFolder!=null){
            int position=inGallery&&galleryGrid!=null?galleryGrid.getFirstVisiblePosition():galleryPosition;
            showExplorer(galleryFolder,galleryParents);galleryPosition=position;
        }
    }
    private interface FolderChoice{void choose(DirectTransferStorage.Node folder);}
    private void createFolderDialog(DirectTransferStorage.Node parent,FolderChoice after){
        if(!isAppNode(parent)){toast("สร้างได้เฉพาะในพื้นที่แอป");return;}
        EditText name=new EditText(this);name.setSingleLine(true);name.setHint("ชื่อโฟลเดอร์ เช่น หัวชาร์จ 1");
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("สร้างโฟลเดอร์ใหม่").setView(name)
            .setPositiveButton("สร้าง",null).setNegativeButton("ยกเลิก",null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{
            try{
                File made=DirectTransferFileOps.createFolder(defaultRoot().file,parent.file,name.getText().toString().trim());
                DirectTransferStorage.Node folder=storage.localRoot(made);
                dialog.dismiss();after.choose(folder);
            }catch(Exception e){name.setError(e.getMessage());}
        }));
        dialog.show();
    }
    private void createStationDialog(){
        final DirectTransferStorage.Node parent=galleryFolder;
        if(!isAppNode(parent)){toast("สร้างได้เฉพาะในพื้นที่แอป");return;}
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(22),dp(8),dp(22),dp(8));
        EditText station=new EditText(this);station.setSingleLine(true);station.setHint("ชื่อสถานี เช่น ปตท. สุพรรณบุรี");form.addView(station);
        TextView prompt=new TextView(this);prompt.setText("จำนวนหัวชาร์จ");prompt.setPadding(0,dp(12),0,0);form.addView(prompt);
        NumberPicker count=new NumberPicker(this);count.setMinValue(1);count.setMaxValue(20);count.setValue(3);count.setWrapSelectorWheel(false);form.addView(count,new LinearLayout.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("สร้างสถานีและโฟลเดอร์หัวชาร์จ").setView(form)
            .setPositiveButton("สร้างสถานี",null).setNegativeButton("ยกเลิก",null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{
            try{
                count.clearFocus();
                File made=DirectTransferFileOps.createStation(defaultRoot().file,parent.file,station.getText().toString().trim(),count.getValue());
                DirectTransferStorage.Node folder=storage.localRoot(made);
                ArrayList<DirectTransferStorage.Node> p=new ArrayList<>(galleryParents);p.add(parent);
                dialog.dismiss();showExplorer(folder,p);
            }catch(Exception e){station.setError(e.getMessage());}
        }));
        dialog.show();
    }
    private void pickReceiveFolder(){
        try{
            DirectTransferStorage.Node start=isAppNode(root)&&root.dir?root:defaultRoot();
            chooseAppFolder(start,"เลือกโฟลเดอร์รับไฟล์",folder->{
                try{useAppDestination(folder);toast("เลือกแล้ว: "+appPath(folder));}catch(Exception e){error(e);}
            });
        }catch(Exception e){error(e);}
    }
    private void chooseAppFolder(DirectTransferStorage.Node folder,String purpose,FolderChoice after){
        if(busy)return;
        try{
            File base=defaultRoot().file;
            DirectTransferFileOps.managedFolder(base,folder.file);
            List<String> options=new ArrayList<>();List<Runnable> clicks=new ArrayList<>();
            options.add("✓ เลือกโฟลเดอร์นี้");clicks.add(()->after.choose(folder));
            if(!base.equals(folder.file)){
                options.add("↑ โฟลเดอร์ก่อนหน้า");clicks.add(()->{
                    try{chooseAppFolder(storage.localRoot(DirectTransferFileOps.managedFolder(base,folder.file.getParentFile())),purpose,after);}
                    catch(Exception e){error(e);}
                });
            }
            options.add("+ สร้างโฟลเดอร์ใหม่");clicks.add(()->createFolderDialog(folder,made->chooseAppFolder(made,purpose,after)));
            for(DirectTransferStorage.Node child:storage.children(folder))if(child.dir){
                options.add("📁 "+child.name);clicks.add(()->chooseAppFolder(child,purpose,after));
            }
            new AlertDialog.Builder(this).setTitle(purpose+"\n"+appPath(folder))
                .setItems(options.toArray(new String[0]),(d,w)->clicks.get(w).run()).setNegativeButton("ยกเลิก",null).show();
        }catch(Exception e){error(e);}
    }
    private void receiveHere(){setReceiveHere(galleryFolder);}
    private void setReceiveHere(DirectTransferStorage.Node folder){
        try{
            useAppDestination(folder);showMode(true);
        }catch(Exception e){error(e);}
    }
    private boolean manageable(DirectTransferStorage.Node node){
        try{return node!=null&&node.file!=null&&DirectTransferFileOps.managed(defaultRoot().file,node.file,false)!=null;}
        catch(Exception e){return false;}
    }
    private String relativeItem(DirectTransferStorage.Node node)throws IOException{
        return DirectTransferFileOps.relativeItem(defaultRoot().file,node.file);
    }
    private DirectTransferStorage.Node appImage(File base,String relative)throws IOException{
        validatePath(relative);
        File file=DirectTransferFileOps.managed(base,new File(base,relative),false);
        if(!file.isFile()||!DirectTransferStorage.mimeFor(file.getName()).startsWith("image/"))
            throw new IOException("ไม่พบรูปที่เลือก");
        return new DirectTransferStorage.Node(file,null,file.getName(),DirectTransferStorage.mimeFor(file.getName()),file.length(),false);
    }
    private DirectTransferStorage.Node customCoverFor(DirectTransferStorage.Node folder){
        try{
            if(!folder.dir||!manageable(folder))return null;
            File base=defaultRoot().file;
            String path=DirectTransferFileOps.relativeItem(base,folder.file),photo=coverIndex.get(path);
            if(photo==null||path.equals(photo)||!DirectTransferCoverIndex.within(path,photo))return null;
            return appImage(base,photo);
        }catch(Exception ignored){return null;}
    }
    private boolean saveCovers(){
        android.content.SharedPreferences.Editor editor=getSharedPreferences(COVER_PREFS,MODE_PRIVATE).edit().clear();
        for(Map.Entry<String,String> e:coverIndex.snapshot().entrySet())editor.putString(e.getKey(),e.getValue());
        return editor.commit();
    }
    private boolean pruneCovers(File base,String affected){
        if(affected==null||affected.isEmpty()||!base.isDirectory())return true;
        boolean changed=false;
        for(Map.Entry<String,String> e:coverIndex.snapshot().entrySet()){
            if(!DirectTransferCoverIndex.within(affected,e.getKey())&&!DirectTransferCoverIndex.within(affected,e.getValue()))continue;
            try{
                File folder=DirectTransferFileOps.managed(base,new File(base,e.getKey()),false);
                if(!folder.isDirectory()||!DirectTransferCoverIndex.within(e.getKey(),e.getValue()))throw new IOException("ปกไม่พร้อม");
                appImage(base,e.getValue());
            }catch(Exception ex){changed|=coverIndex.clear(e.getKey());}
        }
        return !changed||saveCovers();
    }
    private void updateReceiveAfterRename(String oldPath,String newPath){
        if(!"app".equals(destinationKind))return;
        String remembered=getPreferences(0).getString("app_receive_folder","");
        if(!DirectTransferCoverIndex.within(oldPath,remembered))return;
        String next=DirectTransferCoverIndex.rebase(remembered,oldPath,newPath);
        getPreferences(0).edit().putString("app_receive_folder",next).apply();
        try{root=restoreAppFolder();}catch(Exception e){root=null;}
    }
    private void updateReceiveAfterDelete(){
        if(!"app".equals(destinationKind))return;
        try{root=restoreAppFolder();}catch(Exception e){root=null;}
    }
    private void chooseFolderCover(DirectTransferStorage.Node owner){
        if(busy||!owner.dir||!manageable(owner)){toast("เลือกปกได้เฉพาะโฟลเดอร์ในพื้นที่แอป");return;}
        coverOwner=owner;coverCandidates=new ArrayList<>();clearScreens();inCoverPicker=true;atHome=false;
        LinearLayout screen=new LinearLayout(this);screen.setOrientation(LinearLayout.VERTICAL);screen.setBackgroundColor(BG);applyInsets(screen,12,8,12,8);
        TextView header=label("เลือกภาพปก • "+owner.name,22,TEXT);header.setTypeface(Typeface.DEFAULT_BOLD);header.setMaxLines(2);screen.addView(header);
        LinearLayout top=new LinearLayout(this);
        compact(top,"‹ กลับ",this::refreshGallery,1,false);
        compact(top,"ปกอัตโนมัติ",()->resetCover(owner),1,false);
        screen.addView(top,new LinearLayout.LayoutParams(-1,-2));
        galleryGrid=new GridView(this);galleryGrid.setNumColumns(GridView.AUTO_FIT);galleryGrid.setColumnWidth(dp(155));
        galleryGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);galleryGrid.setHorizontalSpacing(dp(8));galleryGrid.setVerticalSpacing(dp(8));
        screen.addView(galleryGrid,new LinearLayout.LayoutParams(-1,0,1));
        status=label("กำลังหารูปในโฟลเดอร์และโฟลเดอร์ย่อย...",14,MUTED);screen.addView(status);
        setContentView(screen);
        runJob(()->{
            List<DirectTransferStorage.Node> pictures=new ArrayList<>();
            ArrayDeque<DirectTransferStorage.Node> queue=new ArrayDeque<>();queue.add(owner);
            int visited=0;File base=defaultRoot().file;
            while(!queue.isEmpty()){
                check();DirectTransferStorage.Node dir=queue.removeFirst();
                DirectTransferFileOps.managedFolder(base,dir.file);
                for(DirectTransferStorage.Node node:storage.children(dir)){
                    check();if(++visited>50000)throw new IOException("จำนวนรายการมากเกินขีดจำกัดการเลือกภาพปก");
                    if(node.file==null)continue;
                    DirectTransferFileOps.managed(base,node.file,false);
                    if(node.dir)queue.addLast(node);else if(node.isImage())pictures.add(node);
                }
            }
            check();ui(()->{
                if(!inCoverPicker||coverOwner!=owner)return;
                coverCandidates=pictures;bindCoverChoices(owner);
            });
            return pictures.isEmpty()?"ไม่มีรูปในโฟลเดอร์นี้":"พบ "+pictures.size()+" รูป • แตะรูปที่ต้องการเพื่อทำปก";
        });
    }
    private void bindCoverChoices(DirectTransferStorage.Node owner){
        if(!inCoverPicker||galleryGrid==null)return;
        if(galleryAdapter!=null)galleryAdapter.close();
        galleryAdapter=new DirectTransferGallery(this,storage,coverCandidates,thumbnailWorker,thumbnailCache,132,null,null,node->{
            try{return owner.file.toPath().relativize(node.file.toPath()).toString().replace(File.separatorChar,'/');}
            catch(Exception e){return node.name;}
        });
        galleryGrid.setAdapter(galleryAdapter);
        galleryGrid.setOnItemClickListener((parent,view,pos,id)->{
            if(!busy&&inCoverPicker&&pos>=0&&pos<coverCandidates.size())applyCover(owner,coverCandidates.get(pos));
        });
    }
    private void applyCover(DirectTransferStorage.Node owner,DirectTransferStorage.Node photo){
        if(busy||!manageable(owner)||!manageable(photo)||!owner.dir||!photo.isImage())return;
        final String[] outcome={null};
        runJob(()->{
            try{
                File base=defaultRoot().file;
                String folderPath=DirectTransferFileOps.relativeItem(base,owner.file),photoPath=DirectTransferFileOps.relativeItem(base,photo.file);
                if(!DirectTransferCoverIndex.within(folderPath,photoPath)||folderPath.equals(photoPath))throw new IOException("รูปปกต้องอยู่ในโฟลเดอร์นี้");
                DirectTransferStorage.Node checked=appImage(base,photoPath);
                Bitmap test=DirectTransferGallery.decode(storage,checked,340);test.recycle();check();
                coverIndex.set(folderPath,photoPath);
                outcome[0]=saveCovers()?"ตั้งภาพปกแล้ว":"ตั้งภาพปกแล้ว แต่บันทึกค่าถาวรไม่สำเร็จ";
            }catch(Exception e){outcome[0]="ตั้งภาพปกไม่สำเร็จ: "+describe(e);}
            catch(OutOfMemoryError e){outcome[0]="ตั้งภาพปกไม่สำเร็จ: หน่วยความจำไม่เพียงพอ";}
            return outcome[0];
        },()->{
            if(outcome[0]!=null){
                if(outcome[0].startsWith("ตั้งภาพปกแล้ว"))refreshGallery();
                toast(outcome[0]);
            }
        });
    }
    private void resetCover(DirectTransferStorage.Node owner){
        if(busy||!manageable(owner)||!owner.dir)return;
        try{
            coverIndex.clear(relativeItem(owner));boolean saved=saveCovers();
            refreshGallery();toast(saved?"กลับไปใช้ปกอัตโนมัติแล้ว":"เปลี่ยนปกแล้ว แต่บันทึกค่าถาวรไม่สำเร็จ");
        }catch(Exception e){error(e);}
    }
    private void renameItem(DirectTransferStorage.Node node){
        if(busy||!manageable(node)){toast("เปลี่ยนชื่อได้เฉพาะรายการในพื้นที่แอป");return;}
        // Keep the file extension (APK/JPG/etc.) intact; the user edits only the filename.
        int dot=node.dir?-1:node.name.lastIndexOf('.');
        final String extension=dot>0?node.name.substring(dot):"";
        String baseName=dot>0?node.name.substring(0,dot):node.name;
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(20),dp(10),dp(20),dp(6));
        EditText input=new EditText(this);input.setSingleLine(true);input.setText(baseName);input.selectAll();content.addView(input);
        if(!extension.isEmpty()){
            TextView hint=new TextView(this);hint.setText("นามสกุลไฟล์คงเดิม: "+extension);content.addView(hint);
        }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(node.dir?"เปลี่ยนชื่อโฟลเดอร์":"เปลี่ยนชื่อไฟล์").setView(content)
            .setPositiveButton("บันทึก",null).setNegativeButton("ยกเลิก",null).create();
        dialog.setOnShowListener(v->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{
            String edited=input.getText().toString().trim();
            String name=edited+extension;
            try{
                if(edited.isEmpty())throw new IOException("กรุณาใส่ชื่อใหม่");
                if(busy)return;
                File base=defaultRoot().file;
                String oldPath=DirectTransferFileOps.relativeItem(base,node.file);
                File renamed=DirectTransferFileOps.renameLocal(base,node.file,name);
                String newPath=DirectTransferFileOps.relativeItem(base,renamed);
                dialog.dismiss();
                boolean metadataOk=true;
                try{if(coverIndex.remap(oldPath,newPath))metadataOk=saveCovers();}catch(Exception ex){metadataOk=false;}
                updateReceiveAfterRename(oldPath,newPath);
                refreshGallery();toast(metadataOk?"เปลี่ยนชื่อสำเร็จ":"เปลี่ยนชื่อสำเร็จ แต่บันทึกข้อมูลปกไม่สำเร็จ");
            }catch(Exception e){input.setError(e.getMessage());}
        }));
        dialog.show();
    }
    private void confirmDeleteTree(DirectTransferStorage.Node node){
        if(busy||!manageable(node)||!node.dir){toast("ลบได้เฉพาะโฟลเดอร์ในพื้นที่แอป");return;}
        final DirectTransferFileOps.DeletePlan[] planned={null};
        final String[] failure={null};
        runJob(()->{
            try{
                report("กำลังนับไฟล์และโฟลเดอร์ย่อย...");
                planned[0]=DirectTransferFileOps.prepareDeleteTree(defaultRoot().file,node.file);check();
                return "ตรวจสอบรายการลบแล้ว";
            }catch(Exception e){planned[0]=null;failure[0]=describe(e);return "ยังไม่ได้ลบ: "+failure[0];}
        },()->{
            if(planned[0]==null){if(failure[0]!=null)toast(failure[0]);return;}
            if(cancelled)return;
            DirectTransferFileOps.DeletePlan plan=planned[0];
            String displayPath=plan.root.toPath().relativize(plan.folder.toPath()).toString().replace(File.separatorChar,'/');
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("ลบทั้งโฟลเดอร์?")
                .setMessage("BYD Transfer / "+displayPath.replace("/"," / ")+"\n\n"+plan.files+" ไฟล์ • "+Math.max(0,plan.folders-1)+" โฟลเดอร์ย่อย\nขนาดรวม "+human(plan.bytes)+"\n\nจะลบทั้งหมดภายในโฟลเดอร์นี้ รวมถึงรูปและไฟล์อื่น กู้คืนจากแอปไม่ได้ และไม่กระทบต้นฉบับที่มือถือ")
                .setPositiveButton("ลบทั้งหมด",(d,w)->deleteConfirmedTree(plan))
                .setNegativeButton("ยกเลิก",null).create();
            dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xffd32f2f));
            dialog.show();
        });
    }
    private void deleteConfirmedTree(DirectTransferFileOps.DeletePlan plan){
        if(busy)return;
        final String[] outcome={null};
        runJob(()->{
            String path=plan.root.toPath().relativize(plan.folder.toPath()).toString().replace(File.separatorChar,'/');
            try{
                report("กำลังลบเฉพาะโฟลเดอร์ที่ยืนยัน...");
                int count=DirectTransferFileOps.executeDeleteTree(plan);
                boolean saved=true;
                try{if(coverIndex.removePath(path))saved=saveCovers();}catch(Exception ex){saved=false;}
                outcome[0]="ลบสำเร็จ "+count+" รายการ"+(saved?"":" • บันทึกข้อมูลปกไม่สำเร็จ");
            }catch(DirectTransferFileOps.DeleteFailure e){
                outcome[0]=e.getMessage();
                try{if(!pruneCovers(plan.root,path))outcome[0]+=" • บันทึกข้อมูลปกไม่สำเร็จ";}catch(Exception ignored){}
            }catch(Exception e){
                outcome[0]="ยังไม่ได้ลบ: "+describe(e);
            }
            return outcome[0];
        },()->{
            updateReceiveAfterDelete();refreshGallery();
            if(outcome[0]!=null)toast(outcome[0]);
        });
    }
    private void pickMoveFolder(DirectTransferStorage.Node source){
        if(!isAppNode(source)||source.dir)return;
        try{
            chooseAppFolder(defaultRoot(),"ย้าย "+source.name,folder->{
                try{
                    new AlertDialog.Builder(this).setTitle("ยืนยันย้ายไฟล์")
                        .setMessage(source.name+"\nไปยัง "+appPath(folder)+"\nไม่เขียนทับไฟล์เดิม")
                        .setPositiveButton("ย้าย",(d,w)->{
                            try{
                                File base=defaultRoot().file;
                                String oldPath=DirectTransferFileOps.relativeItem(base,source.file);
                                DirectTransferFileOps.moveLocal(base,source.file,folder.file);
                                String newPath=DirectTransferFileOps.relativeItem(base,new File(folder.file,source.name));
                                boolean saved=true;
                                try{if(coverIndex.remap(oldPath,newPath))saved=saveCovers();}catch(Exception ex){saved=false;}
                                refreshGallery();toast(saved?"ย้ายไฟล์สำเร็จ":"ย้ายไฟล์สำเร็จ แต่บันทึกข้อมูลปกไม่สำเร็จ");
                            }catch(Exception e){error(e);}
                        }).setNegativeButton("ยกเลิก",null).show();
                }catch(Exception e){error(e);}
            });
        }catch(Exception e){error(e);}
    }
    private void confirmDelete(DirectTransferStorage.Node node){
        if(busy||!manageable(node)){toast("ลบได้เฉพาะไฟล์ในพื้นที่แอป");return;}
        if(node.dir){confirmDeleteTree(node);return;}
        new AlertDialog.Builder(this).setTitle("ลบไฟล์นี้?")
            .setMessage(node.name+"\nลบเฉพาะไฟล์ในพื้นที่ BYD Transfer ไม่กระทบต้นฉบับที่ผู้ส่ง กู้คืนจากแอปไม่ได้")
            .setPositiveButton("ลบ",(d,w)->{
                try{
                    File base=defaultRoot().file;String path=DirectTransferFileOps.relativeItem(base,node.file);
                    DirectTransferFileOps.deleteLocal(base,node.file);
                    boolean saved=!coverIndex.removePath(path)||saveCovers();
                    if(inViewer&&viewerImages.size()>1){
                        viewerImages.remove(node);galleryNodes.remove(node);thumbnailCache.evictAll();
                        viewerIndex=Math.min(viewerIndex,viewerImages.size()-1);loadViewerImage();
                    }else refreshGallery();
                    toast(saved?"ลบสำเร็จ":"ลบสำเร็จ แต่บันทึกข้อมูลปกไม่สำเร็จ");
                }catch(Exception e){error(e);}
            }).setNegativeButton("ยกเลิก",null).show();
    }
    private void showItem(DirectTransferStorage.Node node){
        List<String> names=new ArrayList<>();List<Runnable> choices=new ArrayList<>();
        boolean managed=manageable(node);
        if(node.dir){
            names.add("เปิดโฟลเดอร์");choices.add(()->{
                ArrayList<DirectTransferStorage.Node> p=new ArrayList<>(galleryParents);p.add(galleryFolder);showExplorer(node,p);
            });
            if(managed){
                names.add("รับไฟล์เข้าโฟลเดอร์นี้");choices.add(()->setReceiveHere(node));
                names.add("เลือกภาพปกจากรูปในโฟลเดอร์");choices.add(()->chooseFolderCover(node));
                try{if(coverIndex.get(relativeItem(node))!=null){names.add("คืนปกอัตโนมัติ");choices.add(()->resetCover(node));}}catch(Exception ignored){}
                names.add("เปลี่ยนชื่อโฟลเดอร์");choices.add(()->renameItem(node));
                names.add("ลบทั้งโฟลเดอร์และไฟล์ภายใน");choices.add(()->confirmDeleteTree(node));
            }
            new AlertDialog.Builder(this).setTitle(node.name).setItems(names.toArray(new String[0]),(d,w)->choices.get(w).run()).setNegativeButton("ปิด",null).show();
            return;
        }
        if(node.isImage()&&!inViewer){
            names.add("ดูรูปเต็มจอ");choices.add(()->openViewer(node));
        }
        if(managed){
            if(node.isImage()&&galleryFolder!=null&&manageable(galleryFolder)){
                names.add("ใช้รูปนี้เป็นปกโฟลเดอร์");choices.add(()->applyCover(galleryFolder,node));
            }
            names.add("เปลี่ยนชื่อไฟล์");choices.add(()->renameItem(node));
            names.add("ย้ายไปโฟลเดอร์ในแอป");choices.add(()->pickMoveFolder(node));
            names.add("ลบไฟล์นี้");choices.add(()->confirmDelete(node));
        }
        names.add("คัดลอกไป Flash Drive (ถ้ารถอนุญาต)");choices.add(()->{pendingCopy=node;chooseUsb(COPY_TREE);});
        if(Build.VERSION.SDK_INT>=29){
            names.add("คัดลอกไป Downloads ในเครื่อง");choices.add(()->{pendingCopy=node;selectRoot(COPY_TREE,"downloads",null,null);});
        }
        names.add("คัดลอกไปพื้นที่แอป / โฟลเดอร์อื่น");choices.add(()->chooseStorage(COPY_TREE,node));
        new AlertDialog.Builder(this).setTitle(node.name+" • "+(node.size<0?"ขนาดไม่ทราบ":human(node.size)))
            .setItems(names.toArray(new String[0]),(d,w)->choices.get(w).run())
            .setNegativeButton("ปิด",null).show();
    }
    private void ui(Runnable r){runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())r.run();});}
    private void report(String s){ui(()->{if(status!=null)status.setText(s);});}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void error(Exception e){toast(describe(e));}
    private String describe(Exception e){String message=e.getMessage();return e.getClass().getSimpleName()+(message==null||message.isEmpty()?"":": "+message);}
    @Override public void onBackPressed(){
        if(busy){cancel();return;}
        if(inCoverPicker)refreshGallery();else if(inFolderPicker)sourceBack();else if(inViewer)backToGallery();else if(inGallery)galleryBack();else if(atHome)finish();else returnToMain();
    }
    @Override protected void onStop(){super.onStop();if(busy)cancel();}
    @Override protected void onDestroy(){
        cancel();closeSourcePicker();closeGallery();closeViewer();thumbnailCache.evictAll();
        thumbnailWorker.shutdownNow();viewerWorker.shutdownNow();worker.shutdownNow();super.onDestroy();
    }
}
