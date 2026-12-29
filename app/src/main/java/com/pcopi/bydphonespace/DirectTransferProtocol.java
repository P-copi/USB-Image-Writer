package com.pcopi.bydphonespace;

import java.io.*;
import java.security.*;
import java.util.*;

/** Versioned, bounded streaming protocol. Never interpret a remote name as an absolute path. */
final class DirectTransferProtocol {
    static final String MAGIC = "BYD-FILE-1";
    static final int PORT = 8795, MAX_FILES = 10000, CHUNK = 65536;
    static final long MAX_FILE = 8L * 1024 * 1024 * 1024, MAX_TOTAL = 64L * 1024 * 1024 * 1024;
    static final class Entry {
        final String path, mime;
        final boolean directory;
        final long size;
        Entry(String path, boolean directory, long size, String mime) throws IOException {
            validatePath(path);
            if (directory ? size != 0 : size < -1 || size > MAX_FILE) throw new IOException("Invalid size");
            if (mime == null || mime.length() > 200 || mime.indexOf('\n') >= 0 || mime.indexOf('\r') >= 0)
                throw new IOException("Invalid MIME");
            this.path = path; this.directory = directory; this.size = size; this.mime = mime;
        }
    }
    static void validatePath(String path) throws IOException {
        if (path == null || path.length() > 2048 || path.isEmpty()) throw new IOException("Invalid path");
        String[] parts = path.split("/", -1);
        if (parts.length > 32) throw new IOException("Too many folder levels");
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 255 || p.equals(".") || p.equals("..") || p.indexOf('\\') >= 0)
                throw new IOException("Unsafe path");
            for (int i=0;i<p.length();i++) if (Character.isISOControl(p.charAt(i))) throw new IOException("Unsafe name");
        }
    }
    static void validateName(String name) throws IOException {
        validatePath(name);
        if (name.indexOf('/') >= 0) throw new IOException("Invalid file name");
    }
    static void validateEntries(List<Entry> entries) throws IOException {
        if (entries.isEmpty() || entries.size() > MAX_FILES) throw new IOException("Invalid entry count");
        Map<String, Boolean> paths = new HashMap<>();
        long size = 0;
        for (Entry e : entries) {
            if (paths.put(e.path,e.directory) != null) throw new IOException("Duplicate path: " + e.path);
            if (e.size > 0 && (size += e.size) > MAX_TOTAL) throw new IOException("Batch too large");
        }
        for (Entry e : entries) {
            int end = e.path.lastIndexOf('/');
            while (end >= 0) {
                String parent = e.path.substring(0,end);
                if (Boolean.FALSE.equals(paths.get(parent))) throw new IOException("File is a parent folder");
                end = parent.lastIndexOf('/');
            }
        }
    }
    static void writeManifest(DataOutputStream out,List<Entry> entries) throws IOException {
        validateEntries(entries);
        out.writeInt(entries.size());
        for (Entry e : entries) {
            out.writeUTF(e.path); out.writeBoolean(e.directory); out.writeLong(e.size); out.writeUTF(e.mime);
        }
        out.flush();
    }
    static List<Entry> readManifest(DataInputStream in) throws IOException {
        int n=in.readInt();
        if(n<=0 || n>MAX_FILES) throw new IOException("Invalid entry count");
        List<Entry> result=new ArrayList<>(n);
        for(int i=0;i<n;i++) result.add(new Entry(in.readUTF(),in.readBoolean(),in.readLong(),in.readUTF()));
        validateEntries(result);
        return result;
    }
    interface Progress { void bytes(long count) throws IOException; }
    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static byte[] sendFile(InputStream source, DataOutputStream out,long size,Progress progress) throws IOException {
        MessageDigest md=digest(); byte[] buf=new byte[CHUNK]; long count=0;
        int n;
        while((n=source.read(buf))!=-1) {
            if(n==0) continue;
            count+=n;
            if(count>MAX_FILE || (size>=0 && count>size)) throw new IOException("Source size changed");
            progress.bytes(n);
            md.update(buf,0,n); out.writeInt(n); out.write(buf,0,n);
        }
        if(size>=0 && count!=size) throw new IOException("Source size changed");
        byte[] result=md.digest(); out.writeInt(0); out.write(result); out.flush();
        return result;
    }
    static byte[] receiveFile(DataInputStream in,OutputStream sink,long size,Progress progress) throws IOException {
        MessageDigest md=digest(); byte[] buf=new byte[CHUNK]; long count=0;
        for(;;) {
            int n=in.readInt(); if(n==0) break;
            if(n<0 || n>CHUNK) throw new IOException("Invalid chunk");
            count+=n;
            if(count>MAX_FILE || (size>=0 && count>size)) throw new IOException("Unexpected file length");
            progress.bytes(n);
            in.readFully(buf,0,n); sink.write(buf,0,n); md.update(buf,0,n);
        }
        if(size>=0 && count!=size) throw new IOException("File length mismatch");
        byte[] expected=new byte[32]; in.readFully(expected);
        byte[] actual=md.digest();
        if(!MessageDigest.isEqual(expected,actual)) throw new IOException("SHA-256 mismatch");
        sink.flush(); return actual;
    }
    static byte[] hash(InputStream in) throws IOException {
        MessageDigest md=digest(); byte[] buffer=new byte[CHUNK]; int n;
        while((n=in.read(buffer))!=-1) {if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled");if(n>0) md.update(buffer,0,n);}
        return md.digest();
    }
    static String hex(byte[] bytes) {
        char[] digits="0123456789ABCDEF".toCharArray(); StringBuilder b=new StringBuilder(bytes.length*2);
        for(byte x:bytes) {b.append(digits[(x&255)>>>4]);b.append(digits[x&15]);}
        return b.toString();
    }
}
