package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.List;

/** Portable file checks used by Android storage targets and CI. */
final class DirectTransferFileOps {
    private DirectTransferFileOps(){}
    static void validateFlat(List<DirectTransferProtocol.Entry> entries)throws IOException{
        for(DirectTransferProtocol.Entry e:entries)if(e.directory||e.path.indexOf('/')>=0)
            throw new IOException("Downloads รองรับการส่งไฟล์เดี่ยว/หลายไฟล์โดยไม่รวมโฟลเดอร์ • เลือก BYD Transfer หรือ Flash Drive หากต้องการส่งทั้งโฟลเดอร์");
    }
    static int sampleSize(int width,int height,int maxEdge)throws IOException{
        if(width<=0||height<=0||maxEdge<=0)throw new IOException("ไม่สามารถอ่านขนาดรูปนี้ได้");
        int sample=1;
        while(Math.max((long)width/sample,(long)height/sample)>maxEdge&&sample<(1<<28))sample*=2;
        return sample;
    }
    static byte[] stage(InputStream in,File stage,long expectedSize)throws IOException{
        MessageDigest md=DirectTransferProtocol.digest();long count=0;byte[] buf=new byte[DirectTransferProtocol.CHUNK];
        try(FileOutputStream out=new FileOutputStream(stage)){
            int n;
            while((n=in.read(buf))!=-1){
                check();if(n<=0)continue;
                count+=n;
                if(count>DirectTransferProtocol.MAX_FILE||(expectedSize>=0&&count>expectedSize))
                    throw new IOException("ขนาดไฟล์ต้นฉบับเปลี่ยนหรือเกินขีดจำกัด");
                md.update(buf,0,n);out.write(buf,0,n);
            }
            if(expectedSize>=0&&count!=expectedSize)throw new IOException("ขนาดไฟล์ต้นฉบับเปลี่ยน");
            out.getFD().sync();
        }
        return md.digest();
    }
    static void copy(InputStream in,OutputStream out)throws IOException{
        byte[] buf=new byte[DirectTransferProtocol.CHUNK];int n;
        while((n=in.read(buf))!=-1){check();if(n>0)out.write(buf,0,n);}
        out.flush();
    }
    static void publishLocal(File parent,String name,File stage,byte[] hash)throws IOException{
        DirectTransferProtocol.validateName(name);
        if(!parent.isDirectory())throw new IOException("ปลายทางไม่พร้อม");
        File target=new File(parent,name);
        // No REPLACE_EXISTING. An existing file or link is never modified.
        if(Files.exists(target.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new IOException("มีไฟล์ชื่อนี้อยู่แล้ว");
        File tmp=File.createTempFile(".byd-part-",".tmp",parent);
        try{
            try(InputStream in=new FileInputStream(stage);FileOutputStream out=new FileOutputStream(tmp)){
                copy(in,out);out.getFD().sync();
            }
            try(InputStream in=new FileInputStream(tmp)){
                if(!MessageDigest.isEqual(hash,DirectTransferProtocol.hash(in)))throw new IOException("SHA-256 หลังเขียนไม่ตรง");
            }
            check();Files.move(tmp.toPath(),target.toPath());
        }finally{
            if(tmp.exists())tmp.delete();
        }
    }
    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
    }
}
