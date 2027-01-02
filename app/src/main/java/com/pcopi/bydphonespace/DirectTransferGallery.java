package com.pcopi.bydphonespace;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** A recyclable, asynchronous gallery. No source image is modified. */
final class DirectTransferGallery extends BaseAdapter implements AutoCloseable {
    interface Cover {DirectTransferStorage.Node resolve(DirectTransferStorage.Node folder);}
    interface Manage {void open(DirectTransferStorage.Node node);}
    interface Name {String label(DirectTransferStorage.Node node);}
    private final Cover customCover;
    private final Manage manage;
    private final Name labeler;
    private final Context context;
    private final DirectTransferStorage storage;
    private final List<DirectTransferStorage.Node> nodes;
    private final ExecutorService thumbnails;
    private final LruCache<String,Bitmap> cache;
    private final int tileHeight;
    private volatile boolean closed;

    DirectTransferGallery(Context c,DirectTransferStorage storage,List<DirectTransferStorage.Node> nodes,
                          ExecutorService executor,LruCache<String,Bitmap> cache,int height){
        this(c,storage,nodes,executor,cache,height,null,null,null);
    }
    DirectTransferGallery(Context c,DirectTransferStorage storage,List<DirectTransferStorage.Node> nodes,
                          ExecutorService executor,LruCache<String,Bitmap> cache,int height,Cover cover,Manage menu,Name names){
        this.context=c;this.storage=storage;this.nodes=nodes;thumbnails=executor;this.cache=cache;tileHeight=height;
        customCover=cover;manage=menu;labeler=names;
    }
    static int dp(Context c,int n){return (int)(n*c.getResources().getDisplayMetrics().density+.5f);}
    static GradientDrawable rounded(int color,float radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(radius);return d;
    }
    static LruCache<String,Bitmap> newCache(){
        // Bounded by bytes, not image count; reserve modest memory for older head units.
        long max=Runtime.getRuntime().maxMemory();
        int bytes=(int)Math.min(24L*1024*1024,Math.max(4L*1024*1024,max/10));
        return new LruCache<String,Bitmap>(bytes){
            @Override protected int sizeOf(String key,Bitmap value){return value.getAllocationByteCount();}
        };
    }
    @Override public int getCount(){return nodes.size();}
    @Override public Object getItem(int position){return nodes.get(position);}
    @Override public long getItemId(int position){return position;}
    private static final class Holder{
        ImageView image; TextView icon,name,details,menu;Future<?> future;String key;
    }
    private TextView text(int size,int color){
        TextView t=new TextView(context);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);return t;
    }
    @Override public View getView(int position,View convert,ViewGroup parent){
        Holder h;
        if(convert==null){
            LinearLayout tile=new LinearLayout(context);tile.setOrientation(LinearLayout.VERTICAL);
            tile.setPadding(dp(context,6),dp(context,6),dp(context,6),dp(context,7));
            tile.setBackground(rounded(0xff16283b,dp(context,12)));
            FrameLayout photo=new FrameLayout(context);photo.setBackground(rounded(0xff21394d,dp(context,8)));
            photo.setClipToOutline(true);
            ImageView image=new ImageView(context);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            photo.addView(image,new FrameLayout.LayoutParams(-1,-1));
            TextView icon=text(36,0xff9bcde9);icon.setGravity(Gravity.CENTER);icon.setTypeface(Typeface.DEFAULT_BOLD);
            photo.addView(icon,new FrameLayout.LayoutParams(-1,-1));
            TextView menu=text(24,0xffffffff);menu.setText("⋯");menu.setTypeface(Typeface.DEFAULT_BOLD);menu.setGravity(Gravity.CENTER);
            menu.setBackground(rounded(0xdd07101b,dp(context,10)));menu.setContentDescription("จัดการไฟล์หรือโฟลเดอร์");
            FrameLayout.LayoutParams menuParams=new FrameLayout.LayoutParams(dp(context,44),dp(context,44),Gravity.TOP|Gravity.RIGHT);
            menuParams.setMargins(0,dp(context,3),dp(context,3),0);
            menu.setFocusable(false);photo.addView(menu,menuParams);tile.addView(photo,new LinearLayout.LayoutParams(-1,dp(context,tileHeight)));
            TextView name=text(14,0xfff2f7fc);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);name.setPadding(dp(context,3),dp(context,5),dp(context,3),0);
            tile.addView(name,new LinearLayout.LayoutParams(-1,dp(context,46)));
            TextView details=text(12,0xffb5c8dc);details.setSingleLine(true);details.setPadding(dp(context,3),0,dp(context,3),0);
            tile.addView(details,new LinearLayout.LayoutParams(-1,dp(context,23)));
            h=new Holder();h.image=image;h.icon=icon;h.name=name;h.details=details;h.menu=menu;tile.setTag(h);convert=tile;
        }else h=(Holder)convert.getTag();
        if(h.future!=null)h.future.cancel(true);
        DirectTransferStorage.Node node=nodes.get(position);h.name.setText(labeler==null?node.name:labeler.label(node));
        h.menu.setVisibility(manage==null?View.GONE:View.VISIBLE);
        h.menu.setOnClickListener(manage==null?null:v->manage.open(node));
        h.image.setScaleType(node.dir?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
        h.details.setText(node.dir?"โฟลเดอร์":(node.isApk()?"APK  •  ":"")+(node.size<0?"ไม่ทราบขนาด":String.format(Locale.ROOT,"%.2f MB",node.size/1048576.0)));
        h.image.setImageDrawable(null);h.icon.setVisibility(View.VISIBLE);
        h.icon.setTextSize(36);h.icon.setGravity(Gravity.CENTER);h.icon.setPadding(0,0,0,0);
        String badge=DirectTransferImagePolicy.fileBadge(node.name,node.mime,node.dir,node.isImage());
        h.icon.setText(badge);
        if(!node.dir&&!node.isImage())h.icon.setTextSize(badge.length()>5?18:26);
        h.icon.setTextColor(DirectTransferImagePolicy.badgeColor(badge));
        final String key=key(node);
        h.key=key;
        if(node.dir&&!closed){
            final Holder target=h;
            try{
                h.future=thumbnails.submit(()->{
                    if(closed||Thread.currentThread().isInterrupted())return;
                    try{
                        int pictures=0,folders=0,files=0;DirectTransferStorage.Node cover=null;
                        for(DirectTransferStorage.Node child:storage.children(node)){
                            if(child.dir)folders++;
                            else if(child.isImage()){pictures++;if(cover==null)cover=child;}
                            else files++;
                        }
                        DirectTransferStorage.Node chosen=customCover==null?null:customCover.resolve(node);
                        if(chosen!=null)cover=chosen;
                        final boolean hasChosen=chosen!=null;
                        String details=folders+" โฟลเดอร์ • "+pictures+" รูป"+(files==0?"":" • "+files+" ไฟล์");
                        if(closed||Thread.currentThread().isInterrupted())return;
                        target.image.post(()->{if(!closed&&key.equals(target.key))target.details.setText(details);});
                        if(cover!=null){
                            String coverKey=key(cover);Bitmap bmp=cache.get(coverKey);
                            if(bmp==null){
                                bmp=decode(storage,cover,340);
                                if(closed||Thread.currentThread().isInterrupted()){bmp.recycle();return;}
                                cache.put(coverKey,bmp);
                            }
                            final Bitmap result=bmp;
                            target.image.post(()->{
                                if(closed||!key.equals(target.key))return;
                                target.image.setImageBitmap(result);
                                // Keep a folder marker visible so cover tiles don't look like photos.
                                target.icon.setText(hasChosen?"📁 ปก":"📁");target.icon.setTextSize(hasChosen?15:22);
                                target.icon.setGravity(Gravity.TOP|Gravity.LEFT);
                                target.icon.setPadding(dp(context,6),dp(context,3),0,0);
                            });
                        }
                    }catch(Exception|OutOfMemoryError ignored){}
                });
            }catch(RejectedExecutionException ignored){}
        }else if(node.isImage()&&!closed){
            Bitmap hit=cache.get(key);
            if(hit!=null){h.image.setImageBitmap(hit);h.icon.setVisibility(View.GONE);}
            else{
                final Holder target=h;
                try{
                    h.future=thumbnails.submit(()->{
                        if(closed||Thread.currentThread().isInterrupted())return;
                        Bitmap bmp=null;
                        try{bmp=decode(storage,node,340);}catch(Exception|OutOfMemoryError ignored){}
                        if(closed||Thread.currentThread().isInterrupted()){
                            if(bmp!=null)bmp.recycle();return;
                        }
                        if(bmp!=null)cache.put(key,bmp);
                        final Bitmap result=bmp;
                        target.image.post(()->{
                            if(closed||!key.equals(target.key))return;
                            if(result!=null){target.image.setImageBitmap(result);target.icon.setVisibility(View.GONE);}
                            else target.icon.setText("รูปภาพ");
                        });
                    });
                }catch(RejectedExecutionException ignored){}
            }
        }
        return convert;
    }
    static String key(DirectTransferStorage.Node n){
        return (n.file!=null?n.file.getAbsolutePath()+"|"+n.file.lastModified():String.valueOf(n.uri))+"|"+n.size;
    }
    @Override public void close(){closed=true;}
    static final class Detail {
        final Bitmap bitmap;
        final int originalWidth,originalHeight,sample;
        Detail(Bitmap bitmap,int w,int h,int sample){this.bitmap=bitmap;originalWidth=w;originalHeight=h;this.sample=sample;}
    }
    private static BitmapFactory.Options bounds(DirectTransferStorage storage,DirectTransferStorage.Node node)throws IOException{
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        try(InputStream in=storage.open(node)){BitmapFactory.decodeStream(in,null,o);}
        if(o.outWidth<=0||o.outHeight<=0)throw new IOException("ไม่สามารถอ่านรูปนี้ได้");
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
        return o;
    }
    private static int orientation(DirectTransferStorage storage,DirectTransferStorage.Node node){
        try(InputStream in=storage.open(node)){
            return new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
        }catch(Exception ignored){return ExifInterface.ORIENTATION_NORMAL;}
    }
    /** Small, sampled read-only thumbnails. */
    static Bitmap decode(DirectTransferStorage storage,DirectTransferStorage.Node node,int maxEdge)throws IOException{
        BitmapFactory.Options o=bounds(storage,node);
        return decodeSample(storage,node,DirectTransferFileOps.sampleSize(o.outWidth,o.outHeight,maxEdge),orientation(storage,node));
    }
    /** Prefer the full original pixel dimensions; fall back safely for huge images/head units with limited memory. */
    static Detail decodeDetail(DirectTransferStorage storage,DirectTransferStorage.Node node)throws IOException{
        BitmapFactory.Options o=bounds(storage,node);
        int w=o.outWidth,h=o.outHeight,orient=orientation(storage,node);
        Matrix m=orientationMatrix(orient);
        boolean swapped=orient>=ExifInterface.ORIENTATION_TRANSPOSE&&orient<=ExifInterface.ORIENTATION_ROTATE_270;
        Runtime vm=Runtime.getRuntime();
        long budget=DirectTransferImagePolicy.detailBudget(vm.maxMemory(),vm.totalMemory()-vm.freeMemory());
        int sample=DirectTransferImagePolicy.detailSample(w,h,budget,!m.isIdentity());
        while(true){
            try{
                Bitmap bitmap=decodeSample(storage,node,sample,orient);
                return new Detail(bitmap,swapped?h:w,swapped?w:h,sample);
            }catch(OutOfMemoryError e){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
                if(sample>=128)throw new IOException("หน่วยความจำไม่พอสำหรับรูปนี้",e);
                sample*=2;
            }
        }
    }
    private static Matrix orientationMatrix(int orientation){
        Matrix m=new Matrix();
        switch(orientation){
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:m.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_180:m.postRotate(180);break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:m.postScale(1,-1);break;
            case ExifInterface.ORIENTATION_TRANSPOSE:m.postRotate(90);m.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_90:m.postRotate(90);break;
            case ExifInterface.ORIENTATION_TRANSVERSE:m.postRotate(-90);m.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_270:m.postRotate(270);break;
            default:break;
        }
        return m;
    }
    private static Bitmap decodeSample(DirectTransferStorage storage,DirectTransferStorage.Node node,int sample,int orientation)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
        BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=sample;o.inPreferredConfig=Bitmap.Config.ARGB_8888;o.inScaled=false;
        Bitmap bmp;
        try(InputStream in=storage.open(node)){bmp=BitmapFactory.decodeStream(in,null,o);}
        if(bmp==null)throw new IOException("ไม่สามารถแสดงรูปนี้ได้");
        try{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
            Matrix m=orientationMatrix(orientation);
            if(!m.isIdentity()){
                Bitmap oriented=Bitmap.createBitmap(bmp,0,0,bmp.getWidth(),bmp.getHeight(),m,true);
                if(oriented!=bmp){bmp.recycle();bmp=oriented;}
            }
            bmp.setDensity(Bitmap.DENSITY_NONE);
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
            return bmp;
        }catch(IOException|RuntimeException|OutOfMemoryError e){bmp.recycle();throw e;}
    }
}
