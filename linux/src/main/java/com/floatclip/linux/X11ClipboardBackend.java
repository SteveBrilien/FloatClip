package com.floatclip.linux;

import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;

/** X11/AWT clipboard backend. A short polling fallback remains for same-flavor changes. */
public final class X11ClipboardBackend implements ClipboardBackend {
    private final Clipboard clipboard;
    public X11ClipboardBackend() {
        if(GraphicsEnvironment.isHeadless())throw new IllegalStateException("X11 DISPLAY is required");
        clipboard=Toolkit.getDefaultToolkit().getSystemClipboard();
    }
    public String readText() throws Exception {
        Transferable value=clipboard.getContents(null);
        if(value==null||!value.isDataFlavorSupported(DataFlavor.stringFlavor))return null;
        Object text=value.getTransferData(DataFlavor.stringFlavor);
        return text instanceof String?(String)text:null;
    }
    public ImageData readImage() throws Exception {
        Transferable value=clipboard.getContents(null);
        if(value==null||!value.isDataFlavorSupported(DataFlavor.imageFlavor))return null;
        Object raw=value.getTransferData(DataFlavor.imageFlavor);
        if(!(raw instanceof Image image))return null;
        int width=image.getWidth(null),height=image.getHeight(null);
        if(width<1||height<1||width>16384||height>16384||(long)width*height>64_000_000L)return null;
        BufferedImage buffered=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics=buffered.createGraphics();try{graphics.drawImage(image,0,0,null);}finally{graphics.dispose();}
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(Math.min(1024*1024,width*height));
        if(!ImageIO.write(buffered,"png",bytes)||bytes.size()>8*1024*1024)return null;
        return new ImageData(bytes.toByteArray(),width,height);
    }
    public void writeText(String value){clipboard.setContents(new StringSelection(value),null);}
    public void writeImage(ImageData value)throws Exception {
        final BufferedImage image=ImageIO.read(new ByteArrayInputStream(value.png));
        if(image==null||image.getWidth()!=value.width||image.getHeight()!=value.height)throw new IOException("Invalid PNG clipboard image");
        clipboard.setContents(new Transferable(){
            public DataFlavor[] getTransferDataFlavors(){return new DataFlavor[]{DataFlavor.imageFlavor};}
            public boolean isDataFlavorSupported(DataFlavor flavor){return DataFlavor.imageFlavor.equals(flavor);}
            public Object getTransferData(DataFlavor flavor)throws UnsupportedFlavorException{if(!isDataFlavorSupported(flavor))throw new UnsupportedFlavorException(flavor);return image;}
        },null);
    }
}
