package com.goreecloud.ai.preview;

/**
 * Something given along with one message: a picture, or the words of a file. The chat keeps this short
 * description. What it holds is encrypted beside the chat in [ChatFiles].
 */
final class Attachment {
    static final String PICTURE = "picture";
    /** The most one message carries, and the largest picture after it was made smaller on this phone. */
    static final int MAX = 6, MAX_PICTURE_BYTES = 1_500_000, LONG_SIDE = 1_568;
    final String id, name, kind;
    final int bytes, width, height;

    Attachment(String id, String name, String kind, int bytes, int width, int height) {
        if (id == null || !id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid attachment");
        this.id = id;
        this.name = ProjectFiles.name(name);
        boolean picture = PICTURE.equals(kind);
        this.kind = picture ? kind : ProjectFiles.kind(kind);
        if (bytes < 1 || bytes > (picture ? MAX_PICTURE_BYTES : OpenRouterRequest.MAX_SOURCE_BYTES))
            throw new IllegalArgumentException("Invalid attachment size");
        if (picture ? width < 1 || height < 1 || width > LONG_SIDE || height > LONG_SIDE : width != 0 || height != 0)
            throw new IllegalArgumentException("Invalid picture size");
        this.bytes = bytes; this.width = width; this.height = height;
    }

    static Attachment picture(String name, byte[] jpeg, int width, int height) {
        if (!jpeg(jpeg)) throw new IllegalArgumentException("Not a JPEG picture");
        return new Attachment(ChatLibrary.newId(), name, PICTURE, jpeg.length, width, height);
    }

    static Attachment words(String name, String kind, String text) {
        return new Attachment(ChatLibrary.newId(), name, kind, OpenRouterHistory.size(text), 0, 0);
    }

    boolean isPicture() { return PICTURE.equals(kind); }

    /** True when these bytes are what this description says. */
    boolean fits(byte[] content) { return content != null && content.length == bytes && (!isPicture() || jpeg(content)); }

    String size() {
        if (isPicture()) return "Picture";
        int pages = ProjectFiles.pagesFor(bytes);
        return pages == 1 ? "1 page" : pages + " pages";
    }

    private static boolean jpeg(byte[] b) { return b.length > 4 && (b[0] & 255) == 0xFF && (b[1] & 255) == 0xD8 && (b[2] & 255) == 0xFF; }
}
