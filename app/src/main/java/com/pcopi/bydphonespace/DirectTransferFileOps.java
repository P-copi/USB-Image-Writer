package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;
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
    static String relativeItem(File root,File source)throws IOException{
        String relative=root.getAbsoluteFile().toPath().relativize(managed(root,source,false).toPath()).toString().replace(File.separatorChar,'/');
        DirectTransferProtocol.validatePath(relative);return relative;
    }
    static File renameLocal(File root,File source,String name)throws IOException{
        DirectTransferProtocol.validateName(name);
        if(name.trim().isEmpty()||isTemporary(name))throw new IOException("ชื่อใหม่ไม่ถูกต้อง");
        File src=managed(root,source,false);
        if(!Files.isRegularFile(src.toPath(),LinkOption.NOFOLLOW_LINKS)&&!Files.isDirectory(src.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("ไม่ใช่ไฟล์หรือโฟลเดอร์ปกติ");
        if(src.getName().equals(name))return src;
        File dst=new File(managedFolder(root,src.getParentFile()),name);
        if(Files.exists(dst.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("มีชื่อนี้อยู่แล้ว • ไม่เขียนทับ");
        if(!dst.getCanonicalFile().equals(dst.getAbsoluteFile()))throw new IOException("ชื่อใหม่ไม่ปลอดภัย");
        String relative=root.getAbsoluteFile().toPath().relativize(dst.toPath()).toString().replace(File.separatorChar,'/');
        DirectTransferProtocol.validatePath(relative);
        check();Files.move(src.toPath(),dst.toPath());return dst;
    }
    private static final int MAX_DELETE_ITEMS=50000;
    static final class DeleteEntry{
        final File file;final boolean directory;final long size;final FileTime modified;final Object key;
        DeleteEntry(File f,BasicFileAttributes a){
            file=f;directory=a.isDirectory();size=directory?0:a.size();modified=a.lastModifiedTime();key=a.fileKey();
        }
        boolean same(DeleteEntry other){
            return file.equals(other.file)&&directory==other.directory&&size==other.size&&modified.equals(other.modified)
                &&Objects.equals(key,other.key);
        }
    }
    static final class DeletePlan{
        final File root,folder;final List<DeleteEntry> entries;
        final int files,folders;final long bytes;
        private DeletePlan(File root,File folder,List<DeleteEntry> entries){
            this.root=root;this.folder=folder;this.entries=Collections.unmodifiableList(new ArrayList<>(entries));
            int f=0,d=0;long b=0;
            for(DeleteEntry e:entries){if(e.directory)d++;else{f++;b=b>Long.MAX_VALUE-e.size?Long.MAX_VALUE:b+e.size;}}
            files=f;folders=d;bytes=b;
        }
    }
    private static DeleteEntry deleteEntry(File root,File f)throws IOException{
        File src=managed(root,f,false);
        BasicFileAttributes a=Files.readAttributes(src.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!a.isDirectory()&&!a.isRegularFile())throw new IOException("พบรายการที่ไม่ใช่ไฟล์หรือโฟลเดอร์ปกติ");
        return new DeleteEntry(src,a);
    }
    private static void scanDelete(File root,File current,List<DeleteEntry> output,int depth)throws IOException{
        check();
        if(depth>64||output.size()>=MAX_DELETE_ITEMS)throw new IOException("โฟลเดอร์มีรายการมากหรือซ้อนลึกเกินขีดจำกัดการลบแบบยืนยัน");
        DeleteEntry e=deleteEntry(root,current);
        // Never follow links. Reject a tree containing unsupported entries before changing anything.
        output.add(e);
        if(e.directory){
            File[] children=e.file.listFiles();
            if(children==null)throw new IOException("ไม่สามารถตรวจสอบโฟลเดอร์: "+e.file.getName());
            Arrays.sort(children,Comparator.comparing(File::getName));
            for(File child:children)scanDelete(root,child,output,depth+1);
        }
    }
    static DeletePlan prepareDeleteTree(File root,File folder)throws IOException{
        File base=managedFolder(root,root),target=managed(root,folder,false);
        if(!target.isDirectory())throw new IOException("เลือกโฟลเดอร์เท่านั้น");
        List<DeleteEntry> entries=new ArrayList<>();scanDelete(base,target,entries,0);
        return new DeletePlan(base,target,entries);
    }
    static final class DeleteFailure extends IOException{
        final int deleted;
        DeleteFailure(int deleted,Exception cause){super("ลบแล้ว "+deleted+" รายการ • หยุด: "+cause.getMessage(),cause);this.deleted=deleted;}
    }
    /** Recheck the confirmed tree, then delete children before parents. Never delete the storage root. */
    static int executeDeleteTree(DeletePlan confirmed)throws IOException{
        if(confirmed==null)throw new IOException("ยังไม่ได้ตรวจสอบรายการลบ");
        DeletePlan fresh=prepareDeleteTree(confirmed.root,confirmed.folder);
        if(fresh.entries.size()!=confirmed.entries.size())throw new IOException("รายการในโฟลเดอร์เปลี่ยนไป • กรุณาตรวจสอบและยืนยันใหม่");
        for(int i=0;i<fresh.entries.size();i++)if(!fresh.entries.get(i).same(confirmed.entries.get(i)))
            throw new IOException("รายการในโฟลเดอร์เปลี่ยนไป • กรุณาตรวจสอบและยืนยันใหม่");
        int deleted=0;
        try{
            for(int i=fresh.entries.size()-1;i>=0;i--){
                check();
                DeleteEntry original=fresh.entries.get(i),now=deleteEntry(fresh.root,original.file);
                // Directory modified times naturally change as children are deleted.
                if(original.directory!=now.directory||!Objects.equals(original.key,now.key)||(!original.directory&&!original.same(now)))
                    throw new IOException("รายการเปลี่ยนระหว่างลบ: "+original.file.getName());
                Files.delete(now.file.toPath());deleted++;
            }
            return deleted;
        }catch(IOException|RuntimeException ex){throw new DeleteFailure(deleted,ex);}
    }
    private static void check()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
    }
}
