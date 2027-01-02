package com.pcopi.bydphonespace;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class BydPhoneSpaceActivity extends Activity {
    private static final int REQ_OVERLAY = 5101;
    private boolean startOverlayWhenAllowed = false;
    private boolean openMapsWhenAllowed = false;
    private boolean extraTools = false;

    private final int BG = Color.rgb(7, 16, 27);
    private final int CARD = Color.rgb(17, 31, 47);
    private final int CARD2 = Color.rgb(22, 39, 58);
    private final int TEXT = Color.rgb(242, 247, 252);
    private final int MUTED = Color.rgb(157, 177, 197);
    private final int CYAN = Color.rgb(77, 196, 255);
    private final int GREEN = Color.rgb(93, 219, 168);

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + .5f); }
    private GradientDrawable rounded(int c, float r) { GradientDrawable d = new GradientDrawable(); d.setColor(c); d.setCornerRadius(dp(r)); return d; }
    private TextView tv(String s, float z, int c, boolean bold) { TextView v = new TextView(this); v.setText(s); v.setTextSize(z); v.setTextColor(c); v.setTypeface(Typeface.create("sans", bold ? Typeface.BOLD : Typeface.NORMAL)); return v; }

    private TextView chip(String text, boolean on) {
        TextView v = tv((on ? "●  " : "○  ") + text, 12.5f, on ? GREEN : MUTED, true);
        v.setGravity(Gravity.CENTER); v.setPadding(dp(12), dp(8), dp(12), dp(8)); v.setBackground(rounded(Color.rgb(13,27,42), 18));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2,-2); p.setMargins(0,0,dp(8),0); v.setLayoutParams(p); return v;
    }

    private LinearLayout card(String icon, String title, String sub, View.OnClickListener click) {
        LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL); c.setGravity(Gravity.CENTER_VERTICAL); c.setPadding(dp(15),dp(12),dp(15),dp(12));c.setMinimumHeight(dp(116)); c.setBackground(rounded(CARD,22)); c.setClickable(true); c.setOnClickListener(click);
        TextView i=tv(icon,27,TEXT,false); c.addView(i,new LinearLayout.LayoutParams(-1,dp(40)));
        c.addView(tv(title,17.5f,TEXT,true)); TextView s=tv(sub,12.5f,MUTED,false); s.setPadding(0,dp(5),0,0); c.addView(s); return c;
    }

    private void row(LinearLayout root, LinearLayout a, LinearLayout b) {
        LinearLayout r=new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams p1=new LinearLayout.LayoutParams(0,-2,1); p1.setMargins(0,0,dp(6),dp(12)); r.addView(a,p1);
        LinearLayout.LayoutParams p2=new LinearLayout.LayoutParams(0,-2,1); p2.setMargins(dp(6),0,0,dp(12)); r.addView(b,p2); root.addView(r);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildHome();
        routeSharedIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        routeSharedIntent(intent);
    }

    private void routeSharedIntent(Intent source) {
        if (source == null) return;
        String action = source.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        Intent forward = new Intent(this, ShareImportActivity.class);
        forward.setAction(action);
        forward.setType(source.getType());
        forward.setClipData(source.getClipData());
        forward.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = source.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) forward.putExtra(Intent.EXTRA_STREAM, u);
        } else {
            java.util.ArrayList<Uri> list = source.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) forward.putParcelableArrayListExtra(Intent.EXTRA_STREAM, list);
        }
        source.setAction(null);
        startActivity(forward);
    }

    private LinearLayout page(String title,String subtitle){
        ScrollView sv=new ScrollView(this);sv.setFillViewport(true);sv.setBackgroundColor(BG);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(20),dp(18),dp(20),dp(24));root.setBackgroundColor(BG);sv.addView(root);
        if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars());
            v.setPadding(dp(20)+bars.left,dp(18)+bars.top,dp(20)+bars.right,dp(24)+bars.bottom);return insets;
        });
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);LinearLayout names=new LinearLayout(this);names.setOrientation(LinearLayout.VERTICAL);
        names.addView(tv(title,25,TEXT,true));
        if(subtitle!=null&&!subtitle.isEmpty()){TextView sub=tv(subtitle,13.5f,MUTED,false);sub.setPadding(0,dp(4),0,0);names.addView(sub);}
        top.addView(names,new LinearLayout.LayoutParams(0,-2,1));
        TextView ver=tv("V0.7.12",12,CYAN,true);ver.setPadding(dp(12),dp(8),dp(12),dp(8));ver.setGravity(Gravity.CENTER);ver.setBackground(rounded(Color.rgb(11,43,66),18));top.addView(ver);root.addView(top);
        setContentView(sv);return root;
    }
    private void direct(String mode){
        Intent i=new Intent(this,DirectTransferActivity.class);i.putExtra("direct_mode",mode);startActivity(i);
    }
    private void buildHome(){
        extraTools=false;LinearLayout root=page("BYD PHONE SPACE","รูปภาพ • QR ชาร์จ EV • ส่ง/รับไฟล์");
        LinearLayout explorer=card("▣","Explorer • รูปและ QR ชาร์จ EV","เปิดโฟลเดอร์สถานีชาร์จ • ดูรูปเต็มจอ • ขยายภาพ",v->direct("explorer"));
        explorer.setBackground(rounded(Color.rgb(16,54,76),22));
        LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(-1,-2);ep.setMargins(0,dp(18),0,dp(12));root.addView(explorer,ep);
        row(root,card("⇧","ส่งไฟล์จากมือถือ","เลือกภาพหรือหลายโฟลเดอร์",v->direct("send")),
            card("⇩","รับไฟล์ที่จอรถ","จับคู่ Wi-Fi อัตโนมัติ",v->direct("receive")));
        LinearLayout more=card("⋯","เครื่องมือเพิ่มเติม","นำทาง • NAS • Overlay • APK • ตรวจสอบเครื่อง",v->buildTools());
        LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-1,-2);mp.setMargins(0,0,0,dp(8));root.addView(more,mp);
    }
    private void buildTools(){
        extraTools=true;LinearLayout root=page("เครื่องมือเพิ่มเติม","");
        Button back=new Button(this);back.setAllCaps(false);back.setText("‹ กลับหน้าหลัก");back.setTextColor(TEXT);
        back.setBackground(rounded(CARD,12));back.setOnClickListener(v->buildHome());
        LinearLayout.LayoutParams backp=new LinearLayout.LayoutParams(-1,dp(48));backp.setMargins(0,dp(12),0,dp(16));root.addView(back,backp);
        LinearLayout hero=new LinearLayout(this); hero.setOrientation(LinearLayout.VERTICAL); hero.setPadding(dp(18),dp(17),dp(18),dp(17)); hero.setBackground(rounded(CARD2,24));
        hero.addView(tv("QUICK OVERLAY",12,CYAN,true)); TextView ht=tv("เรียกเครื่องมือของเราโดยไม่ปิดการนำทาง",19,TEXT,true); ht.setPadding(0,dp(7),0,dp(5)); hero.addView(ht); hero.addView(tv("บนโทรศัพท์ใช้ Overlay ได้ตามเดิม • จอ BYD บางรุ่นไม่อนุญาต ให้ใช้เมนูปกติแทน",13.5f,MUTED,false));
        Button ob=new Button(this); ob.setText(Settings.canDrawOverlays(this)?"เปิด Quick Overlay":"อนุญาต Quick Overlay"); ob.setAllCaps(false); ob.setTextSize(15.5f); ob.setTextColor(Color.rgb(4,22,33)); ob.setTypeface(Typeface.DEFAULT_BOLD); ob.setBackground(rounded(CYAN,18)); LinearLayout.LayoutParams op=new LinearLayout.LayoutParams(-1,dp(54)); op.setMargins(0,dp(15),0,0); hero.addView(ob,op); ob.setOnClickListener(v->ensureOverlay(false)); root.addView(hero);
        row(root, card("⌖","Google Maps / GPack","Maps บนโทรศัพท์ • GPack บนรถ",v->{if(isBydHost())openMapsOnly();else ensureOverlay(true);}), card("▣","รูปภาพนำทาง","GPS • เปลี่ยนชื่อ • นำทาง",v->startActivity(new Intent(this,RouteImagesActivity.class))));
        row(root, card("★","เส้นทางของฉัน","ชุดรูป • โปรด • ล่าสุด",v->startActivity(new Intent(this,RoutesActivity.class))), card("▤","NAS นำเข้ารูป","LAN → Tailscale • เลือกได้หลายรูป",v->startActivity(new Intent(this,NasConnectActivity.class))));
        row(root, card("⌕","ไฟล์ / Flash Drive","ค้นหารูปในเครื่องและ USB",v->openImageBrowser()), card("＋","แอป / APK","Maps • Gboard • ติดตั้ง APK",v->startActivity(new Intent(this,AppManagerActivity.class))));

        TextView car=tv("เตรียมทดสอบบนจอรถ",16,MUTED,true);car.setPadding(dp(2),dp(14),0,dp(10));root.addView(car);
        LinearLayout inspector=card("◉","ตรวจสอบเครื่อง / จอรถ","Android • GPS • ไมค์ • Maps • Gboard • APK • Overlay",v->startActivity(new Intent(this,DeviceInspectorActivity.class)));
        root.addView(inspector,new LinearLayout.LayoutParams(-1,dp(126)));
        LinearLayout gpackInstaller=card("▣","GPack Installer / Companion","ตรวจทางติดตั้งตัวช่วยนำทางภายใน GPack",v->
            startActivity(new Intent(this,GpackInstallerActivity.class)));
        LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(-1,dp(126));
        gp.setMargins(0,dp(10),0,0);
        root.addView(gpackInstaller,gp);
        LinearLayout mapsBridge=card("↗","ทดสอบเชื่อม Google Maps / GPack","ลองส่งพิกัด • ตรวจตัวรับ • บันทึกวิธีที่ผ่านจริง",v->startActivity(new Intent(this,NavigationBridgeActivity.class)));
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,dp(126));bp.setMargins(0,dp(10),0,0);root.addView(mapsBridge,bp);
        LinearLayout nativeGpack=card("↗","GPack Maps • ทดสอบครั้งเดียว","รวมผล APK จริง + V0.1.6 • เลือกส่งพิกัดได้หลายแบบ",
            v->startActivity(new Intent(this,GpackUnifiedNavigationActivity.class)));
        LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(-1,dp(126));
        np.setMargins(0,dp(10),0,0);
        root.addView(nativeGpack,np);
        LinearLayout assistedGpack=card("⌖","GPack ใส่จุดหมายโดยตรง",
            "Input Bridge • แป้นพิมพ์เฉพาะกิจ + Accessibility (เลือกใช้เอง)",
            v->startActivity(new Intent(this,GpackInputBridgeActivity.class)));
        LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(-1,dp(126));
        ap.setMargins(0,dp(10),0,0);root.addView(assistedGpack,ap);
        LinearLayout voiceGpack=card("🎤","Gboard / ค้นหาด้วยเสียง","ตรวจ Gboard บนรถและภายใน GPack • ทดสอบเสียงภาษาไทย",
            v->startActivity(new Intent(this,GpackVoiceKeyboardActivity.class)));
        LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(-1,dp(126));
        vp.setMargins(0,dp(10),0,0);
        root.addView(voiceGpack,vp);

    }

    @Override public void onBackPressed(){
        if(extraTools)buildHome();else super.onBackPressed();
    }

    private void openImageBrowser() { Intent i = new Intent(this, RouteImagesActivity.class); i.putExtra("openPicker", true); startActivity(i); }
    private boolean isBydHost(){
        return Build.MANUFACTURER!=null&&Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT).contains("byd");
    }
    private void openMapsOnly() {
        Intent app=getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
        if(app!=null){startActivity(app);return;}
        if(GpackShortcutHelper.confirmed(this)&&GpackShortcutHelper.open(this))return;
        if(NavigationBridge.hasGpack(this)&&NavigationBridge.openGpack(this))return;
        startActivity(new Intent(this,NavigationBridgeActivity.class));
    }
    private void ensureOverlay(boolean openMapsAfter) {
        openMapsWhenAllowed = openMapsAfter;
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)){
            if(openMapsAfter){
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Quick Overlay ยังไม่ได้รับอนุญาต")
                        .setMessage("จอ BYD ยังไม่อนุญาตหน้าต่างลอย คุณสามารถเปิดตัวนำทาง/หน้าทดสอบ GPack โดยไม่ใช้ Overlay ก่อน หรือไปตั้งค่าสิทธิ์เพิ่มเติม")
                        .setPositiveButton("เปิดโดยไม่ใช้ Overlay",(d,w)->openMapsOnly())
                        .setNeutralButton("ตั้งค่า Overlay",(d,w)->{
                            startOverlayWhenAllowed=true;
                            openMapsWhenAllowed=true;
                            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())),REQ_OVERLAY);
                        }).setNegativeButton("ยกเลิก",null).show();
                return;
            }
            boolean byd=Build.MANUFACTURER!=null&&Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT).contains("byd");
            if(byd){
                new android.app.AlertDialog.Builder(this)
                    .setTitle("จอ BYD ไม่อนุญาต Quick Overlay")
                    .setMessage("ระบบ BYD อาจจำกัดหน้าต่างลอยของแอปที่ติดตั้งเพิ่ม\n"
                        +"ใช้เมนู BYD Phone Space ได้ตามปกติโดยไม่ต้องใช้ Overlay\n"
                        +"หากต้องการลองตั้งค่าสิทธิ์ ให้กดปุ่มด้านล่าง")
                    .setPositiveButton("ลองเปิดหน้าสิทธิ์",(d,w)->openOverlayPermission(false))
                    .setNegativeButton("ใช้เมนูหลัก",null).show();
            }else openOverlayPermission(false);
            return;
        }
        startOverlay();
        if(openMapsAfter)new Handler(Looper.getMainLooper()).postDelayed(this::openMapsOnly,300);
    }
    private void openOverlayPermission(boolean openMapsAfter){
        try{
            startOverlayWhenAllowed=true;openMapsWhenAllowed=openMapsAfter;
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())),REQ_OVERLAY);
        }catch(Exception e){
            startOverlayWhenAllowed=false;
            new android.app.AlertDialog.Builder(this)
                .setTitle("ระบบไม่รองรับหน้าตั้งค่า Overlay")
                .setMessage("จอรถไม่เปิดหน้าขอสิทธิ์ Overlay ให้แอปนี้ได้\n"
                    +"ยังใช้งานรูปนำทาง NAS Photo Import และเมนูหลักได้ตามปกติ")
                .setPositiveButton("ตกลง",null).show();
        }
    }
    private void startOverlay(){ Intent i=new Intent(this,QuickOverlayService.class); if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.O) startForegroundService(i); else startService(i); }
    @Override protected void onResume(){ super.onResume(); if(startOverlayWhenAllowed && Settings.canDrawOverlays(this)){ startOverlayWhenAllowed=false; startOverlay(); if(openMapsWhenAllowed) new Handler(Looper.getMainLooper()).postDelayed(this::openMapsOnly, 300); } }
    private void toast(String s){ Toast.makeText(this,s,Toast.LENGTH_SHORT).show(); }
}
