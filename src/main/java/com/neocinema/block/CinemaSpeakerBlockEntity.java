package com.neocinema.block;

import com.neocinema.registry.ModRegistries;
import com.neocinema.sync.SpeakerChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Stores a Cinema Speaker's paired screen controller coordinates and audio channel (LEFT / RIGHT / SURROUND).
 */
public class CinemaSpeakerBlockEntity extends BlockEntity {
    @Nullable
    private BlockPos boundScreenPos = null;
    private SpeakerChannel channel = SpeakerChannel.SURROUND;

    public CinemaSpeakerBlockEntity(BlockPos pos, BlockState blockState) {
        super(ModRegistries.CINEMA_SPEAKER_BE.get(), pos, blockState);
    }

    @Nullable
    public BlockPos getBoundScreenPos() {
        return boundScreenPos;
    }

    public SpeakerChannel getChannel() {
        return channel;
    }

    public void bindToScreen(@Nullable BlockPos newScreenPos, SpeakerChannel newChannel) {
        if (this.level instanceof ServerLevel serverLevel) {
            if (this.boundScreenPos != null && !this.boundScreenPos.equals(newScreenPos)
                    && serverLevel.isLoaded(this.boundScreenPos)
                    && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity oldScreen) {
                oldScreen.removeSpeaker(this.worldPosition);
            }
            this.boundScreenPos = newScreenPos == null ? null : newScreenPos.immutable();
            this.channel = newChannel == null ? SpeakerChannel.SURROUND : newChannel;
            this.setChanged();
            serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);

            if (this.boundScreenPos != null && serverLevel.isLoaded(this.boundScreenPos)
                    && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity screenBe) {
                screenBe.upsertSpeaker(this.worldPosition, this.channel);
            }
        } else {
            this.boundScreenPos = newScreenPos == null ? null : newScreenPos.immutable();
            this.channel = newChannel == null ? SpeakerChannel.SURROUND : newChannel;
            this.setChanged();
        }
    }

    public SpeakerChannel cycleChannel() {
        SpeakerChannel next = this.channel.next();
        bindToScreen(this.boundScreenPos, next);
        return next;
    }

    public void notifyRemoved() {
        if (this.level instanceof ServerLevel serverLevel && this.boundScreenPos != null
                && serverLevel.isLoaded(this.boundScreenPos)
                && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity screenBe) {
            screenBe.removeSpeaker(this.worldPosition);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("Channel", this.channel.name());
        if (this.boundScreenPos != null) {
            tag.putBoolean("HasScreen", true);
            tag.putInt("ScreenX", this.boundScreenPos.getX());
            tag.putInt("ScreenY", this.boundScreenPos.getY());
            tag.putInt("ScreenZ", this.boundScreenPos.getZ());
        } else {
            tag.putBoolean("HasScreen", false);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        this.channel = SpeakerChannel.fromName(tag.getString("Channel"));
        if (tag.getBoolean("HasScreen")) {
            this.boundScreenPos = new BlockPos(tag.getInt("ScreenX"), tag.getInt("ScreenY"), tag.getInt("ScreenZ"));
        } else {
            this.boundScreenPos = null;
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        saveAdditional(tag, registries);
        return tag;
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
