package com.neocinema.sync;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Immutable binding entry linking a speaker position, hardware cabinet type, and channel to a screen/amplifier.
 */
public record SpeakerBinding(BlockPos pos, SpeakerType type, SpeakerChannel channel) {
    public SpeakerBinding(BlockPos pos, SpeakerChannel channel) {
        this(pos, SpeakerType.SURROUND_WALL, channel);
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("X", pos.getX());
        tag.putInt("Y", pos.getY());
        tag.putInt("Z", pos.getZ());
        tag.putString("Type", type.name());
        tag.putString("Channel", channel.name());
        return tag;
    }

    public static SpeakerBinding fromNbt(CompoundTag tag) {
        BlockPos p = new BlockPos(tag.getInt("X"), tag.getInt("Y"), tag.getInt("Z"));
        SpeakerType t = SpeakerType.fromName(tag.getString("Type"));
        SpeakerChannel ch = SpeakerChannel.fromName(tag.getString("Channel"));
        if (t == SpeakerType.SUBWOOFER) {
            ch = SpeakerChannel.SUBWOOFER;
        }
        return new SpeakerBinding(p, t, ch);
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeEnum(type);
        buf.writeEnum(channel);
    }

    public static SpeakerBinding decode(FriendlyByteBuf buf) {
        return new SpeakerBinding(
                buf.readBlockPos(),
                buf.readEnum(SpeakerType.class),
                buf.readEnum(SpeakerChannel.class)
        );
    }
}
