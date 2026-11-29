package com.neocinema.sync;

/**
 * OpenAL EFX acoustic room & crossover DSP preset on a Cinema AV Amplifier.
 */
public enum DspPreset {
    CINEMA_HALL("影院巨幕厅", 1.95f, 0.34f, 1.0f, 1.0f),
    LIVE_ARENA("演唱会现场", 3.20f, 0.48f, 1.10f, 0.95f),
    DIRECT("原音直通", 0.0f, 0.0f, 1.0f, 1.0f),
    NIGHT_MODE("夜间防扰", 1.15f, 0.18f, 0.45f, 1.30f);

    private final String label;
    private final float reverbDecaySec;
    private final float reverbSendGain;
    private final float subMultiplier;
    private final float vocalMultiplier;

    DspPreset(String label, float reverbDecaySec, float reverbSendGain, float subMultiplier, float vocalMultiplier) {
        this.label = label;
        this.reverbDecaySec = reverbDecaySec;
        this.reverbSendGain = reverbSendGain;
        this.subMultiplier = subMultiplier;
        this.vocalMultiplier = vocalMultiplier;
    }

    public String label() {
        return label;
    }

    public float reverbDecaySec() {
        return reverbDecaySec;
    }

    public float reverbSendGain() {
        return reverbSendGain;
    }

    public float subMultiplier() {
        return subMultiplier;
    }

    public float vocalMultiplier() {
        return vocalMultiplier;
    }

    public DspPreset next() {
        DspPreset[] vals = values();
        return vals[(this.ordinal() + 1) % vals.length];
    }

    public static DspPreset fromName(String raw) {
        if (raw != null) {
            for (DspPreset p : values()) {
                if (p.name().equalsIgnoreCase(raw)) {
                    return p;
                }
            }
        }
        return CINEMA_HALL;
    }
}
