package com.pcopi.bydphonespace;

import java.io.IOException;
import java.util.Locale;

/** Deterministic, portable policy for read-only previews and high-detail display. */
final class DirectTransferImagePolicy {
    private DirectTransferImagePolicy(){}
    static final long MIB=1024L*1024L;
    static final int MAX_EDGE=8192;
    static long detailBudget(long heap,long used){
        // Reserve room for the Activity, other bitmaps, and decode overhead.
        long remaining=Math.max(0,heap-Math.max(0,used));
        return Math.max(0,Math.min(128*MIB,Math.min(heap/2,remaining/5*3)));
    }
    static int detailSample(int w,int h,long budget,boolean transform)throws IOException{
        if(w<=0||h<=0||budget<=0)throw new IOException("หน่วยความจำหรือขนาดรูปไม่เพียงพอ");
        long pixelBytes=transform?8:4;
        for(int sample=1;sample<=1<<30;sample*=2){
            long dw=((long)w+sample-1)/sample,dh=((long)h+sample-1)/sample;
            if(dw<=MAX_EDGE&&dh<=MAX_EDGE&&dw*dh<=budget/pixelBytes)return sample;
            if(sample==1<<30)break;
        }
        throw new IOException("รูปใหญ่เกินขีดจำกัด");
    }
    static String extension(String name){
        if(name==null)return "";
        int dot=name.lastIndexOf('.');
        return dot>=0&&dot<name.length()-1?name.substring(dot+1).toLowerCase(Locale.ROOT):"";
    }
    static boolean imageExtension(String name){
        switch(extension(name)){
            case "jpg":case "jpeg":case "png":case "webp":case "gif":case "bmp":case "heic":case "heif":case "avif":case "tif":case "tiff":case "dng":return true;
            default:return false;
        }
    }
    static String fileBadge(String name,String mime,boolean dir,boolean image){
        if(dir)return "📁";
        if(image)return "รูป";
        String ext=extension(name),type=mime==null?"":mime.toLowerCase(Locale.ROOT);
        switch(ext){
            case "apk":return "APK";
            case "pdf":return "PDF";
            case "doc":case "docx":case "odt":case "rtf":return "DOC";
            case "xls":case "xlsx":case "ods":case "csv":return "XLS";
            case "ppt":case "pptx":case "odp":return "PPT";
            case "zip":case "rar":case "7z":case "tar":case "gz":return "ZIP";
            case "txt":case "md":case "log":return "TXT";
            case "mp4":case "mov":case "mkv":case "avi":case "webm":case "3gp":return "▶ VIDEO";
            case "mp3":case "wav":case "m4a":case "ogg":case "aac":case "flac":return "♪ AUDIO";
        }
        if(type.startsWith("video/"))return "▶ VIDEO";
        if(type.startsWith("audio/"))return "♪ AUDIO";
        if(type.equals("application/pdf"))return "PDF";
        if(type.equals("application/vnd.android.package-archive"))return "APK";
        if(type.startsWith("text/"))return "TXT";
        return ext.matches("[a-z0-9]{1,6}")?ext.toUpperCase(Locale.ROOT):"FILE";
    }
    static int badgeColor(String badge){
        switch(badge){
            case "PDF":return 0xffff8e8e;
            case "DOC":return 0xff8cbfff;
            case "XLS":case "APK":return 0xff77e6a4;
            case "PPT":case "ZIP":return 0xffffc274;
            case "▶ VIDEO":case "♪ AUDIO":return 0xffbcadff;
            default:return 0xff9bcde9;
        }
    }
}
