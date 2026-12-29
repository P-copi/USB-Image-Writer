package com.pcopi.bydphonespace;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import static android.provider.DocumentsContract.Document.*;

final class DirectTransferStorage {
    static final String DIR = MIME_TYPE_DIR;
    private final ContentResolver resolver;
    DirectTransferStorage(Context c){resolver=c.getContentResolver();}
    static final class Item {
        final DirectTransferProtocol.Entry entry; final Uri uri;
        Item(DirectTransferProtocol.Entry e,Uri u){entry=e;uri=u;}
    }
    static final class Node {
        final File file; final Uri uri; final String name,mime; final long size; final boolean dir;
        Node(File f,Uri u,String n,String m,long s,boolean d){file=f;uri=u;name=n;mime=m;size=s;dir=d;}
    }
    static String mimeFor(String name) {
        int dot=name.lastIndexOf('.');
        String type=dot<0?null:MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot+1).toLowerCase(Locale.ROOT));
        return type==null?"application/octet-stream":type;
    }
    Item source(Uri uri) throws IOException {
        String name=null;long size=-1;
        try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(c!=null&&c.moveToFirst()){
                int i=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),j=c.getColumnIndex(OpenableColumns.SIZE);
                if(i>=0&&!c.isNull(i))name=c.getString(i);
                if(j>=0&&!c.isNull(j))size=c.getLong(j);
            }
        }
        DirectTransferProtocol.validateName(name);
        String mime=resolver.getType(uri); if(mime==null)mime=mimeFor(name);
        return new Item(new DirectTransferProtocol.Entry(name,false,size,mime),uri);
    }
    Node treeRoot(Uri tree)throws IOException {
        Uri doc=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        return queryDoc(doc);
    }
    private Node queryDoc(Uri doc)throws IOException {
        try(Cursor c=resolver.query(doc,new String[]{COLUMN_DISPLAY_NAME,COLUMN_MIME_TYPE,COLUMN_SIZE},null,null,null)){
            if(c==null||!c.moveToFirst())throw new IOException("ไม่สามารถเปิดโฟลเดอร์หรือไฟล์ได้");
            String name=c.getString(0),mime=c.getString(1); boolean dir=DIR.equals(mime);
            if(name==null)throw new IOException("ไม่พบชื่อไฟล์");
            return new Node(null,doc,name,mime==null?mimeFor(name):mime,dir?0:c.isNull(2)?-1:c.getLong(2),dir);
        }
    }
    Node localRoot(File root)throws IOException {
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("สร้างโฟลเดอร์ไม่สำเร็จ");
        return new Node(root.getCanonicalFile(),null,root.getName(),DIR,0,true);
    }
    List<Node> children(Node parent)throws IOException {
        if(!parent.dir)throw new IOException("Not a folder");
        List<Node> result=new ArrayList<>();
        if(parent.file!=null){
            File[] entries=parent.file.listFiles();
            if(entries==null)throw new IOException("อ่านโฟลเดอร์ไม่สำเร็จ");
            for(File f:entries){
                if(!f.getCanonicalFile().equals(f.getAbsoluteFile()))continue; // no links
                result.add(new Node(f,null,f.getName(),f.isDirectory()?DIR:mimeFor(f.getName()),f.isDirectory()?0:f.length(),f.isDirectory()));
            }
        }else{
            String id=DocumentsContract.getDocumentId(parent.uri);
            Uri uri=DocumentsContract.buildChildDocumentsUriUsingTree(parent.uri,id);
            try(Cursor c=resolver.query(uri,new String[]{COLUMN_DOCUMENT_ID,COLUMN_DISPLAY_NAME,COLUMN_MIME_TYPE,COLUMN_SIZE},null,null,null)){
                if(c==null)throw new IOException("อ่านรายการโฟลเดอร์ไม่สำเร็จ");
                while(c.moveToNext()){
                    if(result.size()>=DirectTransferProtocol.MAX_FILES)throw new IOException("จำนวนรายการเกินขีดจำกัด");
                    String name=c.getString(1),mime=c.getString(2);boolean dir=DIR.equals(mime);
                    result.add(new Node(null,DocumentsContract.buildDocumentUriUsingTree(parent.uri,c.getString(0)),name,
                        mime==null?mimeFor(name):mime,dir?0:c.isNull(3)?-1:c.getLong(3),dir));
                }
            }
        }
        Collections.sort(result,(a,b)->a.dir!=b.dir?(a.dir?-1:1):String.CASE_INSENSITIVE_ORDER.compare(a.name,b.name));
        return result;
    }
    List<Item> folder(Uri root)throws IOException{
        Node start=treeRoot(root);
        if(!start.dir)throw new IOException("กรุณาเลือกโฟลเดอร์");
        List<Item> result=new ArrayList<>();
        walk(start,"",new HashSet<>(),result);
        return result;
    }
    private void walk(Node node,String parent,Set<String> seen,List<Item> result)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
        DirectTransferProtocol.validateName(node.name);
        String path=parent.isEmpty()?node.name:parent+"/"+node.name;
        if(result.size()>=DirectTransferProtocol.MAX_FILES)throw new IOException("จำนวนรายการเกินขีดจำกัด");
        result.add(new Item(new DirectTransferProtocol.Entry(path,node.dir,node.size,node.mime),node.uri));
        if(node.dir){
            if(!seen.add(node.uri.toString()))throw new IOException("พบโฟลเดอร์วนซ้ำ");
            for(Node child:children(node))walk(child,path,seen,result);
        }
    }
    InputStream open(Uri uri)throws IOException {
        InputStream in=resolver.openInputStream(uri);
        if(in==null)throw new IOException("เปิดอ่านไฟล์ไม่ได้");
        return in;
    }
    InputStream open(Node node)throws IOException{
        return node.file==null?open(node.uri):new FileInputStream(node.file);
    }
    private Node find(Node folder,String name)throws IOException{
        Node match=null;
        for(Node n:children(folder))if(name.equals(n.name)){
            if(match!=null)throw new IOException("ชื่อไฟล์ซ้ำในโฟลเดอร์ปลายทาง: "+name);
            match=n;
        }
        return match;
    }
    private Node folder(Node parent,String name)throws IOException{
        Node existing=find(parent,name);
        if(existing!=null){
            if(!existing.dir)throw new IOException("ชื่อโฟลเดอร์ชนกับไฟล์: "+name);
            return existing;
        }
        if(parent.file!=null){
            File newDir=new File(parent.file,name);
            if(!newDir.mkdir())throw new IOException("สร้างโฟลเดอร์ไม่ได้: "+name);
            return new Node(newDir,null,name,DIR,0,true);
        }
        return createDoc(parent,name,DIR);
    }
    private Node createDoc(Node parent,String name,String mime)throws IOException{
        Uri newUri=DocumentsContract.createDocument(resolver,parent.uri,mime,name);
        if(newUri==null)throw new IOException("สร้างรายการไม่ได้: "+name);
        try {
            Node n=queryDoc(newUri);
            if(!name.equals(n.name))throw new IOException("ระบบเปลี่ยนชื่อรายการ: "+name);
            return n;
        }catch(IOException|RuntimeException ex){
            try{DocumentsContract.deleteDocument(resolver,newUri);}catch(Exception ignored){}
            throw ex;
        }
    }
    private Node parent(Node root,String path,boolean full)throws IOException{
        DirectTransferProtocol.validatePath(path);
        String[] parts=path.split("/");
        Node p=root;
        for(int i=0;i<parts.length-(full?0:1);i++)p=folder(p,parts[i]);
        return p;
    }
    void ensureDirectory(Node root,String path)throws IOException{parent(root,path,true);}
    static final class Target {
        final Node parent; final String name;
        Target(Node p,String n){parent=p;name=n;}
    }
    Target target(Node root,String path)throws IOException{
        Node p=parent(root,path,false);
        String name=path.substring(path.lastIndexOf('/')+1);
        return find(p,name)==null?new Target(p,name):null; // existing file/folder stays unchanged
    }
    void publish(Target t,File stage,String mime,byte[] hash)throws IOException{
        if(find(t.parent,t.name)!=null)throw new IOException("มีไฟล์ชื่อนี้อยู่แล้ว");
        if(t.parent.file!=null){
            File tmp=File.createTempFile(".byd-part-",".tmp",t.parent.file);
            try{
                try(InputStream in=new FileInputStream(stage); FileOutputStream out=new FileOutputStream(tmp)){
                    copy(in,out);out.getFD().sync();
                }
                try(InputStream in=new FileInputStream(tmp)){
                    if(!MessageDigest.isEqual(hash,DirectTransferProtocol.hash(in)))throw new IOException("SHA-256 หลังเขียนไม่ตรง");
                }
                // Files.move without REPLACE_EXISTING must not overwrite a destination.
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
                Files.move(tmp.toPath(),new File(t.parent.file,t.name).toPath());
            }finally{if(tmp.exists())tmp.delete();}
        }else {
            Node made=createDoc(t.parent,t.name,mime);
            boolean ok=false;
            try{
                try(InputStream in=new FileInputStream(stage);OutputStream out=resolver.openOutputStream(made.uri,"w")){
                    if(out==null)throw new IOException("เปิดเขียนไฟล์ไม่ได้");
                    copy(in,out);
                }
                try(InputStream in=open(made)){
                    if(!MessageDigest.isEqual(hash,DirectTransferProtocol.hash(in)))throw new IOException("SHA-256 หลังเขียนไม่ตรง");
                }
                ok=true;
            }finally{
                if(!ok)try{DocumentsContract.deleteDocument(resolver,made.uri);}catch(Exception ignored){}
            }
        }
    }
    static void copy(InputStream in,OutputStream out)throws IOException{
        byte[] buf=new byte[DirectTransferProtocol.CHUNK]; int n;
        while((n=in.read(buf))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");if(n>0)out.write(buf,0,n);}
        out.flush();
    }
}
