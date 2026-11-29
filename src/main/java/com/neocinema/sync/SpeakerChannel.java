package com.neocinema.sync;

/**
 * Audio channel routing mode for Cinema Speakers (Main L/R, Center Vocal C, Surround SL/SR, Subwoofer LFE).
 */
public enum SpeakerChannel {
    LEFT("左声道 (L)", "§b左声道 (L)", 0xFF44CCFF),
    RIGHT("右声道 (R)", "§d右声道 (R)", 0xFFFF66DD),
    CENTER("中置人声 (C)", "§a中置人声 (C)", 0xFF55FF99),
    SURROUND("环绕混合 (M)", "§e环绕混合 (M)", 0xFFFFDD55),
    SUBWOOFER("超低音 (SUB)", "§c超低音 (SUB)", 0xFFFF5544);

    private final String plainLabel;
    private final String coloredLabel;
    private final int lineArgb;

    SpeakerChannel(String plainLabel, String coloredLabel, int lineArgb) {
        this.plainLabel = plainLabel;
        this.coloredLabel = coloredLabel;
        this.lineArgb = lineArgb;
    }

    public String plainLabel() {
        return plainLabel;
    }

    public String coloredLabel() {
        return coloredLabel;
    }

    public int lineArgb() {
        return lineArgb;
    }

    public SpeakerChannel nextForType(SpeakerType type) {
        if (type == SpeakerType.SUBWOOFER) {
            return SUBWOOFER;
        }
        if (type == SpeakerType.MAIN_TOWER) {
            return this == LEFT ? RIGHT : LEFT;
        }
        // SURROUND_WALL cycles: CENTER -> LEFT (SL) -> RIGHT (SR) -> SURROUND (M)
        return switch (this) {
            case CENTER -> LEFT;
            case LEFT -> RIGHT;
            case RIGHT -> SURROUND;
            default -> CENTER;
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
