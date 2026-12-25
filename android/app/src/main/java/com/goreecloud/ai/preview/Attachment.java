package com.goreecloud.ai.preview;

/**
 * Something given along with one message: a picture, a sound, a video, or the words of a file. The chat keeps this
 * short description. What it holds is encrypted beside the chat in [ChatFiles].
 */
final class Attachment {
    static final String PICTURE = "picture", SOUND = "sound", VIDEO = "video";
    /** The most one message carries, and the largest picture after it was made smaller on this phone. */
    static final int MAX = 6, MAX_PICTURE_BYTES = 1_500_000, LONG_SIDE = 1_568;
    /** Sounds are kept as plain 16 kHz speech quality, videos small enough to send in one piece. */
    static final int MAX_SOUND_SECONDS = 180, MAX_SOUND_BYTES = Wav.HEADER + Wav.RATE * 2 * MAX_SOUND_SECONDS;
    static final int MAX_VIDEO_SECONDS = 60, MAX_VIDEO_BYTES = 6_000_000;
    static final int MAX_BYTES = Math.max(MAX_SOUND_BYTES, Math.max(MAX_VIDEO_BYTES, Math.max(MAX_PICTURE_BYTES, OpenRouterRequest.MAX_SOURCE_BYTES)));
    final String id, name, kind;
    /** Pictures: their size in pixels. Sounds: seconds and 0. Videos: seconds, and how wide they are for every 100 of height. */
    final int bytes, width, height;

    Attachment(String id, String name, String kind, int bytes, int width, int height) {
        if (id == null || !id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid attachment");
        this.id = id;
        this.name = ProjectFiles.name(name);
        boolean picture = PICTURE.equals(kind), sound = SOUND.equals(kind), video = VIDEO.equals(kind);
        this.kind = picture || sound || video ? kind : ProjectFiles.kind(kind);
        if (bytes < 1 || bytes > (picture ? MAX_PICTURE_BYTES : sound ? MAX_SOUND_BYTES : video ? MAX_VIDEO_BYTES : OpenRouterRequest.MAX_SOURCE_BYTES))
            throw new IllegalArgumentException("Invalid attachment size");
        boolean good = picture ? width >= 1 && height >= 1 && width <= LONG_SIDE && height <= LONG_SIDE
                : sound ? width >= 1 && width <= MAX_SOUND_SECONDS && height == 0
                : video ? width >= 1 && width <= MAX_VIDEO_SECONDS + 1 && height >= 20 && height <= 500 : width == 0 && height == 0;
        if (!good) throw new IllegalArgumentException("Invalid attachment shape");
        this.bytes = bytes; this.width = width; this.height = height;
    }

    static Attachment picture(String name, byte[] jpeg, int width, int height) {
        if (!jpeg(jpeg)) throw new IllegalArgumentException("Not a JPEG picture");
        return new Attachment(ChatLibrary.newId(), name, PICTURE, jpeg.length, width, height);
    }

    static Attachment words(String name, String kind, String text) {
        return new Attachment(ChatLibrary.newId(), name, kind, OpenRouterHistory.size(text), 0, 0);
    }

    static Attachment sound(String name, byte[] wav) {
        if (!Wav.valid(wav)) throw new IllegalArgumentException("Not a sound");
        return new Attachment(ChatLibrary.newId(), name, SOUND, wav.length, Math.max(1, Math.round(Wav.seconds(wav))), 0);
    }

    static Attachment video(String name, byte[] mp4, float seconds, int width, int height) {
        if (!mp4(mp4)) throw new IllegalArgumentException("Not a video");
        return new Attachment(ChatLibrary.newId(), name, VIDEO, mp4.length, Math.max(1, Math.round(seconds)), Math.max(20, Math.min(500, Math.round(100f * width / height))));
    }

    boolean isPicture() { return PICTURE.equals(kind); }
    boolean isSound() { return SOUND.equals(kind); }
    boolean isVideo() { return VIDEO.equals(kind); }
    /** Sound or video: it lasts, and it goes along as it is instead of as words. */
    boolean isMedia() { return isSound() || isVideo(); }
    boolean isWords() { return !isPicture() && !isMedia(); }

    /** True when these bytes are what this description says. */
    boolean fits(byte[] content) {
        return content != null && content.length == bytes && (isPicture() ? jpeg(content) : isSound() ? Wav.valid(content) : !isVideo() || mp4(content));
    }

    String size() {
        if (isPicture()) return "Picture";
        if (isMedia()) return time(width);
        int pages = ProjectFiles.pagesFor(bytes);
        return pages == 1 ? "1 page" : pages + " pages";
    }

    static String time(int seconds) { return seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60; }

    private static boolean jpeg(byte[] b) { return b.length > 4 && (b[0] & 255) == 0xFF && (b[1] & 255) == 0xD8 && (b[2] & 255) == 0xFF; }
    private static boolean mp4(byte[] b) { return b.length > 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p'; }
}
