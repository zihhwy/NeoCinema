package com.neocinema.sync;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

/**
 * Synchronized AV Amplifier DSP & crossover configuration attached to a Cinema Screen.
 */
public record AmplifierProfile(
        boolean active,
        @Nullable BlockPos amplifierPos,
        float masterGain,
        float subwooferGain,
        float centerVocalGain,
        DspPreset dspPreset
) {
    public static AmplifierProfile none() {
        return new AmplifierProfile(false, null, 1.0f, 1.25f, 1.15f, DspPreset.CINEMA_HALL);
    }

    public AmplifierProfile {
        masterGain = Mth.clamp(masterGain, 0.0f, 2.0f);
        subwooferGain = Mth.clamp(subwooferGain, 0.0f, 2.0f);
        centerVocalGain = Mth.clamp(centerVocalGain, 0.5f, 2.0f);
        if (dspPreset == null) {
            dspPreset = DspPreset.CINEMA_HALL;
        }
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("Active", active && amplifierPos != null);
        if (amplifierPos != null) {
            tag.putInt("AmpX", amplifierPos.getX());
            tag.putInt("AmpY", amplifierPos.getY());
            tag.putInt("AmpZ", amplifierPos.getZ());
        }
        tag.putFloat("MasterGain", masterGain);
        tag.putFloat("SubwooferGain", subwooferGain);
        tag.putFloat("CenterVocalGain", centerVocalGain);
        tag.putString("DspPreset", dspPreset.name());
        return tag;
    }

    public static AmplifierProfile fromNbt(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return none();
        }
        boolean act = tag.getBoolean("Active");
        BlockPos pos = tag.contains("AmpX")
                ? new BlockPos(tag.getInt("AmpX"), tag.getInt("AmpY"), tag.getInt("AmpZ"))
                : null;
        float mg = tag.contains("MasterGain") ? tag.getFloat("MasterGain") : 1.0f;
        float sg = tag.contains("SubwooferGain") ? tag.getFloat("SubwooferGain") : 1.25f;
        float cg = tag.contains("CenterVocalGain") ? tag.getFloat("CenterVocalGain") : 1.15f;
        DspPreset dsp = DspPreset.fromName(tag.getString("DspPreset"));
        return new AmplifierProfile(act && pos != null, pos, mg, sg, cg, dsp);
    }

    public void encode(FriendlyByteBuf buf) {
        boolean valid = active && amplifierPos != null;
        buf.writeBoolean(valid);
        if (valid) {
            buf.writeBlockPos(amplifierPos);
        }
        buf.writeFloat(masterGain);
        buf.writeFloat(subwooferGain);
        buf.writeFloat(centerVocalGain);
        buf.writeEnum(dspPreset);
    }

    public static AmplifierProfile decode(FriendlyByteBuf buf) {
        boolean act = buf.readBoolean();
        BlockPos pos = act ? buf.readBlockPos() : null;
        float mg = buf.readFloat();
        float sg = buf.readFloat();
        float cg = buf.readFloat();
        DspPreset dsp = buf.readEnum(DspPreset.class);
        return new AmplifierProfile(act, pos, mg, sg, cg, dsp);
    }
}
