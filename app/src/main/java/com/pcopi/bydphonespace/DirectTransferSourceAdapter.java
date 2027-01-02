package com.pcopi.bydphonespace;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/** Checkbox selection stays separate from opening a photo; thumbnails use bounded read-only jobs. */
final class DirectTransferSourceAdapter extends BaseAdapter implements AutoCloseable {
    interface Actions {
        String path(DirectTransferStorage.Node node)throws Exception;
        boolean checked(String path);
        boolean covered(String path);
        boolean partial(String path);
        boolean busy();
        void set(String path,boolean value,DirectTransferStorage.Node node);
        void open(DirectTransferStorage.Node node);
        String size(long bytes);
    }
    private final Context context;
    private final DirectTransferStorage storage;
    private final List<DirectTransferStorage.Node> nodes;
    private final ExecutorService executor;
    private final LruCache<String,Bitmap> cache;
    private final Actions actions;
    private final Set<Future<?>> tasks=Collections.synchronizedSet(new HashSet<>());
    private volatile boolean closed;
    private static final int TEXT=0xfff2f7fc, MUTED=0xffb5c8dc, CYAN=0xff4dc4ff;
    private static final class Holder {
        CheckBox check;
        FrameLayout iconBox;
        ImageView photo;
        TextView badge,name,info,action;
        String key;
        Future<?> work;
    }
    DirectTransferSourceAdapter(Context c,DirectTransferStorage storage,List<DirectTransferStorage.Node> nodes,
                                ExecutorService executor,LruCache<String,Bitmap> cache,Actions actions){
        context=c;this.storage=storage;this.nodes=nodes;this.executor=executor;this.cache=cache;this.actions=actions;
    }
    private int dp(int v){return DirectTransferGallery.dp(context,v);}
    private TextView text(int sp,int color){
        TextView v=new TextView(context);v.setTextSize(sp);v.setTextColor(color);return v;
    }
    @Override public int getCount(){return nodes.size();}
    @Override public Object getItem(int pos){return nodes.get(pos);}
    @Override public long getItemId(int pos){return pos;}
    @Override public View getView(int pos,View convert,ViewGroup parent){
        Holder h;
        if(convert==null||!(convert.getTag() instanceof Holder)){
            LinearLayout row=new LinearLayout(context);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4),dp(6),dp(8),dp(6));row.setMinimumHeight(dp(91));
            row.setBackgroundColor(0xff16273a);
            h=new Holder();
            h.check=new CheckBox(context);h.check.setButtonTintList(ColorStateList.valueOf(CYAN));
            h.check.setMinimumWidth(dp(45));h.check.setMinWidth(dp(45));h.check.setGravity(Gravity.CENTER);
            row.addView(h.check,new LinearLayout.LayoutParams(dp(45),dp(64)));
            h.iconBox=new FrameLayout(context);h.iconBox.setBackground(DirectTransferGallery.rounded(0xff21394d,dp(8)));
            h.iconBox.setClipToOutline(true);
            h.photo=new ImageView(context);h.photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            h.iconBox.addView(h.photo,new FrameLayout.LayoutParams(-1,-1));
            h.badge=text(17,0xff9bcde9);h.badge.setGravity(Gravity.CENTER);h.badge.setTypeface(Typeface.DEFAULT_BOLD);
            h.iconBox.addView(h.badge,new FrameLayout.LayoutParams(-1,-1));
            LinearLayout.LayoutParams imageParams=new LinearLayout.LayoutParams(dp(86),dp(76));
            imageParams.setMargins(0,0,dp(9),0);row.addView(h.iconBox,imageParams);
            LinearLayout words=new LinearLayout(context);words.setOrientation(LinearLayout.VERTICAL);
            h.name=text(15,TEXT);h.name.setMaxLines(2);h.name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            h.info=text(12,MUTED);h.info.setMaxLines(2);h.info.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(h.name);words.addView(h.info);row.addView(words,new LinearLayout.LayoutParams(0,-2,1));
            h.action=text(15,CYAN);h.action.setGravity(Gravity.CENTER);h.action.setTypeface(Typeface.DEFAULT_BOLD);
            h.action.setPadding(dp(5),0,0,0);row.addView(h.action,new LinearLayout.LayoutParams(dp(47),dp(64)));
            row.setTag(h);convert=row;
        }else h=(Holder)convert.getTag();
        final Holder target=h;
        DirectTransferStorage.Node node=nodes.get(pos);
        String path;
        try{path=actions.path(node);}catch(Exception e){path=null;}
        final String chosenPath=path;
        boolean image=node.isImage();
        String key=DirectTransferGallery.key(node);
        h.check.setOnCheckedChangeListener(null);h.check.setChecked(path!=null&&actions.checked(path));
        h.check.setEnabled(path!=null&&!actions.busy()&&!actions.covered(path));
        h.check.setContentDescription("เลือก "+node.name);
        h.name.setText(node.name);
        h.info.setText((node.dir?"โฟลเดอร์":actions.size(node.size))+(path==null?" • ชื่อไม่รองรับ":actions.covered(path)?" • รวมแล้ว":actions.partial(path)?" • เลือกบางรายการ":""));
        h.check.setOnCheckedChangeListener((v,value)->{
            if(chosenPath!=null&&!actions.busy()&&!actions.covered(chosenPath))actions.set(chosenPath,value,node);
        });
        h.action.setVisibility(node.dir||image?View.VISIBLE:View.INVISIBLE);
        h.action.setText(node.dir?"เปิด ›":"ดู ›");
        h.iconBox.setContentDescription(node.dir?"เปิด "+node.name:image?"ขยายรูป "+node.name:node.name);
        View.OnClickListener open=node.dir||image?v->{if(!actions.busy())actions.open(node);}:null;
        h.iconBox.setOnClickListener(open);h.action.setOnClickListener(open);
        h.name.setOnClickListener(open);
        // Rebinding for a checkbox does not restart the same thumbnail.
        if(key.equals(h.key))return convert;
        if(h.work!=null){h.work.cancel(true);tasks.remove(h.work);h.work=null;}
        h.key=key;h.photo.setImageDrawable(null);h.badge.setVisibility(View.VISIBLE);
        String badge=DirectTransferImagePolicy.fileBadge(node.name,node.mime,node.dir,image);
        h.badge.setText(badge);h.badge.setTextSize(node.dir?31:badge.length()>5?12:17);
        h.badge.setTextColor(DirectTransferImagePolicy.badgeColor(badge));
        if(image&&!closed){
            Bitmap hit=cache.get(key);
            if(hit!=null){h.photo.setImageBitmap(hit);h.badge.setVisibility(View.GONE);}
            else try{
                tasks.removeIf(Future::isDone);
                h.work=executor.submit(()->{
                    if(closed||Thread.currentThread().isInterrupted())return;
                    Bitmap bitmap=null;
                    try{bitmap=DirectTransferGallery.decode(storage,node,340);}catch(Exception|OutOfMemoryError ignored){}
                    if(closed||Thread.currentThread().isInterrupted()){if(bitmap!=null)bitmap.recycle();return;}
                    if(bitmap!=null)cache.put(key,bitmap);
                    final Bitmap result=bitmap;
                    target.photo.post(()->{
                        if(!closed&&key.equals(target.key)&&result!=null){
                            target.photo.setImageBitmap(result);target.badge.setVisibility(View.GONE);
                        }
                    });
                });
                tasks.add(h.work);
            }catch(RejectedExecutionException ignored){h.key=null;} // retry on next visible bind
        }
        return convert;
    }
    @Override public void close(){
        closed=true;
        synchronized(tasks){for(Future<?> f:tasks)f.cancel(true);tasks.clear();}
    }
}
