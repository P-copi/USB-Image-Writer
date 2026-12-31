package com.pcopi.bydphonespace;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import java.security.MessageDigest;

public final class DirectTransferPairingTest {
    private static int passes;
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);passes++;}
    private static final class Result {
        final String code;final boolean agreed;final byte[] bytes;
        Result(String c,boolean a,byte[] b){code=c;agreed=a;bytes=b;}
    }
    private static DataInputStream in(Socket s)throws IOException{return new DataInputStream(new BufferedInputStream(s.getInputStream()));}
    private static DataOutputStream out(Socket s)throws IOException{return new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));}
    private static void setup(SSLSocket s)throws IOException{
        s.setSoTimeout(10000);s.setEnabledProtocols(DirectTransferTls.protocols(s.getSupportedProtocols()));
        s.setEnabledCipherSuites(DirectTransferTls.ciphers(s.getSupportedCipherSuites()));s.startHandshake();
    }
    private static void round(boolean phoneApprove,boolean carApprove,byte[] sample)throws Exception{
        try(DirectTransferTls tls=new DirectTransferTls();
            SSLServerSocket listener=(SSLServerSocket)tls.context.getServerSocketFactory().createServerSocket(0,1,InetAddress.getLoopbackAddress())){
            listener.setSoTimeout(10000);listener.setEnabledProtocols(DirectTransferTls.protocols(listener.getSupportedProtocols()));
            listener.setEnabledCipherSuites(DirectTransferTls.ciphers(listener.getSupportedCipherSuites()));
            ExecutorService pool=Executors.newSingleThreadExecutor();
            try{
                Future<Result> sender=pool.submit(()->{
                    try(SSLSocket s=(SSLSocket)listener.accept()){
                        setup(s);DataInputStream i=in(s);DataOutputStream o=out(s);
                        String code=DirectTransferPairing.server(i,o,tls.certificateHash);
                        boolean agreed=DirectTransferPairing.bothConfirmed(i,o,phoneApprove);
                        if(agreed){
                            DirectTransferProtocol.writeManifest(o,Collections.singletonList(new DirectTransferProtocol.Entry("DormCamera/ไทย.jpg",false,sample.length,"image/jpeg")));
                            DirectTransferProtocol.sendFile(new ByteArrayInputStream(sample),o,sample.length,n->{});
                        }
                        return new Result(code,agreed,null);
                    }
                });
                Result receiver;
                try(SSLSocket s=(SSLSocket)DirectTransferTls.client().getSocketFactory().createSocket(InetAddress.getLoopbackAddress(),listener.getLocalPort())){
                    setup(s);DataInputStream i=in(s);DataOutputStream o=out(s);
                    byte[] cert=DirectTransferTls.peerCertificateHash(s);
                    check(MessageDigest.isEqual(cert,tls.certificateHash),"same TLS certificate");
                    String code=DirectTransferPairing.client(i,o,cert);
                    boolean agreed=DirectTransferPairing.bothConfirmed(i,o,carApprove);
                    byte[] received=null;
                    if(agreed){
                        List<DirectTransferProtocol.Entry> entries=DirectTransferProtocol.readManifest(i);
                        check(entries.size()==1&&entries.get(0).path.equals("DormCamera/ไทย.jpg"),"manifest intact");
                        ByteArrayOutputStream b=new ByteArrayOutputStream();
                        DirectTransferProtocol.receiveFile(i,b,sample.length,n->{});
                        received=b.toByteArray();
                    }
                    receiver=new Result(code,agreed,received);
                    Result sent=sender.get(10,TimeUnit.SECONDS);
                    check(sent.code.equals(receiver.code)&&sent.code.matches("[0-9]{3} [0-9]{3}"),"both displays agree");
                    check(sent.agreed==(phoneApprove&&carApprove)&&receiver.agreed==sent.agreed,"both approvals required");
                    check(sent.agreed?Arrays.equals(sample,receiver.bytes):receiver.bytes==null,"files only after both approve");
                }
            }finally{pool.shutdownNow();}
        }
    }
    private static void rejectChangedCommitment()throws Exception{
        byte[] cert=new byte[32],nonce=new byte[32];byte[] commit=DirectTransferPairing.commitment((byte)1,cert,nonce);
        ByteArrayOutputStream input=new ByteArrayOutputStream();
        DataOutputStream client=new DataOutputStream(input);client.writeUTF(DirectTransferPairing.MAGIC);client.write(commit);
        nonce[0]=1;client.write(nonce);
        try{
            DirectTransferPairing.server(new DataInputStream(new ByteArrayInputStream(input.toByteArray())),new DataOutputStream(new ByteArrayOutputStream()),cert);
            throw new AssertionError("changed reveal accepted");
        }catch(IOException expected){check(expected.getMessage().contains("commitment"),"changed nonce rejected");}
        input.reset();client.writeUTF("BYD-FILE-1");
        try{
            DirectTransferPairing.server(new DataInputStream(new ByteArrayInputStream(input.toByteArray())),new DataOutputStream(new ByteArrayOutputStream()),cert);
            throw new AssertionError("old protocol accepted");
        }catch(IOException expected){check(expected.getMessage().contains("0.7.6"),"old protocol rejected with useful message");}
    }
    public static void main(String[] args)throws Exception{
        byte[] sample=new byte[262145];new Random(42).nextBytes(sample);
        round(true,true,sample);round(true,false,sample);round(false,true,sample);round(false,false,sample);
        rejectChangedCommitment();
        System.out.println("PASS "+passes+" TLS, pairing consent, protocol-version and byte-for-byte integration checks");
    }
}
