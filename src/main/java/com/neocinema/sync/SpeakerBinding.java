package com.neocinema.sync;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Immutable binding entry linking a CinemaSpeakerBlock position and channel mode to a CinemaScreenBlockEntity.
 */
public record SpeakerBinding(BlockPos pos, SpeakerChannel channel) {
    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("X", pos.getX());
        tag.putInt("Y", pos.getY());
        tag.putInt("Z", pos.getZ());
        tag.putString("Channel", channel.name());
        return tag;
    }

    public static SpeakerBinding fromNbt(CompoundTag tag) {
        BlockPos p = new BlockPos(tag.getInt("X"), tag.getInt("Y"), tag.getInt("Z"));
        SpeakerChannel ch = SpeakerChannel.fromName(tag.getString("Channel"));
        return new SpeakerBinding(p, ch);
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeEnum(channel);
    }

    public static SpeakerBinding decode(FriendlyByteBuf buf) {
        return new SpeakerBinding(buf.readBlockPos(), buf.readEnum(SpeakerChannel.class));
    }
}
