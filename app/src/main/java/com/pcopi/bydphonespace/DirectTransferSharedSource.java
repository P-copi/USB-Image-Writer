package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** The direct mobile source is strictly read-only and confined to the primary shared storage. */
final class DirectTransferSharedSource {
    final File root;
    DirectTransferSharedSource(File shared)throws IOException{
        root=shared.getCanonicalFile();
        if(!root.isDirectory())throw new IOException("ไม่พบที่เก็บข้อมูลในเครื่อง");
    }
    File checked(File file,boolean allowRoot)throws IOException{
        if(file==null)throw new IOException("ไม่พบตำแหน่งไฟล์");
        File f=file.getAbsoluteFile();
        Path base=root.toPath(),path=f.toPath();
        if(!path.startsWith(base)||!f.getCanonicalFile().equals(f)||(!allowRoot&&f.equals(root)))
            throw new IOException("ตำแหน่งไม่ได้อยู่ในพื้นที่ไฟล์ที่อนุญาต");
        Path relative=base.relativize(path),walk=base;
        if(!f.equals(root)&&relative.getNameCount()>0&&"Android".equalsIgnoreCase(relative.getName(0).toString()))
            throw new IOException("ไม่เปิดข้อมูลเฉพาะแอปในโฟลเดอร์ Android");
        for(Path part:relative){
            walk=walk.resolve(part);
            if(Files.isSymbolicLink(walk))throw new IOException("ไม่รองรับลิงก์ไฟล์");
        }
        if(!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)&&!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("ไฟล์หรือโฟลเดอร์ไม่พร้อมใช้งาน");
        return f;
    }
    File directory(File folder)throws IOException{
        File f=checked(folder,true);
        if(!Files.isDirectory(f.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("ไม่ใช่โฟลเดอร์");
        return f;
    }
    File child(File parent,String name)throws IOException{
        DirectTransferProtocol.validateName(name);
        return checked(new File(directory(parent),name),false);
    }
    List<File> children(File folder,boolean strict)throws IOException{
        File dir=directory(folder);
        File[] files=dir.listFiles();
        if(files==null)throw new IOException("อ่านโฟลเดอร์ไม่ได้: "+dir.getName());
        List<File> result=new ArrayList<>();
        for(File f:files){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
            // Do not expose private app storage, even if the system lets us see its name.
            if(dir.equals(root)&&"Android".equalsIgnoreCase(f.getName()))continue;
            try{
                DirectTransferProtocol.validateName(f.getName());
                result.add(checked(f,false));
            }catch(IOException e){
                if(strict)throw new IOException("ไม่สามารถรวม "+f.getName()+" ในชุดส่ง: "+e.getMessage(),e);
                // Unselectable protected/link/special entries are not shown in the browser.
            }
            if(result.size()>DirectTransferProtocol.MAX_FILES)throw new IOException("จำนวนรายการในโฟลเดอร์เกินขีดจำกัด");
        }
        result.sort((a,b)->a.isDirectory()!=b.isDirectory()?(a.isDirectory()?-1:1):String.CASE_INSENSITIVE_ORDER.compare(a.getName(),b.getName()));
        return result;
    }
    File resolve(File scope,String relative)throws IOException{
        File node=directory(scope);
        if(relative.isEmpty()){
            if(node.equals(root))throw new IOException("กรุณาเลือกเฉพาะโฟลเดอร์หรือไฟล์ที่ต้องการ ไม่เลือกทั้งเครื่อง");
            return node;
        }
        DirectTransferProtocol.validatePath(relative);
        for(String part:relative.split("/"))node=child(node,part);
        return node;
    }
    InputStream open(File file)throws IOException{
        File f=checked(file,false);
        if(!Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("ไม่ใช่ไฟล์");
        // Source streams never open for writing. Reject final-path symlinks at open too.
        return Files.newInputStream(f.toPath(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
    }
}
