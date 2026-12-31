package com.pcopi.bydphonespace;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.security.MessageDigest;
public final class DirectTransferFileOpsTest {
    static int tests;
    interface Checked{void run()throws Exception;}
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);tests++;}
    static void reject(Checked c,String what)throws Exception{try{c.run();throw new AssertionError(what);}catch(IOException expected){tests++;}}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("byd-file-ops-");
        try{
            File stage=root.resolve("stage.part").toFile();
            File target=root.resolve("target").toFile();check(target.mkdir(),"create target");
            byte[] data=new byte[262147];new Random(66).nextBytes(data);
            byte[] hash=DirectTransferFileOps.stage(new ByteArrayInputStream(data),stage,data.length);
            check(Arrays.equals(data,Files.readAllBytes(stage.toPath())),"stage exact");
            check(MessageDigest.isEqual(hash,DirectTransferProtocol.digest().digest(data)),"stage hash");
            DirectTransferFileOps.publishLocal(target,"ไฟล์ทดสอบ.apk",stage,hash);
            File apk=new File(target,"ไฟล์ทดสอบ.apk");
            check(Arrays.equals(data,Files.readAllBytes(apk.toPath())),"APK exact");
            reject(()->DirectTransferFileOps.publishLocal(target,"ไฟล์ทดสอบ.apk",stage,hash),"overwrite denied");
            check(Arrays.equals(data,Files.readAllBytes(apk.toPath())),"original preserved");
            byte[] bad=hash.clone();bad[0]^=1;
            reject(()->DirectTransferFileOps.publishLocal(target,"bad.apk",stage,bad),"bad hash rejected");
            check(!new File(target,"bad.apk").exists(),"bad output not published");
            check(target.listFiles().length==1,"no partial file left");
            reject(()->DirectTransferFileOps.publishLocal(target,"../escape.apk",stage,hash),"traversal denied");
            reject(()->DirectTransferFileOps.stage(new ByteArrayInputStream(data),stage,data.length+1),"short read");
            reject(()->DirectTransferFileOps.stage(new ByteArrayInputStream(data),stage,data.length-1),"long read");
            byte[] empty=DirectTransferFileOps.stage(new ByteArrayInputStream(new byte[0]),stage,0);
            check(MessageDigest.isEqual(empty,DirectTransferProtocol.digest().digest()),"empty file");
            DirectTransferFileOps.publishLocal(target,"empty.txt",stage,empty);
            check(new File(target,"empty.txt").length()==0,"publish empty");
            DirectTransferFileOps.validateFlat(Collections.singletonList(new DirectTransferProtocol.Entry("test.apk",false,data.length,"application/vnd.android.package-archive")));tests++;
            reject(()->DirectTransferFileOps.validateFlat(Collections.singletonList(new DirectTransferProtocol.Entry("folder",true,0,"vnd.android.document/directory"))),"reject empty folder for flat Downloads");
            reject(()->DirectTransferFileOps.validateFlat(Collections.singletonList(new DirectTransferProtocol.Entry("folder/app.apk",false,1,"application/vnd.android.package-archive"))),"reject nested files for flat Downloads");
            check(DirectTransferFileOps.sampleSize(4032,3024,340)==16,"bounded thumbnail");
            check(DirectTransferFileOps.sampleSize(4032,3024,2800)==2,"viewer resolution");
            check(DirectTransferFileOps.sampleSize(1920,1080,2800)==1,"normal image");
            reject(()->DirectTransferFileOps.sampleSize(0,100,200),"bad dimensions");
            File station=DirectTransferFileOps.createStation(target,target,"ปตท. สุพรรณบุรี",3);
            check(station.listFiles().length==3,"three charging points");
            File head=new File(station,"หัวชาร์จ 1"),head2=new File(station,"หัวชาร์จ 2");
            check(head.isDirectory()&&head2.isDirectory()&&new File(station,"หัวชาร์จ 3").isDirectory(),"Thai folder names");
            check(DirectTransferFileOps.resolveFolder(target,"ปตท. สุพรรณบุรี/หัวชาร์จ 1").equals(head),"restore saved destination");
            check(DirectTransferFileOps.relativeFolder(target,head).equals("ปตท. สุพรรณบุรี/หัวชาร์จ 1"),"relative folder");
            check(DirectTransferFileOps.relativeFolder(target,target).isEmpty(),"root relative folder");
            File nested=DirectTransferFileOps.createFolder(target,head,"รูปภาพ");
            check(nested.isDirectory(),"nested folder");
            reject(()->DirectTransferFileOps.createStation(target,target,"ปตท. สุพรรณบุรี",3),"existing station unchanged");
            reject(()->DirectTransferFileOps.createStation(target,target,"invalid",0),"invalid head count");
            reject(()->DirectTransferFileOps.createFolder(target,head,"../escape"),"unsafe folder name");
            reject(()->DirectTransferFileOps.resolveFolder(target,"../"),"saved destination traversal denied");
            reject(()->DirectTransferFileOps.resolveFolder(target,"missing"),"missing destination not recreated");
            DirectTransferFileOps.moveLocal(target,apk,head);
            File moved=new File(head,apk.getName());
            check(!apk.exists()&&Arrays.equals(data,Files.readAllBytes(moved.toPath())),"move APK bytes intact");
            Files.write(new File(head2,apk.getName()).toPath(),new byte[]{42});
            reject(()->DirectTransferFileOps.moveLocal(target,moved,head2),"move never overwrites");
            check(moved.exists()&&Files.readAllBytes(new File(head2,apk.getName()).toPath())[0]==42,"both collision files intact");
            reject(()->DirectTransferFileOps.deleteLocal(target,head),"nonempty folder not deleted");
            reject(()->DirectTransferFileOps.deleteLocal(target,target),"root cannot be deleted");
            reject(()->DirectTransferFileOps.deleteLocal(target,stage),"outside root cannot be deleted");
            reject(()->DirectTransferFileOps.moveLocal(target,moved,root.toFile()),"outside destination denied");
            DirectTransferFileOps.deleteLocal(target,moved);
            check(!moved.exists()&&new File(head2,apk.getName()).exists(),"delete only selected APK");
            DirectTransferFileOps.deleteLocal(target,nested);
            check(!nested.exists(),"empty subfolder deleted");
            File image=new File(head,"ภาพ.jpg");
            Files.write(image.toPath(),data);
            DirectTransferFileOps.moveLocal(target,image,head2);
            File movedImage=new File(head2,"ภาพ.jpg");
            check(Arrays.equals(Files.readAllBytes(movedImage.toPath()),data),"move image exact");
            DirectTransferFileOps.deleteLocal(target,movedImage);
            check(!movedImage.exists(),"delete only selected image");
            File link=new File(head,"link.txt");
            Files.createSymbolicLink(link.toPath(),stage.toPath());
            reject(()->DirectTransferFileOps.deleteLocal(target,link),"link deletion denied");
            reject(()->DirectTransferFileOps.moveLocal(target,link,head2),"link move denied");
            check(stage.exists(),"link target preserved");
            Files.delete(link.toPath());
            DirectTransferFileOps.deleteLocal(target,head);
            check(!head.exists(),"empty head deleted");
            reject(()->DirectTransferFileOps.resolveFolder(target,"ปตท. สุพรรณบุรี/หัวชาร์จ 1"),"deleted receive folder unavailable");
            System.out.println("PASS "+tests+" gallery sampling, verified copy, station folders, move and safe delete checks");
        }finally{
            try(java.util.stream.Stream<Path> walk=Files.walk(root)){walk.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(IOException e){throw new UncheckedIOException(e);}});}
        }
    }
}
