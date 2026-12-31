package com.pcopi.bydphonespace;

import java.io.*;
import java.util.*;
import static com.pcopi.bydphonespace.DirectTransferProtocol.*;

/** A read-only, provider-independent folder selection and hierarchy-preserving manifest planner. */
final class DirectTransferFolderPlan {
    private DirectTransferFolderPlan(){}
    static final class Selection {
        private final LinkedHashSet<String> paths=new LinkedHashSet<>();
        // An empty relative path means the granted folder itself, including its name.
        static boolean ancestor(String parent,String path){
            return !parent.equals(path)&&(parent.isEmpty()||path.startsWith(parent+"/"));
        }
        boolean explicit(String path){return paths.contains(path);}
        boolean covered(String path){
            for(String p:paths)if(ancestor(p,path))return true;
            return false;
        }
        boolean checked(String path){return explicit(path)||covered(path);}
        boolean partial(String path){
            for(String p:paths)if(ancestor(path,p))return true;
            return false;
        }
        void set(String path,boolean checked)throws IOException{
            if(path==null)throw new IOException("ไม่พบโฟลเดอร์");
            if(!path.isEmpty())validatePath(path);
            if(covered(path))return; // descendants of an included folder are already included
            if(checked){
                if(paths.size()>=MAX_FILES&&!paths.contains(path))throw new IOException("เลือกโฟลเดอร์มากเกินไป");
                paths.removeIf(p->ancestor(path,p));paths.add(path);
            }else paths.remove(path);
        }
        void clear(){paths.clear();}
        int size(){return paths.size();}
        List<String> paths(){return new ArrayList<>(paths);}
    }
    interface Tree<N>{
        String name(N n);
        boolean directory(N n);
        String id(N n);
        long size(N n);
        String mime(N n);
        List<N> children(N n)throws IOException;
        default N child(N parent,String name)throws IOException{
            N found=null;
            for(N n:children(parent)){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
                if(name.equals(name(n))){
                    if(found!=null)throw new IOException("พบชื่อรายการซ้ำ: "+name);
                    found=n;
                }
            }
            if(found==null)throw new IOException("ไม่พบรายการที่เลือก หรือชื่อเปลี่ยน: "+name);
            return found;
        }
    }
    static final class Planned<N>{
        final Entry entry;final N node;
        Planned(Entry e,N n){entry=e;node=n;}
    }
    static String childPath(String parent,String child)throws IOException{
        validateName(child);
        String path=parent.isEmpty()?child:parent+"/"+child;
        validatePath(path);return path;
    }
    static String outgoingRoot(String rootName,String relative)throws IOException{
        validateName(rootName);
        if(relative.isEmpty())return rootName;
        validatePath(relative);return relative;
    }
    static <N> List<Planned<N>> build(Tree<N> tree,N root,Collection<String> checked)throws IOException{
        return build(tree,root,checked,false);
    }
    static <N> List<Planned<N>> buildMixed(Tree<N> tree,N root,Collection<String> checked)throws IOException{
        return build(tree,root,checked,true);
    }
    private static <N> List<Planned<N>> build(Tree<N> tree,N root,Collection<String> checked,boolean allowFiles)throws IOException{
        if(root==null||!tree.directory(root))throw new IOException("กรุณาเลือกโฟลเดอร์หลัก");
        validateName(tree.name(root));
        Selection normalized=new Selection();
        for(String path:checked)normalized.set(path,true);
        if(normalized.size()==0)throw new IOException("กรุณาติ๊กเลือกอย่างน้อยหนึ่งโฟลเดอร์");
        Builder<N> b=new Builder<>(tree);
        for(String path:normalized.paths()){
            b.check();
            if(path.isEmpty())b.walk(root,outgoingRoot(tree.name(root),path));
            else{
                N node=root;String prefix="";
                String[] parts=path.split("/");
                for(int i=0;i<parts.length;i++){
                    node=b.findChild(node,parts[i],!allowFiles||i+1<parts.length);prefix=childPath(prefix,parts[i]);
                    if(i+1<parts.length)b.add(node,prefix,true); // explicit ancestors, even when not selected themselves
                }
                b.walk(node,prefix);
            }
        }
        List<Planned<N>> result=new ArrayList<>(b.output.values());
        List<Entry> entries=new ArrayList<>();
        for(Planned<N> item:result)entries.add(item.entry);
        validateEntries(entries);
        return result;
    }
    private static final class Builder<N>{
        final Tree<N> tree;
        final LinkedHashMap<String,Planned<N>> output=new LinkedHashMap<>();
        final Map<String,String> directoryPaths=new HashMap<>();
        Builder(Tree<N> t){tree=t;}
        void check()throws IOException{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ยกเลิก");
        }
        N findChild(N parent,String name,boolean directoryRequired)throws IOException{
            check();
            N found=tree.child(parent,name);
            if(found==null||(directoryRequired&&!tree.directory(found)))throw new IOException("ไม่พบโฟลเดอร์ที่เลือก หรือชื่อเปลี่ยน: "+name);
            return found;
        }
        void add(N n,String path,boolean sharedAncestor)throws IOException{
            check();
            boolean dir=tree.directory(n);String id=tree.id(n);
            if(id==null||id.isEmpty())throw new IOException("ไม่พบข้อมูลรายการ: "+path);
            Planned<N> existing=output.get(path);
            if(existing!=null){
                if(sharedAncestor&&dir&&existing.entry.directory&&id.equals(tree.id(existing.node)))return;
                throw new IOException("พบชื่อซ้ำในรายการส่ง: "+path);
            }
            if(output.size()>=MAX_FILES)throw new IOException("จำนวนไฟล์/โฟลเดอร์เกิน "+MAX_FILES+" รายการ");
            if(dir){
                String prior=directoryPaths.putIfAbsent(id,path);
                if(prior!=null&&!prior.equals(path))throw new IOException("พบโฟลเดอร์วนซ้ำ: "+path);
            }
            output.put(path,new Planned<>(new Entry(path,dir,dir?0:tree.size(n),tree.mime(n)),n));
        }
        void walk(N n,String path)throws IOException{
            add(n,path,false);
            if(tree.directory(n)){
                for(N child:tree.children(n))walk(child,childPath(path,tree.name(child)));
            }
        }
    }
}
