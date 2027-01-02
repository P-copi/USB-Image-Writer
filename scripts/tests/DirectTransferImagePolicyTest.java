package com.pcopi.bydphonespace;

import java.io.IOException;

/** Portable checks of the actual thumbnail type and detailed-image allocation policies. */
public final class DirectTransferImagePolicyTest{
    private static int checks;
    private static void expect(boolean value,String description){
        if(!value)throw new AssertionError(description);checks++;
    }
    public static void main(String[] args)throws Exception{
        long M=DirectTransferImagePolicy.MIB;
        expect(DirectTransferImagePolicy.detailBudget(256*M,64*M)==(192*M/5)*3,"budget headroom"); // integer division by five then multiply
        expect(DirectTransferImagePolicy.detailBudget(512*M,50*M)==128*M,"hard cap");
        expect(DirectTransferImagePolicy.detailBudget(128*M,128*M)==0,"no remaining heap");
        expect(DirectTransferImagePolicy.detailBudget(64*M,80*M)==0,"used above heap");
        expect(DirectTransferImagePolicy.detailSample(1080,2400,16*M,false)==1,"QR phone screenshot original");
        expect(DirectTransferImagePolicy.detailSample(1920,1080,8*M,false)==1,"HD original");
        expect(DirectTransferImagePolicy.detailSample(3840,2160,40*M,false)==1,"4K original");
        expect(DirectTransferImagePolicy.detailSample(4000,3000,64*M,false)==1,"12 MP original");
        expect(DirectTransferImagePolicy.detailSample(4000,3000,100*M,true)==1,"rotation original with enough memory");
        expect(DirectTransferImagePolicy.detailSample(4000,3000,48*M,true)==2,"rotation reserves copy");
        expect(DirectTransferImagePolicy.detailSample(4000,3000,16*M,false)==2,"limited head-unit RAM");
        expect(DirectTransferImagePolicy.detailSample(12000,9000,32*M,false)==4,"large photo");
        expect(DirectTransferImagePolicy.detailSample(10000,20,128*M,false)==2,"texture edge");
        expect(DirectTransferImagePolicy.detailSample(5,5,36,false)==2,"ceiling sample dimensions");
        expect(DirectTransferImagePolicy.detailSample(Integer.MAX_VALUE,Integer.MAX_VALUE,16*M,false)>1,"overflow safe");
        try{DirectTransferImagePolicy.detailSample(0,10,M,false);throw new AssertionError("bad size accepted");}catch(IOException correct){checks++;}
        try{DirectTransferImagePolicy.detailSample(10,10,0,false);throw new AssertionError("zero budget accepted");}catch(IOException correct){checks++;}
        expect(DirectTransferImagePolicy.imageExtension("สถานี.JPG"),"case-insensitive Thai filename");
        expect(DirectTransferImagePolicy.imageExtension(".trashed-123-photo.jpg"),"existing file remains selectable");
        expect(DirectTransferImagePolicy.imageExtension("scan.PNG"),"png");
        expect(DirectTransferImagePolicy.imageExtension("photo.HEIC"),"heic");
        expect(!DirectTransferImagePolicy.imageExtension("image.jpg.apk"),"apk not image");
        expect(!DirectTransferImagePolicy.imageExtension("file"),"no extension");
        expect("📁".equals(DirectTransferImagePolicy.fileBadge("สถานี.jpg",null,true,false)),"folder wins");
        expect("รูป".equals(DirectTransferImagePolicy.fileBadge("photo.jpg",null,false,true)),"image placeholder");
        String[] names={"test.APK","guide.pdf","file.docx","file.xlsx","slides.pptx","files.7z","file.txt","clip.mp4","music.mp3","data.bin","file.no-extension"};
        String[] badges={"APK","PDF","DOC","XLS","PPT","ZIP","TXT","▶ VIDEO","♪ AUDIO","BIN","FILE"};
        for(int i=0;i<names.length;i++)expect(badges[i].equals(DirectTransferImagePolicy.fileBadge(names[i],null,false,false)),names[i]);
        expect("PDF".equals(DirectTransferImagePolicy.fileBadge("document","application/pdf",false,false)),"MIME fallback");
        expect("▶ VIDEO".equals(DirectTransferImagePolicy.fileBadge("clip","video/unknown",false,false)),"video MIME");
        expect(! (DirectTransferImagePolicy.badgeColor("PDF")==DirectTransferImagePolicy.badgeColor("XLS")),"different type colors");
        System.out.println("PASS "+checks+" original image resolution, memory/rotation limits, overflow and file-type icon checks");
    }
}
