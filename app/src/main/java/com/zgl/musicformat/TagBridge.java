package com.zgl.musicformat;

import java.io.IOException;
import android.graphics.BitmapFactory;

/** TagLib handles format-native text properties and embedded artwork. */
public final class TagBridge {
    static { System.loadLibrary("tagbridge"); }
    private TagBridge() {}
    /** Copies and reads back tags. Common-field/artwork loss is an error. */
    public static String copyTags(String sourcePath, String targetPath) throws IOException {
        try {
            String warnings = copyTagsNative(sourcePath, targetPath);
            return warnings == null || warnings.isEmpty() ? "" : "部分格式专属标签无法完整映射，请保留源文件：\n" + warnings;
        } catch (IOException error) {
            throw new IOException("标签或封面未能完整保留，已停止保存此文件：" + error.getMessage(), error);
        }
    }
    private static native String copyTagsNative(String sourcePath, String targetPath) throws IOException;
    // APEv2 stores image bytes without MIME. Use Android's image decoder to
    // identify them before writing FLAC picture blocks or MP4 covr atoms.
    @SuppressWarnings("unused") // Called from the native metadata bridge.
    private static String detectPictureMime(byte[] data) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        return options.outMimeType;
    }
    /** Read-only diagnostics; useful for checking conversions without modifying originals. */
    public static native String snapshotJson(String path) throws IOException;

    /** Full snapshot from a borrowed read-only seekable descriptor; caller retains ownership and offset. */
    public static native String snapshotJsonFd(int fileDescriptor) throws IOException;

    /** Fast, read-only library fields from a borrowed seekable SAF descriptor. No full-file copy. */
    public static native String libraryFields(int fileDescriptor) throws IOException;

    /** Read the existing front cover from a borrowed descriptor, without copying or editing audio. */
    public static native byte[] embeddedPicture(int fileDescriptor, int maxBytes) throws IOException;

    /** Edits a private same-format copy, verifies preserved properties and artwork on read-back. */
    public static native void applyFields(String path, String[] keys, String[] values,
                                          byte[] cover, String coverMime) throws IOException;
    /** Remove only stale automatic lyrics from a private copy; all other tags/artwork are verified. */
    public static native void removeLyrics(String path) throws IOException;
}
