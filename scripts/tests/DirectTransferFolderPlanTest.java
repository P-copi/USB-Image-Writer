package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static com.pcopi.bydphonespace.DirectTransferProtocol.*;

public final class DirectTransferFolderPlanTest {
    static int tests,ids;
    static final String A="ปตท. สุพรรณบุรี", B="ปตท. หัวหิน";
    static final String HEAD="หัวชาร์จ 1";
    static final class N {
        final String name,id; final byte[] bytes; final List<N> kids=new ArrayList<>();
        N(String n,byte[] b,N... children){name=n;id="doc-"+(++ids);bytes=b;kids.addAll(Arrays.asList(children));}
    }
    static N dir(String n,N... children){return new N(n,null,children);}
    static N file(String n,int seed){byte[] b=new byte[71+seed];new Random(seed).nextBytes(b);return new N(n,b);}
    static final DirectTransferFolderPlan.Tree<N> tree=new DirectTransferFolderPlan.Tree<N>(){
        public String name(N n){return n.name;}
        public boolean directory(N n){return n.bytes==null;}
        public String id(N n){return n.id;}
        public long size(N n){return n.bytes==null?0:n.bytes.length;}
        public String mime(N n){return directory(n)?"vnd.android.document/directory":"application/octet-stream";}
        public List<N> children(N n){return n.kids;}
    };
    interface Checked{void run()throws Exception;}
    static void ok(boolean v,String message){if(!v)throw new AssertionError(message);tests++;}
    static void reject(Checked x,String m)throws Exception{try{x.run();throw new AssertionError(m);}catch(IOException expected){tests++;}}
    static List<DirectTransferFolderPlan.Planned<N>> plan(N root,String... selected)throws IOException{
        return DirectTransferFolderPlan.build(tree,root,Arrays.asList(selected));
    }
    static Set<String> paths(List<DirectTransferFolderPlan.Planned<N>> items){
        Set<String> result=new LinkedHashSet<>();
        for(DirectTransferFolderPlan.Planned<N> p:items)result.add(p.entry.path);
        return result;
    }
    public static void main(String[] args)throws Exception{
        N image=file("ภาพ QR.jpg",1),other=file("ภาพ QR.jpg",2),apk=file("tool.apk",3),nested=file("ภาพ 2.jpg",4);
        N station1=dir(A,dir(HEAD,image,dir("รายละเอียด",nested)),dir("หัวชาร์จ 2"),dir("หัวชาร์จ 3"));
        N station2=dir(B,dir(HEAD,other),apk);
        N root=dir("DormCamera",station1,station2,file("ไม่เลือก.jpg",5));
        DirectTransferFolderPlan.Selection sel=new DirectTransferFolderPlan.Selection();
        sel.set(A+"/"+HEAD,true);sel.set(B+"/"+HEAD,true);
        ok(sel.size()==2&&sel.partial(A)&&sel.partial(""),"two nested checks remain selected");
        sel.set(A,true);
        ok(sel.size()==2&&sel.explicit(A)&&sel.covered(A+"/"+HEAD),"parent supersedes child");
        sel.set(A+"/"+HEAD,false);
        ok(sel.checked(A+"/"+HEAD),"covered child not excluded accidentally");
        sel.set(A,false);
        ok(!sel.checked(A+"/"+HEAD)&&sel.explicit(B+"/"+HEAD),"uncheck only requested tree");
        sel.set("",true);
        ok(sel.size()==1&&sel.explicit("")&&sel.checked(B)&&sel.checked(A),"root covers all");
        sel.set("",false);
        ok(sel.size()==0,"clear root");
        sel.set("A",true);sel.set("AB",true);
        ok(sel.size()==2&&!sel.covered("AB")&&sel.covered("A/x"),"prefix boundary");
        sel.clear();ok(sel.size()==0,"clear");
        reject(()->sel.set("../unsafe",true),"unsafe path");
        reject(()->plan(root),"empty selection");
        List<DirectTransferFolderPlan.Planned<N>> selected=plan(root,A,B);
        Set<String> result=paths(selected);
        ok(result.contains(A)&&result.contains(B)&&!result.contains("DormCamera"),"selected folder names included at receiver root");
        ok(result.contains(A+"/"+HEAD+"/ภาพ QR.jpg"),"image in station folder");
        ok(result.contains(B+"/"+HEAD+"/ภาพ QR.jpg"),"same basename in different folder preserved");
        ok(result.contains(A+"/"+HEAD+"/รายละเอียด/ภาพ 2.jpg"),"nested folder preserved");
        ok(result.contains(A+"/หัวชาร์จ 2")&&result.contains(A+"/หัวชาร์จ 3"),"empty folders preserved");
        ok(!result.contains("ไม่เลือก.jpg"),"unselected loose file excluded");
        ok(result.contains(B+"/tool.apk"),"APK inside checked folder");
        List<DirectTransferFolderPlan.Planned<N>> deeper=plan(root,A+"/"+HEAD,B+"/"+HEAD);
        Set<String> sub=paths(deeper);
        ok(sub.contains(A)&&sub.contains(B)&&sub.contains(A+"/"+HEAD)&&sub.contains(B+"/"+HEAD),"explicit intermediate directories");
        ok(!sub.contains(A+"/หัวชาร์จ 2")&&!sub.contains(B+"/tool.apk"),"unselected siblings not sent");
        ok(sub.contains(A+"/"+HEAD+"/รายละเอียด/ภาพ 2.jpg"),"selected nested folder recursion");
        List<DirectTransferFolderPlan.Planned<N>> duplicate=plan(root,A+"/"+HEAD,A,A+"/"+HEAD);
        ok(paths(duplicate).equals(paths(plan(root,A))),"parent child selection no duplicates");
        Set<String> all=paths(plan(root,""));
        ok(all.contains("DormCamera")&&all.contains("DormCamera/"+A+"/"+HEAD+"/ภาพ QR.jpg"),"whole granted folder keeps own name");
        ok(all.contains("DormCamera/ไม่เลือก.jpg"),"whole folder includes loose files");
        reject(()->plan(root,"Missing"),"missing folder is not silently skipped");
        reject(()->plan(root,A+"/หัวชาร์จ 2/nope"),"missing nested");
        reject(()->plan(root,"ไม่เลือก.jpg"),"cannot select file as folder");
        reject(()->plan(dir("Root",dir("dup"),dir("dup")),"dup"),"duplicate folder name");
        reject(()->plan(dir("Root",dir("dup",file("same.jpg",1),file("same.jpg",2))),"dup"),"duplicate file names");
        N cycle=dir("cycle");cycle.kids.add(cycle);
        reject(()->plan(dir("root",cycle),"cycle"),"cycle denied");
        reject(()->plan(dir("root",dir("valid",file("../escape",1))),"valid"),"unsafe descendant");
        // Serialize the exact generated manifest, then run actual protocol file streaming and verified
        // local publication against a blank destination. No flattened file is permitted.
        List<Entry> manifest=new ArrayList<>();
        for(DirectTransferFolderPlan.Planned<N> item:selected)manifest.add(item.entry);
        ByteArrayOutputStream encoded=new ByteArrayOutputStream();writeManifest(new DataOutputStream(encoded),manifest);
        List<Entry> decoded=readManifest(new DataInputStream(new ByteArrayInputStream(encoded.toByteArray())));
        ok(decoded.size()==manifest.size(),"manifest count roundtrip");
        Path destination=Files.createTempDirectory("byd-folder-plan-");
        try{
            File cache=Files.createTempFile("byd-folder-plan-stage-",".part").toFile();
            try{
                for(int i=0;i<decoded.size();i++){
                    Entry e=decoded.get(i);N original=selected.get(i).node;
                    ok(e.path.equals(manifest.get(i).path)&&e.directory==manifest.get(i).directory,"wire path/dir unchanged");
                    Path target=destination.resolve(e.path);
                    if(e.directory)Files.createDirectories(target);
                    else{
                        Files.createDirectories(target.getParent());
                        ByteArrayOutputStream wire=new ByteArrayOutputStream();
                        byte[] sent=sendFile(new ByteArrayInputStream(original.bytes),new DataOutputStream(wire),e.size,n->{});
                        byte[] received;
                        try(FileOutputStream out=new FileOutputStream(cache)){
                            received=receiveFile(new DataInputStream(new ByteArrayInputStream(wire.toByteArray())),out,e.size,n->{});
                        }
                        ok(Arrays.equals(sent,received),"end-to-end SHA");
                        DirectTransferFileOps.publishLocal(target.getParent().toFile(),target.getFileName().toString(),cache,received);
                        ok(Arrays.equals(Files.readAllBytes(target),original.bytes),"file at exact nested path");
                    }
                }
                ok(Files.isDirectory(destination.resolve(A+"/หัวชาร์จ 2"))&&Files.isDirectory(destination.resolve(A+"/หัวชาร์จ 3")),"empty charging folders exist at receiver");
                ok(!Files.exists(destination.resolve("ภาพ QR.jpg"))&&!Files.exists(destination.resolve("tool.apk")),"no flattening");
                ok(Arrays.equals(Files.readAllBytes(destination.resolve(A+"/"+HEAD+"/ภาพ QR.jpg")),image.bytes),"station A exact");
                ok(Arrays.equals(Files.readAllBytes(destination.resolve(B+"/"+HEAD+"/ภาพ QR.jpg")),other.bytes),"station B exact");
            }finally{cache.delete();}
        }finally{
            try(java.util.stream.Stream<Path> stream=Files.walk(destination)){
                stream.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(IOException e){throw new UncheckedIOException(e);}});
            }
        }
        System.out.println("PASS "+tests+" multi-folder selection, exact recursive manifests, empty folders and verified nested file transfer checks");
    }
}
