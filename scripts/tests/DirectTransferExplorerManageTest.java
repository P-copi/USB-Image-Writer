package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;

public final class DirectTransferExplorerManageTest {
    static int tests;
    interface Checked{void run()throws Exception;}
    static void ok(boolean v,String m){if(!v)throw new AssertionError(m);tests++;}
    static void reject(Checked c,String m)throws Exception{try{c.run();throw new AssertionError(m);}catch(IOException expected){tests++;}}
    static File mkdir(File parent,String name)throws IOException{
        File dir=new File(parent,name);if(!dir.mkdir())throw new IOException("fixture mkdir");return dir;
    }
    static File file(File parent,String name,byte[] bytes)throws IOException{
        File f=new File(parent,name);Files.write(f.toPath(),bytes);return f;
    }
    static String relative(File root,File f)throws IOException{return DirectTransferFileOps.relativeItem(root,f);}
    public static void main(String[] args)throws Exception{
        File sandbox=Files.createTempDirectory("byd-explorer-manage").toFile().getCanonicalFile();
        try{
            File root=mkdir(sandbox,"BYD Transfer");
            File A=mkdir(root,"ปตท. สุพรรณบุรี"),B=mkdir(root,"ปตท. หัวหิน");
            File head=mkdir(A,"หัวชาร์จ 1"),empty=mkdir(A,"หัวชาร์จ 2"),details=mkdir(head,"รายละเอียด");
            byte[] data={11,12,13,14},other={21,22};
            File photo=file(head,"QR.jpg",data),nested=file(details,"ตู้.jpg",other),apk=file(head,"test.apk",new byte[]{22,33});
            File unaffected=file(B,"QR.jpg",new byte[]{77}),outside=file(sandbox,"ต้นฉบับ.jpg",new byte[]{88});
            DirectTransferCoverIndex covers=new DirectTransferCoverIndex();
            String a=relative(root,A),h=relative(root,head),b=relative(root,B),p=relative(root,photo),n=relative(root,nested),q=relative(root,unaffected);
            ok(covers.set(a,n)&&covers.set(h,p)&&covers.set(b,q),"cover can use descendant and direct image");
            ok(covers.get(a).equals(n)&&covers.get(h).equals(p),"chosen cover lookup");
            reject(()->covers.set(h,q),"unrelated cover denied");
            reject(()->covers.set(h,h),"folder not own cover");
            reject(()->covers.set(h,"../outside.jpg"),"unsafe relative path denied");
            reject(()->covers.set("","file.jpg"),"root cover denied");
            Map<String,Object> saved=new HashMap<>(covers.snapshot());saved.put("invalid","../outside");
            DirectTransferCoverIndex reopened=new DirectTransferCoverIndex(saved);
            ok(reopened.snapshot().equals(covers.snapshot()),"metadata restore and invalid value filtered");
            ok(DirectTransferCoverIndex.within(a,h)&&!DirectTransferCoverIndex.within(a,a+"2/x"),"prefix boundaries");
            ok(DirectTransferCoverIndex.rebase(h,a,"สถานีใหม่").equals("สถานีใหม่/หัวชาร์จ 1"),"remembered receive destination rebased");
            File renamedPhoto=DirectTransferFileOps.renameLocal(root,photo,"QR ใหม่.jpg");
            String renamedPath=relative(root,renamedPhoto);
            ok(!photo.exists()&&Arrays.equals(Files.readAllBytes(renamedPhoto.toPath()),data),"file rename exact bytes");
            ok(covers.remap(p,renamedPath)&&covers.get(h).equals(renamedPath),"cover follows renamed image");
            File duplicate=file(head,"ซ้ำ.jpg",new byte[]{55});
            reject(()->DirectTransferFileOps.renameLocal(root,renamedPhoto,"ซ้ำ.jpg"),"collision denied");
            ok(renamedPhoto.exists()&&Files.readAllBytes(duplicate.toPath())[0]==55,"collision files preserved");
            reject(()->DirectTransferFileOps.renameLocal(root,renamedPhoto,"../escape"),"traversal denied");
            reject(()->DirectTransferFileOps.renameLocal(root,renamedPhoto,".byd-part-test.tmp"),"reserved temp name denied");
            reject(()->DirectTransferFileOps.renameLocal(root,root,"other"),"root rename denied");
            reject(()->DirectTransferFileOps.renameLocal(root,outside,"other"),"outside rename denied");
            File renamedHead=DirectTransferFileOps.renameLocal(root,head,"หัวชาร์จ A");
            String newHead=relative(root,renamedHead);
            ok(!head.exists()&&new File(renamedHead,"QR ใหม่.jpg").exists()&&new File(renamedHead,"รายละเอียด/ตู้.jpg").exists(),"folder rename preserves subtree");
            covers.remap(h,newHead);
            ok(covers.get(newHead).equals(newHead+"/QR ใหม่.jpg")&&covers.get(a).equals(newHead+"/รายละเอียด/ตู้.jpg"),"parent and child cover references follow rename");
            ok(covers.get(h)==null,"old folder cover removed");
            File renamedStation=DirectTransferFileOps.renameLocal(root,A,"ปตท. สุพรรณบุรี ใหม่");
            String newA=relative(root,renamedStation);
            covers.remap(a,newA);
            String newHeadPath=newA+"/หัวชาร์จ A";
            File movedHead=new File(renamedStation,"หัวชาร์จ A"),movedPhoto=new File(movedHead,"QR ใหม่.jpg");
            ok(!A.exists()&&movedPhoto.exists()&&new File(renamedStation,"หัวชาร์จ 2").isDirectory(),"station rename preserves even empty folder");
            ok(covers.get(newHeadPath).equals(newHeadPath+"/QR ใหม่.jpg")&&covers.get(newA).equals(newHeadPath+"/รายละเอียด/ตู้.jpg"),"cover index follows station rename");
            ok(covers.get(b).equals(q),"unaffected station cover preserved");
            DirectTransferFileOps.moveLocal(root,movedPhoto,B);
            String movedPath=relative(root,new File(B,movedPhoto.getName()));
            covers.remap(newHeadPath+"/QR ใหม่.jpg",movedPath);
            ok(covers.get(newHeadPath)==null&&covers.get(newA)!=null&&covers.get(b).equals(q),"moving chosen image out resets only invalid cover");
            ok(Arrays.equals(Files.readAllBytes(new File(B,movedPhoto.getName()).toPath()),data),"moved image exact");
            File liveNested=new File(movedHead,"รายละเอียด/ตู้.jpg");
            ok(covers.set(newHeadPath,relative(root,liveNested)),"new cover in child");
            DirectTransferFileOps.DeletePlan preview=DirectTransferFileOps.prepareDeleteTree(root,renamedStation);
            ok(preview.files==3&&preview.folders==4&&preview.bytes==5,"preview counts nested files folders bytes");
            ok(new File(movedHead,"test.apk").exists()&&liveNested.exists(),"preview never deletes");
            File added=file(movedHead,"ใหม่.jpg",new byte[]{99});
            reject(()->DirectTransferFileOps.executeDeleteTree(preview),"changed item count requires new confirmation");
            ok(added.exists()&&liveNested.exists()&&renamedStation.exists(),"stale confirmation no deletion");
            DirectTransferFileOps.DeletePlan sameCount=DirectTransferFileOps.prepareDeleteTree(root,renamedStation);
            Files.setLastModifiedTime(liveNested.toPath(),FileTime.fromMillis(liveNested.lastModified()+5000));
            reject(()->DirectTransferFileOps.executeDeleteTree(sameCount),"changed file metadata requires new confirmation");
            ok(liveNested.exists(),"changed file not deleted");
            reject(()->DirectTransferFileOps.prepareDeleteTree(root,root),"root delete denied");
            reject(()->DirectTransferFileOps.prepareDeleteTree(root,sandbox),"outside delete denied");
            Path link=new File(movedHead,"outside-link").toPath();Files.createSymbolicLink(link,outside.toPath());
            reject(()->DirectTransferFileOps.prepareDeleteTree(root,renamedStation),"tree containing symlink denied before deletion");
            ok(outside.exists()&&liveNested.exists(),"no link target affected");
            Files.delete(link);
            DirectTransferFileOps.DeletePlan finalPlan=DirectTransferFileOps.prepareDeleteTree(root,renamedStation);
            int deleted=DirectTransferFileOps.executeDeleteTree(finalPlan);
            ok(deleted==finalPlan.files+finalPlan.folders&&!renamedStation.exists(),"delete non-empty tree including subfolders and APK");
            ok(unaffected.exists()&&outside.exists()&&Files.readAllBytes(outside.toPath())[0]==88,"unselected station and outside source unchanged");
            covers.removePath(newA);
            ok(covers.get(newA)==null&&covers.get(newHeadPath)==null&&covers.get(b).equals(q),"deleted tree removes its covers only");
            DirectTransferFileOps.deleteLocal(root,unaffected);covers.removePath(q);
            ok(covers.get(b)==null,"delete chosen photo resets folder cover");
            File E=mkdir(root,"ว่าง");
            DirectTransferFileOps.DeletePlan blank=DirectTransferFileOps.prepareDeleteTree(root,E);
            ok(blank.files==0&&blank.folders==1&&DirectTransferFileOps.executeDeleteTree(blank)==1&&!E.exists(),"delete an empty folder");
            ok(covers.set(b,movedPath)&&covers.clear(b)&&covers.get(b)==null,"manual automatic-cover reset");
            ok(root.isDirectory()&&B.isDirectory()&&new File(B,movedPhoto.getName()).exists(),"selected operations stay confined");
        }finally{
            try(java.util.stream.Stream<Path> w=Files.walk(sandbox.toPath())){w.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(IOException e){throw new UncheckedIOException(e);}});}
        }
        System.out.println("PASS "+tests+" rename, folder cover metadata, previewed recursive deletion and data isolation checks");
    }
}
