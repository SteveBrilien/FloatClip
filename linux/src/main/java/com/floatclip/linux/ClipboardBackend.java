package com.floatclip.linux;

import java.util.Arrays;

/** Platform clipboard boundary. Sync/protocol code has no dependency on AWT/X11. */
public interface ClipboardBackend extends AutoCloseable {
    final class ImageData {
        public final byte[] png; public final int width,height;
        public ImageData(byte[] png,int width,int height) {
            if(png==null||png.length<33||width<1||height<1)throw new IllegalArgumentException("Invalid clipboard image");
            this.png=png.clone();this.width=width;this.height=height;
        }
        public ImageData copy(){return new ImageData(png,width,height);}
        @Override public boolean equals(Object value){return value instanceof ImageData other&&width==other.width&&height==other.height&&Arrays.equals(png,other.png);}
        @Override public int hashCode(){return 31*(31*width+height)+Arrays.hashCode(png);}
    }
    String readText() throws Exception;
    void writeText(String value) throws Exception;
    default ImageData readImage() throws Exception { return null; }
    default void writeImage(ImageData value) throws Exception { throw new UnsupportedOperationException("Image clipboard unavailable"); }
    default void close() throws Exception {}
}
