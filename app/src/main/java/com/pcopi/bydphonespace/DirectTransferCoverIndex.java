package com.pcopi.bydphonespace;

import java.io.IOException;
import java.util.*;

/** Metadata only: paths relative to BYD Transfer. Never creates or changes an image. */
final class DirectTransferCoverIndex {
    private final LinkedHashMap<String,String> covers=new LinkedHashMap<>();
    DirectTransferCoverIndex(){}
    DirectTransferCoverIndex(Map<String,?> saved){
        for(Map.Entry<String,?> e:saved.entrySet())if(e.getValue() instanceof String){
            try{set(e.getKey(),(String)e.getValue());}catch(IOException ignored){}
        }
    }
    static boolean within(String parent,String path){
        return parent!=null&&path!=null&&(parent.equals(path)||(!parent.isEmpty()&&path.startsWith(parent+"/"))||parent.isEmpty());
    }
    static String rebase(String path,String from,String to){
        if(from==null||from.isEmpty()||!within(from,path))return path;
        return to+path.substring(from.length());
    }
    private static boolean validPair(String folder,String photo)throws IOException{
        DirectTransferProtocol.validatePath(folder);DirectTransferProtocol.validatePath(photo);
        return !folder.equals(photo)&&within(folder,photo);
    }
    synchronized boolean set(String folder,String photo)throws IOException{
        if(!validPair(folder,photo))throw new IOException("รูปปกต้องอยู่ภายในโฟลเดอร์ที่เลือก");
        return !Objects.equals(covers.put(folder,photo),photo);
    }
    synchronized String get(String folder){return covers.get(folder);}
    synchronized boolean clear(String folder){return covers.remove(folder)!=null;}
    synchronized Map<String,String> snapshot(){return new LinkedHashMap<>(covers);}
    synchronized boolean removePath(String path){
        if(path==null||path.isEmpty())return false;
        return covers.entrySet().removeIf(e->within(path,e.getKey())||within(path,e.getValue()));
    }
    synchronized boolean remap(String oldPath,String newPath)throws IOException{
        DirectTransferProtocol.validatePath(oldPath);DirectTransferProtocol.validatePath(newPath);
        if(oldPath.equals(newPath))return false;
        LinkedHashMap<String,String> next=new LinkedHashMap<>();
        // Drop stale metadata for an old destination; never transfer its cover to a new file.
        for(Map.Entry<String,String> e:covers.entrySet()){
            if(within(newPath,e.getKey())||within(newPath,e.getValue()))continue;
            String folder=rebase(e.getKey(),oldPath,newPath),photo=rebase(e.getValue(),oldPath,newPath);
            try{if(validPair(folder,photo))next.put(folder,photo);}catch(IOException ignored){/* an overlong renamed path cannot remain a valid cover */}
        }
        boolean changed=!covers.equals(next);
        covers.clear();covers.putAll(next);return changed;
    }
}
