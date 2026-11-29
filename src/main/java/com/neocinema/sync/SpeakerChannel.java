package com.neocinema.sync;

/**
 * Audio channel routing mode for an individual Cinema Speaker block.
 */
public enum SpeakerChannel {
    LEFT("左声道 (L)", "§b左声道 (L)"),
    RIGHT("右声道 (R)", "§d右声道 (R)"),
    SURROUND("环绕混合 (M)", "§a环绕混合 (M)");

    private final String plainLabel;
    private final String coloredLabel;

    SpeakerChannel(String plainLabel, String coloredLabel) {
        this.plainLabel = plainLabel;
        this.coloredLabel = coloredLabel;
    }

    public String plainLabel() {
        return plainLabel;
    }

    public String coloredLabel() {
        return coloredLabel;
    }

    public SpeakerChannel next() {
        return switch (this) {
            case LEFT -> RIGHT;
            case RIGHT -> SURROUND;
            case SURROUND -> LEFT;
        };
    }

    public static SpeakerChannel fromName(String raw) {
        if (raw != null) {
            for (SpeakerChannel ch : values()) {
                if (ch.name().equalsIgnoreCase(raw)) {
                    return ch;
                }
            }
        }
        return SURROUND;
    }
}
