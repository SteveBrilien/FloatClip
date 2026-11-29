package com.floatclip.linux;

/** No display APIs in the sync core; null means non-text/no clipboard. */
public interface ClipboardBackend extends AutoCloseable {
    String readText() throws Exception;
    void writeText(String value) throws Exception;
    default void close() throws Exception {}
}
