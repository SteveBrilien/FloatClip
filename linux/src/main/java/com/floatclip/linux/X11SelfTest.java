package com.floatclip.linux;

import java.awt.image.BufferedImage;
import java.io.*;
import java.util.UUID;
import javax.imageio.ImageIO;

/** Destructive-for-milliseconds physical clipboard check that restores the prior clipboard head. */
final class X11SelfTest {
    private X11SelfTest() {}
    static void run() throws Exception {
        try(X11ClipboardBackend clipboard=new X11ClipboardBackend()) {
            ClipboardBackend.ImageData priorImage=null;String priorText=null;
            try{priorImage=clipboard.readImage();}catch(Exception ignored){}
            if(priorImage==null)try{priorText=clipboard.readText();}catch(Exception ignored){}
            try {
                String marker="FloatClip-Linux-X11-QA-"+UUID.randomUUID();
                clipboard.writeText(marker);Thread.sleep(80);
                String text=clipboard.readText();if(!marker.equals(text))throw new IOException("X11 text clipboard round-trip failed");

                BufferedImage source=new BufferedImage(9,7,BufferedImage.TYPE_INT_ARGB);
                for(int y=0;y<source.getHeight();y++)for(int x=0;x<source.getWidth();x++)source.setRGB(x,y,0xff000000|((x*31)<<16)|((y*37)<<8)|0x5a);
                ByteArrayOutputStream encoded=new ByteArrayOutputStream();if(!ImageIO.write(source,"png",encoded))throw new IOException("PNG encoder unavailable");
                ClipboardBackend.ImageData expected=new ClipboardBackend.ImageData(encoded.toByteArray(),9,7);
                clipboard.writeImage(expected);Thread.sleep(80);
                ClipboardBackend.ImageData actual=clipboard.readImage();if(actual==null||actual.width!=9||actual.height!=7)throw new IOException("X11 image clipboard dimensions failed");
                BufferedImage decoded=ImageIO.read(new ByteArrayInputStream(actual.png));if(decoded==null||decoded.getRGB(4,3)!=source.getRGB(4,3))throw new IOException("X11 image clipboard pixel failed");
                System.out.println("PASS physical X11 clipboard: text + PNG read/write; prior clipboard will be restored");
            } finally {
                try{if(priorImage!=null)clipboard.writeImage(priorImage);else if(priorText!=null)clipboard.writeText(priorText);}catch(Exception e){System.err.println("WARNING: prior clipboard restore failed: "+e.getMessage());}
            }
        }
    }
}
