package com.pcopi.bydphonespace;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import javax.net.ssl.*;
import java.math.BigInteger;
import java.net.Socket;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import javax.security.auth.x500.X500Principal;

final class DirectTransferTls implements AutoCloseable {
    private static final String ALIAS_PREFIX="byd-direct-session-";
    private final String alias;
    final SSLContext context;
    final String fingerprint, pin;
    DirectTransferTls() throws Exception {
        alias=ALIAS_PREFIX+UUID.randomUUID();
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        try {
            // Remove stale ephemeral keys left by interrupted app sessions.
            for(Enumeration<String> e=ks.aliases();e.hasMoreElements();) {
                String a=e.nextElement(); if(a.startsWith(ALIAS_PREFIX)) ks.deleteEntry(a);
            }
            KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore");
            long now=System.currentTimeMillis();
            generator.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512,KeyProperties.DIGEST_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                .setCertificateSubject(new X500Principal("CN=BYD Direct Transfer"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setCertificateNotBefore(new Date(now-86400000L))
                .setCertificateNotAfter(new Date(now+86400000L)).build());
            generator.generateKeyPair();
            final PrivateKey key=(PrivateKey)ks.getKey(alias,null);
            final X509Certificate cert=(X509Certificate)ks.getCertificate(alias);
            fingerprint=DirectTransferProtocol.hex(DirectTransferProtocol.digest().digest(cert.getEncoded())).substring(0,16);
            pin=String.format(Locale.ROOT,"%06d",new SecureRandom().nextInt(1000000));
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
        } catch(Exception e) {try{ks.deleteEntry(alias);}catch(Exception ignored){} throw e;}
    }
    static SSLContext client(String fingerprint) throws Exception {
        if(!fingerprint.matches("[0-9A-F]{16}")) throw new IllegalArgumentException("รหัสยืนยัน TLS ต้องมี 16 ตัว");
        X509TrustManager trust=new X509TrustManager(){
            @Override public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            @Override public void checkClientTrusted(X509Certificate[] c,String a)throws CertificateException{throw new CertificateException("Client cert not allowed");}
            @Override public void checkServerTrusted(X509Certificate[] chain,String a)throws CertificateException{
                if(chain==null||chain.length!=1)throw new CertificateException("Unexpected certificate");
                chain[0].checkValidity();
                String actual=DirectTransferProtocol.hex(DirectTransferProtocol.digest().digest(chain[0].getEncoded())).substring(0,16);
                if(!MessageDigest.isEqual(actual.getBytes(java.nio.charset.StandardCharsets.US_ASCII),fingerprint.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                    throw new CertificateException("รหัสยืนยัน TLS ไม่ตรงกับมือถือ");
            }
        };
        SSLContext ssl=SSLContext.getInstance("TLS"); ssl.init(null,new TrustManager[]{trust},new SecureRandom()); return ssl;
    }
    static String[] protocols(String[] supported){
        ArrayList<String> p=new ArrayList<>(); for(String x:supported)if(x.equals("TLSv1.2")||x.equals("TLSv1.3"))p.add(x);
        return p.toArray(new String[0]);
    }
    @Override public void close(){
        try{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(alias);}catch(Exception ignored){}
    }
}
