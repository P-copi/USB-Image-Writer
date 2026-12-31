package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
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
    /** Only operate on real, existing entries within the private BYD Transfer tree. */
    static File managed(File root,File item,boolean allowRoot)throws IOException{
        File base=root.getAbsoluteFile(),candidate=item.getAbsoluteFile();
        if(!base.isDirectory()||!base.getCanonicalFile().equals(base)
            ||!candidate.getCanonicalFile().equals(candidate)
            ||!candidate.toPath().startsWith(base.toPath())
            ||(!allowRoot&&candidate.equals(base))
            ||!Files.exists(candidate.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("รายการไม่ได้อยู่ในพื้นที่แอป หรือไม่พร้อมใช้งาน");
        Path relative=base.toPath().relativize(candidate.toPath()),walk=base.toPath();
        for(Path part:relative){
            walk=walk.resolve(part);
            if(Files.isSymbolicLink(walk)||isTemporary(part.toString()))
                throw new IOException("ไม่รองรับลิงก์หรือไฟล์ชั่วคราว");
        }
        return candidate;
    }
    private static boolean isTemporary(String name){
        return name.startsWith(".byd-part-")&&name.endsWith(".tmp");
    }
    static File managedFolder(File root,File folder)throws IOException{
        File f=managed(root,folder,true);
        if(!f.isDirectory())throw new IOException("ไม่ใช่โฟลเดอร์");
        return f;
    }
    static File resolveFolder(File root,String path)throws IOException{
        if(path==null||path.isEmpty())return managedFolder(root,root);
        DirectTransferProtocol.validatePath(path);
        return managedFolder(root,new File(root,path));
    }
    static String relativeFolder(File root,File folder)throws IOException{
        return root.getAbsoluteFile().toPath().relativize(managedFolder(root,folder).toPath()).toString().replace(File.separatorChar,'/');
    }
    static File createFolder(File root,File parent,String name)throws IOException{
        DirectTransferProtocol.validateName(name);
        if(name.trim().isEmpty()||isTemporary(name))throw new IOException("ชื่อโฟลเดอร์ไม่ถูกต้อง");
        File directory=new File(managedFolder(root,parent),name);
        if(Files.exists(directory.toPath(),LinkOption.NOFOLLOW_LINKS)||!directory.mkdir())
            throw new IOException("สร้างโฟลเดอร์ไม่ได้ หรือมีชื่อนี้อยู่แล้ว: "+name);
        return directory;
    }
    /** Create a new station and numbered charging-point folders. Never merge or overwrite. */
    static File createStation(File root,File parent,String station,int count)throws IOException{
        if(count<1||count>20)throw new IOException("เลือกจำนวนหัวชาร์จ 1–20");
        File created=createFolder(root,parent,station);
        List<File> children=new ArrayList<>();
        try{
            for(int i=1;i<=count;i++)children.add(createFolder(root,created,"หัวชาร์จ "+i));
            return created;
        }catch(IOException|RuntimeException ex){
            // Roll back ONLY folders newly created by this call and only if empty.
            Collections.reverse(children);
            for(File child:children)child.delete();
            created.delete();
            throw ex;
        }
    }
    static void moveLocal(File root,File source,File destination)throws IOException{
        File src=managed(root,source,false),dir=managedFolder(root,destination);
        if(!Files.isRegularFile(src.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("เลือกไฟล์เท่านั้น");
        File dst=new File(dir,src.getName());
        if(Files.exists(dst.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("มีไฟล์ชื่อนี้อยู่แล้ว • ไม่เขียนทับ");
        check();
        // Both paths are under the same app-owned root; no copying/deleting unrelated files.
        Files.move(src.toPath(),dst.toPath());
    }
    /** Delete a confirmed single file or EMPTY folder. No recursive deletion. */
    static void deleteLocal(File root,File source)throws IOException{
        File src=managed(root,source,false);
        if(Files.isDirectory(src.toPath(),LinkOption.NOFOLLOW_LINKS)){
            File[] entries=src.listFiles();
            if(entries==null||entries.length!=0)throw new IOException("ลบได้เฉพาะโฟลเดอร์ว่าง");
        }else if(!Files.isRegularFile(src.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("ไม่ใช่ไฟล์ปกติ");
        Files.delete(src.toPath());
    }
    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
    }
}
