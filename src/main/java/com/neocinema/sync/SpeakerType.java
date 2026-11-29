package com.neocinema.sync;

/**
 * Physical speaker cabinet type in a simulated cinema audio rig.
 */
public enum SpeakerType {
    MAIN_TOWER("落地主音箱"),
    SURROUND_WALL("中置/环绕箱"),
    SUBWOOFER("重低音炮");

    private final String displayName;

    SpeakerType(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public static SpeakerType fromName(String raw) {
        if (raw != null) {
            for (SpeakerType t : values()) {
                if (t.name().equalsIgnoreCase(raw)) {
                    return t;
                }
            }
        }
        return SURROUND_WALL;
    }
}
