package com.neocinema.config;

public enum DanmakuFontSize {
    SMALL(0.8F, "small"),
    MEDIUM(1.0F, "medium"),
    LARGE(1.25F, "large"),
    EXTRA_LARGE(1.5F, "extra_large");

    private final float scale;
    private final String translationKey;

    DanmakuFontSize(float scale, String name) {
        this.scale = scale;
        this.translationKey = "gui.neocinema.danmaku.size." + name;
    }

    public float scale() {
        return scale;
    }

    public String translationKey() {
        return translationKey;
    }

    public DanmakuFontSize next() {
        DanmakuFontSize[] sizes = values();
        return sizes[(ordinal() + 1) % sizes.length];
    }
}
