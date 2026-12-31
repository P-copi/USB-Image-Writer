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
            System.out.println("PASS "+tests+" gallery sampling, flat Downloads policy, verified copy and no-overwrite checks");
        }finally{
            try(java.util.stream.Stream<Path> walk=Files.walk(root)){walk.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(IOException e){throw new UncheckedIOException(e);}});}
        }
    }
}
