package com.pcopi.bydphonespace;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Locale;

/** Short authentication string from the TLS certificate and committed fresh nonces.
 * Commit before reveal; no peer controls its nonce after seeing the other nonce.
 * Users MUST compare the displayed code on both devices and approve both screens.
 */
final class DirectTransferPairing {
    static final String MAGIC="BYD-FILE-2";
    static final int SIZE=32;
    private static final byte[] DOMAIN="BYD-DIRECT-PAIR-V2".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM=new SecureRandom();
    private static byte[] nonce(){byte[] b=new byte[SIZE];RANDOM.nextBytes(b);return b;}
    private static byte[] read(DataInputStream in)throws IOException{byte[] b=new byte[SIZE];in.readFully(b);return b;}
    static byte[] commitment(byte role,byte[] cert,byte[] nonce){
        MessageDigest md=DirectTransferProtocol.digest();md.update(DOMAIN);md.update(role);md.update(cert);md.update(nonce);return md.digest();
    }
    static String code(byte[] cert,byte[] client,byte[] server){
        MessageDigest md=DirectTransferProtocol.digest();md.update(DOMAIN);md.update((byte)3);md.update(cert);md.update(client);md.update(server);
        long value=ByteBuffer.wrap(md.digest()).getInt()&0xffffffffL;
        String s=String.format(Locale.ROOT,"%06d",value%1000000);
        return s.substring(0,3)+" "+s.substring(3);
    }
    static String server(DataInputStream in,DataOutputStream out,byte[] cert)throws IOException{
        if(!MAGIC.equals(in.readUTF()))throw new IOException("ต้องใช้ BYD Phone Space V0.7.6 ทั้งสองเครื่อง");
        byte[] clientCommit=read(in),server=nonce();
        out.writeUTF(MAGIC);out.write(commitment((byte)2,cert,server));out.flush();
        byte[] client=read(in);
        if(!MessageDigest.isEqual(clientCommit,commitment((byte)1,cert,client)))throw new IOException("Pairing commitment mismatch");
        out.write(server);out.flush();return code(cert,client,server);
    }
    static String client(DataInputStream in,DataOutputStream out,byte[] cert)throws IOException{
        byte[] client=nonce();
        out.writeUTF(MAGIC);out.write(commitment((byte)1,cert,client));out.flush();
        if(!MAGIC.equals(in.readUTF()))throw new IOException("ต้องใช้ BYD Phone Space V0.7.6 ทั้งสองเครื่อง");
        byte[] serverCommit=read(in);
        out.write(client);out.flush();
        byte[] server=read(in);
        if(!MessageDigest.isEqual(serverCommit,commitment((byte)2,cert,server)))throw new IOException("Pairing commitment mismatch");
        return code(cert,client,server);
    }
    static boolean bothConfirmed(DataInputStream in,DataOutputStream out,boolean accepted)throws IOException{
        out.writeBoolean(accepted);out.flush();
        return accepted&&in.readBoolean();
    }
}
