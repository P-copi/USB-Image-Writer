package com.pcopi.bydphonespace;

import javax.net.ssl.*;
import java.io.*;
import java.math.BigInteger;
import java.net.Socket;
import java.security.*;
import java.security.cert.*;
import java.text.SimpleDateFormat;
import java.util.*;
import javax.security.auth.x500.X500Principal;

/** A fresh, in-memory TLS identity for each sender session. No AndroidKeyStore dependency.
 * Initial TLS is provisional: no filenames or file bytes may be shared until both displays
 * approve DirectTransferPairing's channel-bound number.
 */
final class DirectTransferTls implements AutoCloseable {
    final SSLContext context;
    final byte[] certificateHash;
    DirectTransferTls() throws Exception {
        KeyPairGenerator generator=KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048,new SecureRandom());
        KeyPair keys=generator.generateKeyPair();
        final X509Certificate cert=selfSigned(keys);
        certificateHash=DirectTransferProtocol.digest().digest(cert.getEncoded());
        final PrivateKey key=keys.getPrivate();
        final String alias="byd-session";
        X509ExtendedKeyManager manager=new X509ExtendedKeyManager(){
            @Override public String[] getClientAliases(String t,Principal[] i){return null;}
            @Override public String chooseClientAlias(String[] t,Principal[] i,Socket s){return null;}
            @Override public String[] getServerAliases(String t,Principal[] i){return "RSA".equalsIgnoreCase(t)?new String[]{alias}:null;}
            @Override public String chooseServerAlias(String t,Principal[] i,Socket s){return "RSA".equalsIgnoreCase(t)?alias:null;}
            @Override public String chooseEngineServerAlias(String t,Principal[] i,SSLEngine e){return chooseServerAlias(t,i,null);}
            @Override public X509Certificate[] getCertificateChain(String a){return alias.equals(a)?new X509Certificate[]{cert}:null;}
            @Override public PrivateKey getPrivateKey(String a){return alias.equals(a)?key:null;}
        };
        context=SSLContext.getInstance("TLS");
        context.init(new KeyManager[]{manager},null,new SecureRandom());
    }
    static SSLContext client() throws Exception {
        X509TrustManager trust=new X509TrustManager(){
            @Override public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            @Override public void checkClientTrusted(X509Certificate[] c,String a)throws CertificateException{throw new CertificateException("Client certificate not allowed");}
            @Override public void checkServerTrusted(X509Certificate[] chain,String a)throws CertificateException{
                if(chain==null||chain.length!=1)throw new CertificateException("Unexpected TLS certificate");
                try{
                    // Verify key possession/self-signature. Device clock is not the pairing trust anchor.
                    if(!chain[0].getSubjectX500Principal().equals(chain[0].getIssuerX500Principal()))
                        throw new CertificateException("Expected self-signed session certificate");
                    chain[0].verify(chain[0].getPublicKey());
                    if(!(chain[0].getPublicKey() instanceof java.security.interfaces.RSAPublicKey)
                        ||((java.security.interfaces.RSAPublicKey)chain[0].getPublicKey()).getModulus().bitLength()<2048)
                        throw new CertificateException("Weak session key");
                }catch(GeneralSecurityException e){throw new CertificateException("Invalid session certificate",e);}
            }
        };
        SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,new TrustManager[]{trust},new SecureRandom());return ssl;
    }
    static byte[] peerCertificateHash(SSLSocket socket)throws Exception {
        java.security.cert.Certificate[] chain=socket.getSession().getPeerCertificates();
        if(chain.length!=1)throw new CertificateException("Unexpected TLS chain");
        return DirectTransferProtocol.digest().digest(chain[0].getEncoded());
    }
    static String[] protocols(String[] supported){
        // TLS 1.2 is available on Android 8+ and avoids older BYD/Android TLS 1.3 provider issues.
        for(String x:supported)if(x.equals("TLSv1.2"))return new String[]{x};
        throw new IllegalStateException("TLS 1.2 unavailable");
    }
    static String[] ciphers(String[] supported){
        ArrayList<String> result=new ArrayList<>();
        for(String x:supported)if(x.equals("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256")||
            x.equals("TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384")||
            x.equals("TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256"))result.add(x);
        if(result.isEmpty())throw new IllegalStateException("No compatible encrypted TLS suite");
        return result.toArray(new String[0]);
    }
    /** Minimal DER-encoded self-signed X.509 certificate, portable Java crypto APIs only. */
    private static X509Certificate selfSigned(KeyPair keys)throws Exception{
        byte[] algorithm=der(0x30,der(0x06,new byte[]{0x2a,(byte)0x86,0x48,(byte)0x86,(byte)0xf7,0x0d,0x01,0x01,0x0b}),der(0x05));
        byte[] name=new X500Principal("CN=BYD Direct Transfer Session").getEncoded();
        long now=System.currentTimeMillis();
        byte[] validity=der(0x30,time(now-86400000L),time(now+86400000L));
        byte[] serial=new BigInteger(128,new SecureRandom()).add(BigInteger.ONE).toByteArray();
        byte[] tbs=der(0x30,der(0xa0,der(0x02,new byte[]{2})),der(0x02,serial),
            algorithm,name,validity,name,keys.getPublic().getEncoded());
        Signature signer=Signature.getInstance("SHA256withRSA");
        signer.initSign(keys.getPrivate());signer.update(tbs);
        byte[] certificate=der(0x30,tbs,algorithm,der(0x03,new byte[]{0},signer.sign()));
        X509Certificate out=(X509Certificate)CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(certificate));
        out.verify(keys.getPublic());return out;
    }
    private static byte[] time(long millis){
        SimpleDateFormat format=new SimpleDateFormat("yyyyMMddHHmmss'Z'",Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return der(0x18,format.format(new Date(millis)).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
    private static byte[] der(int tag,byte[]...parts){
        ByteArrayOutputStream out=new ByteArrayOutputStream();int len=0;
        for(byte[] p:parts)len+=p.length;
        out.write(tag);
        if(len<128)out.write(len);
        else{int n=0;for(int v=len;v>0;v>>>=8)n++;out.write(0x80|n);for(int shift=(n-1)*8;shift>=0;shift-=8)out.write((len>>>shift)&255);}
        for(byte[] p:parts)out.write(p,0,p.length);
        return out.toByteArray();
    }
    @Override public void close(){ /* key lives only in this session's memory */ }
}
