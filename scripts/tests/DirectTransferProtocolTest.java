package com.pcopi.bydphonespace;
import java.io.*;
import java.util.*;
import java.security.*;
import static com.pcopi.bydphonespace.DirectTransferProtocol.*;

public class DirectTransferProtocolTest {
    private static int count;
    interface Check {void run()throws Exception;}
    static void pass(boolean b){if(!b)throw new AssertionError();count++;}
    static void rejects(Check c)throws Exception{try{c.run();throw new AssertionError("Must reject");}catch(IOException expected){count++;}}
    public static void main(String[] args)throws Exception{
        List<Entry> m=Arrays.asList(new Entry("DormCamera",true,0,"vnd.android.document/directory"),new Entry("DormCamera/สุพรรณบุรี/หัวชาร์จ 1/QR.jpg",false,131071,"image/jpeg"),new Entry("Update.apk",false,-1,"application/vnd.android.package-archive"));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        writeManifest(new DataOutputStream(bytes),m);
        List<Entry> round=readManifest(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        pass(round.size()==3&&round.get(1).path.equals(m.get(1).path)&&round.get(2).size==-1);
        for(String bad:Arrays.asList("../bad","/abs","name\\evil","a//b","a/./b","a/../b","a/","a\u0000b"))rejects(()->validatePath(bad));
        rejects(()->validateName("nested/file"));
        rejects(()->validateEntries(Arrays.asList(m.get(2),m.get(2))));
        rejects(()->validateEntries(Arrays.asList(new Entry("file",false,0,"text/plain"),new Entry("file/child",false,0,"text/plain"))));
        rejects(()->new Entry("huge",false,MAX_FILE+1,"text/plain"));
        rejects(()->new Entry("bad",true,12,"text/plain"));
        byte[] source=new byte[131071];new Random(1234).nextBytes(source);
        bytes.reset();
        long[] p={0};
        byte[] digest=sendFile(new ByteArrayInputStream(source),new DataOutputStream(bytes),source.length,n->p[0]+=n);
        pass(p[0]==source.length);
        byte[] encoded=bytes.toByteArray();ByteArrayOutputStream result=new ByteArrayOutputStream();
        pass(MessageDigest.isEqual(digest,receiveFile(new DataInputStream(new ByteArrayInputStream(encoded)),result,source.length,n->{})));
        pass(Arrays.equals(source,result.toByteArray()));
        result.reset();pass(MessageDigest.isEqual(digest,receiveFile(new DataInputStream(new ByteArrayInputStream(encoded)),result,-1,n->{})));
        encoded[100]^=1;rejects(()->receiveFile(new DataInputStream(new ByteArrayInputStream(encoded)),new ByteArrayOutputStream(),source.length,n->{}));
        rejects(()->receiveFile(new DataInputStream(new ByteArrayInputStream(Arrays.copyOf(encoded,100))),new ByteArrayOutputStream(),source.length,n->{}));
        rejects(()->sendFile(new ByteArrayInputStream(source),new DataOutputStream(new ByteArrayOutputStream()),source.length-1,n->{}));
        rejects(()->sendFile(new ByteArrayInputStream(source),new DataOutputStream(new ByteArrayOutputStream()),source.length+1,n->{}));
        bytes.reset();new DataOutputStream(bytes).writeInt(CHUNK+1);
        rejects(()->receiveFile(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())),new ByteArrayOutputStream(),-1,n->{}));
        bytes.reset();sendFile(new ByteArrayInputStream(new byte[0]),new DataOutputStream(bytes),0,n->{});
        pass(MessageDigest.isEqual(digest().digest(),receiveFile(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())),new ByteArrayOutputStream(),0,n->{})));
        System.out.println("PASS "+count+" protocol checks (paths, nested folders, file bytes, malformed frames, SHA-256)");
    }
}
