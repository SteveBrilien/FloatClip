package com.floatclip.linux;

import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.*;

/** Prototype X11 backend: samples text; does not capture rapid intermediate selections. */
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
    public void writeText(String value){clipboard.setContents(new StringSelection(value),null);}
}
