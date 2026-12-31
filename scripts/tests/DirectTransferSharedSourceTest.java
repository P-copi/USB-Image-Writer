package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static com.pcopi.bydphonespace.DirectTransferProtocol.*;

public final class DirectTransferSharedSourceTest {
    static int tests;
    interface Checked{void run()throws Exception;}
    static void ok(boolean v,String m){if(!v)throw new AssertionError(m);tests++;}
    static void reject(Checked r,String m)throws Exception{try{r.run();throw new AssertionError(m);}catch(IOException expected){tests++;}}
    static File write(File dir,String name,byte[] data)throws IOException{
        File f=new File(dir,name);Files.write(f.toPath(),data);return f;
    }
    static List<DirectTransferFolderPlan.Planned<File>> plan(DirectTransferSharedSource source,File scope,String... checked)throws IOException{
        for(String path:checked)source.resolve(scope,path);
        return DirectTransferFolderPlan.buildMixed(new DirectTransferFolderPlan.Tree<File>(){
            public String name(File f){return f.getName();}
            public String id(File f){return f.getPath();}
            public boolean directory(File f){return f.isDirectory();}
            public long size(File f){return f.length();}
            public String mime(File f){return directory(f)?"vnd.android.document/directory":"application/octet-stream";}
            public List<File> children(File f)throws IOException{return source.children(f,true);}
            public File child(File f,String name)throws IOException{return source.child(f,name);}
        },scope,Arrays.asList(checked));
    }
    static Set<String> names(List<File> list){
        Set<String> names=new HashSet<>();for(File f:list)names.add(f.getName());return names;
    }
    static Map<String,Entry> entries(List<DirectTransferFolderPlan.Planned<File>> items){
        Map<String,Entry> m=new LinkedHashMap<>();
        for(DirectTransferFolderPlan.Planned<File> it:items)m.put(it.entry.path,it.entry);
        return m;
    }
    public static void main(String[] args)throws Exception{
        File sandbox=Files.createTempDirectory("byd-shared-source-").toFile().getCanonicalFile();
        try{
            File root=new File(sandbox,"shared");ok(root.mkdir(),"create primary storage fixture");
            File download=new File(root,"Download");ok(download.mkdir(),"create Download");
            File dcim=new File(root,"DCIM");ok(dcim.mkdir(),"create DCIM");
            File android=new File(root,"Android");ok(android.mkdir(),"protected Android");
            File secret=write(android,"private.txt",new byte[]{91});
            String a="ตู้ชาร์จสถานีเลขที่ 250171",b="ตู้ชาร์จหมายเลข 250172",c="ตู้ชาร์จหมายเลข 4023";
            File A=new File(download,a),B=new File(download,b),C=new File(download,c);
            ok(A.mkdir()&&B.mkdir()&&C.mkdir(),"three siblings");
            File head=new File(A,"หัวชาร์จ 1"),empty=new File(A,"หัวชาร์จ 2");ok(head.mkdir()&&empty.mkdir(),"nested and empty");
            byte[] one={1,2,3,4},two={5,6,7};
            File photo=write(head,"QR.jpg",one);File photo2=write(B,"QR.jpg",two);
            File apk=write(download,"BYD Phone.apk",new byte[]{9,8,7});
            File pdf=write(download,"คู่มือ.pdf",new byte[]{6,5,4});
            File unrelated=write(C,"ไม่เลือก.jpg",new byte[]{11});
            File outside=write(sandbox,"outside.txt",new byte[]{12});
            DirectTransferSharedSource source=new DirectTransferSharedSource(root);
            Set<String> top=names(source.children(root,false));
            ok(top.contains("Download")&&top.contains("DCIM")&&!top.contains("Android"),"protected Android directory excluded");
            Set<String> downloadNames=names(source.children(download,false));
            ok(downloadNames.contains(a)&&downloadNames.contains(b)&&downloadNames.contains(c)&&downloadNames.contains(apk.getName())&&downloadNames.contains(pdf.getName()),"folders and files on same direct Download page");
            ok(source.children(download,false).get(0).isDirectory(),"folders first");
            ok(source.resolve(download,a).equals(A),"one-click path");
            ok(source.resolve(download,pdf.getName()).equals(pdf),"file path");
            ok(source.resolve(download,a+"/หัวชาร์จ 1/QR.jpg").equals(photo),"nested source path");
            reject(()->source.resolve(root,""),"do not select whole phone");
            reject(()->source.resolve(root,"Android"),"do not include Android");
            reject(()->source.open(secret),"cannot open app storage");
            reject(()->source.open(outside),"cannot read outside shared storage");
            reject(()->source.resolve(download,"../DCIM"),"traversal rejected");
            reject(()->source.resolve(download,"missing"),"missing item rejected");
            reject(()->source.resolve(download,pdf.getName()+"/child"),"file not a folder");
            List<DirectTransferFolderPlan.Planned<File>> chosen=plan(source,download,a,b,pdf.getName(),apk.getName());
            Map<String,Entry> entries=entries(chosen);
            ok(entries.get(a).directory&&entries.get(b).directory,"both checked folders preserve names");
            ok(entries.get(a+"/หัวชาร์จ 1/QR.jpg").size==one.length&&entries.get(b+"/QR.jpg").size==two.length,"nested and equal basenames distinct");
            ok(entries.get(a+"/หัวชาร์จ 2").directory,"empty folder remains");
            ok(!entries.get(pdf.getName()).directory&&!entries.get(apk.getName()).directory,"mixed file and folder selection");
            ok(!entries.containsKey(c)&&!entries.containsKey("Download")&&!entries.containsKey("QR.jpg"),"not selected, no wrapper or flattening");
            Map<String,Entry> nested=entries(plan(source,download,a+"/หัวชาร์จ 1/QR.jpg",b));
            ok(nested.get(a).directory&&nested.get(a+"/หัวชาร์จ 1").directory&&nested.containsKey(a+"/หัวชาร์จ 1/QR.jpg")&&!nested.containsKey(a+"/หัวชาร์จ 2"),"individual nested file retains ancestors only");
            Map<String,Entry> whole=entries(plan(source,download,""));
            ok(whole.get("Download").directory&&whole.containsKey("Download/"+c+"/ไม่เลือก.jpg"),"explicit whole Download retains name");
            // Transfer exactly the selected bytes through the existing wire protocol.
            File receiver=new File(sandbox,"receiver");ok(receiver.mkdir(),"receiver fixture");
            File cache=new File(sandbox,"stage.part");
            for(DirectTransferFolderPlan.Planned<File> it:chosen){
                Entry entry=it.entry;File target=new File(receiver,entry.path);
                if(entry.directory){Files.createDirectories(target.toPath());continue;}
                Files.createDirectories(target.getParentFile().toPath());
                ByteArrayOutputStream wire=new ByteArrayOutputStream();
                byte[] sent;
                try(InputStream in=source.open(it.node)){
                    sent=sendFile(in,new DataOutputStream(wire),entry.size,n->{});
                }
                byte[] received;
                try(OutputStream out=new FileOutputStream(cache)){
                    received=receiveFile(new DataInputStream(new ByteArrayInputStream(wire.toByteArray())),out,entry.size,n->{});
                }
                ok(Arrays.equals(sent,received),"verified SHA for direct source");
                DirectTransferFileOps.publishLocal(target.getParentFile(),target.getName(),cache,received);
                ok(Arrays.equals(Files.readAllBytes(target.toPath()),Files.readAllBytes(it.node.toPath())),"exact receiver path and bytes");
            }
            ok(new File(receiver,a+"/หัวชาร์จ 2").isDirectory()&&!new File(receiver,c).exists(),"empty kept, unchecked excluded");
            ok(Arrays.equals(one,Files.readAllBytes(photo.toPath()))&&Arrays.equals(two,Files.readAllBytes(photo2.toPath()))&&unrelated.exists()&&secret.exists(),"originals unchanged");
            Path link=new File(download,"link-out").toPath();Files.createSymbolicLink(link,outside.toPath());
            ok(!names(source.children(download,false)).contains("link-out"),"source browser hides links");
            reject(()->source.open(link.toFile()),"no symlink escape");
            Path nestedLink=new File(B,"link").toPath();Files.createSymbolicLink(nestedLink,outside.toPath());
            reject(()->plan(source,download,b),"unsafe descendant fails entire chosen folder rather than silently omitting it");
            ok(entries(plan(source,download,a)).containsKey(a+"/หัวชาร์จ 1/QR.jpg"),"unselected link does not block good sibling");
            ok(Arrays.equals(Files.readAllBytes(outside.toPath()),new byte[]{12}),"outside source unchanged");
        }finally{
            try(java.util.stream.Stream<Path> paths=Files.walk(sandbox.toPath())){
                paths.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(IOException e){throw new UncheckedIOException(e);}});
            }
        }
        System.out.println("PASS "+tests+" direct Download browsing, mixed selection, read-only scope and nested byte transfer checks");
    }
}
