package com.pcopi.bydphonespace;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.MediaStore;
import android.os.Build;
import android.os.Environment;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import static android.provider.DocumentsContract.Document.*;

final class DirectTransferStorage {
    static final String DIR = MIME_TYPE_DIR;
    private final ContentResolver resolver;
    DirectTransferStorage(Context c){resolver=c.getContentResolver();}
    static final class Item {
        final DirectTransferProtocol.Entry entry; final Uri uri; final File sharedFile;
        Item(DirectTransferProtocol.Entry e,Uri u){entry=e;uri=u;sharedFile=null;}
        Item(DirectTransferProtocol.Entry e,File file){entry=e;uri=Uri.fromFile(file);sharedFile=file;}
    }
    static final class Node {
        final File file; final Uri uri; final String name,mime; final long size; final boolean dir;
        // Non-null only for the app-owned, public Downloads virtual root.
        final String downloadsPath;
        Node(File f,Uri u,String n,String m,long s,boolean d){this(f,u,n,m,s,d,null);}
        Node(File f,Uri u,String n,String m,long s,boolean d,String downloads){file=f;uri=u;name=n;mime=m;size=s;dir=d;downloadsPath=downloads;}
        boolean isImage(){return !dir&&((mime!=null&&mime.startsWith("image/"))||DirectTransferImagePolicy.imageExtension(name)||mimeFor(name).startsWith("image/"));}
        boolean isApk(){return !dir&&name.toLowerCase(Locale.ROOT).endsWith(".apk");}

    }
    static String mimeFor(String name) {
        if(name==null)return "application/octet-stream";
        if(name.toLowerCase(Locale.ROOT).endsWith(".apk"))return "application/vnd.android.package-archive";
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
    Node downloadsRoot()throws IOException{
        if(Build.VERSION.SDK_INT<29)throw new IOException("Downloads โดยตรงต้องใช้ Android 10 ขึ้นไป • ใช้ตัวเลือกโฟลเดอร์แทน");
        return new Node(null,null,"Downloads / BYD Transfer",DIR,0,true,Environment.DIRECTORY_DOWNLOADS+"/BYD Transfer/");
    }
    private Uri downloadsCollection(){
        return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }
    private List<Node> downloadChildren(Node parent)throws IOException{
        if(Build.VERSION.SDK_INT<29)throw new IOException("ระบบไม่รองรับ Downloads");
        List<Node> result=new ArrayList<>();
        String[] projection={MediaStore.MediaColumns._ID,MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.MIME_TYPE,MediaStore.MediaColumns.SIZE};
        try(Cursor c=resolver.query(downloadsCollection(),projection,
                MediaStore.MediaColumns.RELATIVE_PATH+"=? AND "+MediaStore.MediaColumns.IS_PENDING+"=0",
                new String[]{parent.downloadsPath},null)){
            if(c==null)throw new IOException("ไม่สามารถอ่าน Downloads ได้");
            while(c.moveToNext()){
                if(result.size()>=DirectTransferProtocol.MAX_FILES)throw new IOException("จำนวนรายการเกินขีดจำกัด");
                String name=c.getString(1),mime=c.getString(2);
                if(name!=null)result.add(new Node(null,ContentUris.withAppendedId(downloadsCollection(),c.getLong(0)),name,
                    mime==null?mimeFor(name):mime,c.isNull(3)?-1:c.getLong(3),false));
            }
        }
        return result;
    }
    // Downloads is a flat MediaStore destination, not a raw filesystem tree.
    void validateDestination(Node root,List<DirectTransferProtocol.Entry> entries)throws IOException{
        if(root.downloadsPath!=null)DirectTransferFileOps.validateFlat(entries);
    }
    List<Node> children(Node parent)throws IOException {
        if(!parent.dir)throw new IOException("Not a folder");
        List<Node> result=new ArrayList<>();
        if(parent.downloadsPath!=null){
            result.addAll(downloadChildren(parent));
        }else if(parent.file!=null){
            File[] entries=parent.file.listFiles();
            if(entries==null)throw new IOException("อ่านโฟลเดอร์ไม่สำเร็จ");
            for(File f:entries){
                if(!f.getCanonicalFile().equals(f.getAbsoluteFile()))continue; // no links
                if(f.getName().startsWith(".byd-part-")&&f.getName().endsWith(".tmp"))continue; // never show unfinished transfer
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
                    if(name==null)throw new IOException("พบไฟล์หรือโฟลเดอร์ที่ Android ไม่รายงานชื่อ");
                    result.add(new Node(null,DocumentsContract.buildDocumentUriUsingTree(parent.uri,c.getString(0)),name,
                        mime==null?mimeFor(name):mime,dir?0:c.isNull(3)?-1:c.getLong(3),dir));
                }
            }
        }
        Collections.sort(result,(a,b)->a.dir!=b.dir?(a.dir?-1:1):String.CASE_INSENSITIVE_ORDER.compare(a.name,b.name));
        return result;
    }
    /** Build one batch from checked folders under the exact Android SAF grant. */
    List<Item> folders(Uri root,Collection<String> paths)throws IOException{
        Node start=treeRoot(root);
        DirectTransferFolderPlan.Tree<Node> tree=new DirectTransferFolderPlan.Tree<Node>(){
            public String name(Node n){return n.name;}
            public boolean directory(Node n){return n.dir;}
            public String id(Node n){return n.uri==null?null:n.uri.getAuthority()+":"+DocumentsContract.getDocumentId(n.uri);}
            public long size(Node n){return n.size;}
            public String mime(Node n){return n.mime;}
            public List<Node> children(Node n)throws IOException{return DirectTransferStorage.this.children(n);}
        };
        List<Item> result=new ArrayList<>();
        for(DirectTransferFolderPlan.Planned<Node> item:DirectTransferFolderPlan.build(tree,start,paths))
            result.add(new Item(item.entry,item.node.uri));
        return result;
    }
    List<Item> folder(Uri root)throws IOException{return folders(root,Collections.singletonList(""));}
    static boolean sharedAccess(){return Build.VERSION.SDK_INT>=30&&Environment.isExternalStorageManager();}
    DirectTransferSharedSource sharedSource()throws IOException{
        if(!sharedAccess())throw new IOException("กรุณาอนุญาตการเข้าถึงไฟล์จากหน้าตั้งค่า Android");
        return new DirectTransferSharedSource(Environment.getExternalStorageDirectory());
    }
    Node sharedNode(File file)throws IOException{
        return sharedNode(sharedSource(),file);
    }
    private Node sharedNode(DirectTransferSharedSource source,File file)throws IOException{
        File f=source.checked(file,true);boolean dir=f.isDirectory();
        return new Node(f,Uri.fromFile(f),f.getName(),dir?DIR:mimeFor(f.getName()),dir?0:f.length(),dir);
    }
    List<Node> sharedChildren(File folder)throws IOException{
        DirectTransferSharedSource source=sharedSource();List<Node> list=new ArrayList<>();
        for(File file:source.children(folder,false))list.add(sharedNode(source,file));
        return list;
    }
    List<Item> sharedItems(File folder,Collection<String> paths,Map<String,Boolean> kinds)throws IOException{
        DirectTransferSharedSource source=sharedSource();
        File scope=source.directory(folder);
        for(String path:paths){
            File actual=source.resolve(scope,path);
            if(!Objects.equals(kinds.get(path),actual.isDirectory()))
                throw new IOException("รายการที่เลือกมีการเปลี่ยนชนิด: "+path);
        }
        DirectTransferFolderPlan.Tree<File> tree=new DirectTransferFolderPlan.Tree<File>(){
            public String name(File f){return f.getName();}
            public boolean directory(File f){return f.isDirectory();}
            public String id(File f){return f.getAbsolutePath();}
            public long size(File f){return f.length();}
            public String mime(File f){return directory(f)?DIR:mimeFor(f.getName());}
            public List<File> children(File f)throws IOException{
                if(!sharedAccess())throw new IOException("สิทธิ์อ่านไฟล์ถูกยกเลิก");
                return source.children(f,true);
            }
            public File child(File f,String name)throws IOException{return source.child(f,name);}
        };
        List<Item> result=new ArrayList<>();
        for(DirectTransferFolderPlan.Planned<File> item:DirectTransferFolderPlan.buildMixed(tree,scope,paths)){
            // Validate again when materializing the manifest.
            source.checked(item.node,false);
            result.add(new Item(item.entry,item.node));
        }
        return result;
    }
    InputStream open(Item item)throws IOException{
        if(item.sharedFile!=null)return sharedSource().open(item.sharedFile);
        return open(item.uri);
    }
    InputStream open(Uri uri)throws IOException {
        InputStream in=resolver.openInputStream(uri);
        if(in==null)throw new IOException("เปิดอ่านไฟล์ไม่ได้");
        return in;
    }
    InputStream open(Node node)throws IOException{
        if(node.file==null)return open(node.uri);
        // file:// Nodes are read-only shared source selections. Revalidate access and path on every read.
        if(node.uri!=null&&"file".equals(node.uri.getScheme()))return sharedSource().open(node.file);
        if(!node.file.getCanonicalFile().equals(node.file.getAbsoluteFile()))throw new IOException("ไม่เปิดไฟล์ลิงก์");
        return new FileInputStream(node.file);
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
        if(parent.downloadsPath!=null)throw new IOException("Downloads ไม่รองรับโฟลเดอร์ย่อยในโหมดนี้");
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
        if(t.name.toLowerCase(Locale.ROOT).endsWith(".apk"))mime="application/vnd.android.package-archive";
        if(t.parent.downloadsPath!=null){
            publishDownloads(t,stage,mime,hash);return;
        }
        if(t.parent.file!=null){
            DirectTransferFileOps.publishLocal(t.parent.file,t.name,stage,hash);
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
    private void assertDownloadName(Uri uri,String name,String path)throws IOException{
        try(Cursor c=resolver.query(uri,new String[]{MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.RELATIVE_PATH},null,null,null)){
            if(c==null||!c.moveToFirst()||!name.equals(c.getString(0))||!path.equals(c.getString(1)))
                throw new IOException("Downloads เปลี่ยนชื่อหรือปลายทาง • ไม่เขียนทับไฟล์เดิม");
        }
    }
    private void publishDownloads(Target t,File stage,String mime,byte[] hash)throws IOException{
        if(Build.VERSION.SDK_INT<29)throw new IOException("ระบบไม่รองรับ Downloads");
        ContentValues values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,t.name);
        values.put(MediaStore.MediaColumns.MIME_TYPE,mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,t.parent.downloadsPath);
        values.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri item=resolver.insert(downloadsCollection(),values);
        if(item==null)throw new IOException("สร้างไฟล์ใน Downloads ไม่สำเร็จ");
        boolean completed=false;
        try{
            assertDownloadName(item,t.name,t.parent.downloadsPath);
            try(InputStream in=new FileInputStream(stage);OutputStream out=resolver.openOutputStream(item,"w")){
                if(out==null)throw new IOException("เปิด Downloads เพื่อเขียนไม่ได้");
                copy(in,out);
            }
            try(InputStream in=open(item)){
                if(!MessageDigest.isEqual(hash,DirectTransferProtocol.hash(in)))throw new IOException("SHA-256 หลังเขียน Downloads ไม่ตรง");
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
            ContentValues done=new ContentValues();done.put(MediaStore.MediaColumns.IS_PENDING,0);
            if(resolver.update(item,done,null,null)!=1)throw new IOException("เผยแพร่ไฟล์ใน Downloads ไม่สำเร็จ");
            assertDownloadName(item,t.name,t.parent.downloadsPath);
            completed=true;
        }finally{
            // Only delete the new MediaStore row created by THIS operation, never an existing file.
            if(!completed)try{resolver.delete(item,null,null);}catch(Exception ignored){}
        }
    }
    /** Copy an already received file to a user-selected root without changing the source. */
    boolean copyVerified(Node source,Node targetRoot,File cache)throws IOException{
        if(source==null||source.dir)throw new IOException("กรุณาเลือกไฟล์");
        DirectTransferProtocol.validateName(source.name);
        Target t=target(targetRoot,source.name);
        if(t==null)return false;
        if(source.size>=0&&cache.getUsableSpace()<source.size)throw new IOException("พื้นที่พักไฟล์ไม่เพียงพอ");
        File stage=File.createTempFile("byd-copy-",".part",cache);
        try{
            byte[] hash;
            try(InputStream in=open(source)){hash=DirectTransferFileOps.stage(in,stage,source.size);}
            publish(t,stage,source.mime,hash);
            return true;
        }finally{stage.delete();}
    }
    static void copy(InputStream in,OutputStream out)throws IOException{
        DirectTransferFileOps.copy(in,out);
    }
}
