package com.neocinema.block;

import com.neocinema.registry.ModRegistries;
import com.neocinema.sync.SpeakerChannel;
import com.neocinema.sync.SpeakerType;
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
 * BlockEntity shared by all 3 Cinema Speaker hardware types (Main Tower, Center/Surround Monitor, LFE Subwoofer).
 * Can wire into a CinemaAmplifierBlockEntity (preferred simulated rig) or directly to a CinemaScreenBlockEntity.
 */
public class CinemaSpeakerBlockEntity extends BlockEntity {
    @Nullable
    private BlockPos boundAmplifierPos = null;
    @Nullable
    private BlockPos boundScreenPos = null;
    private SpeakerChannel channel = SpeakerChannel.SURROUND;

    public CinemaSpeakerBlockEntity(BlockPos pos, BlockState blockState) {
        super(ModRegistries.CINEMA_SPEAKER_BE.get(), pos, blockState);
        if (blockState.getBlock() instanceof CinemaSpeakerBlock sb && sb.getSpeakerType() == SpeakerType.SUBWOOFER) {
            this.channel = SpeakerChannel.SUBWOOFER;
        }
    }

    public SpeakerType getSpeakerType() {
        if (getBlockState().getBlock() instanceof CinemaSpeakerBlock sb) {
            return sb.getSpeakerType();
        }
        return SpeakerType.SURROUND_WALL;
    }

    @Nullable
    public BlockPos getBoundAmplifierPos() {
        return boundAmplifierPos;
    }

    @Nullable
    public BlockPos getBoundScreenPos() {
        return boundScreenPos;
    }

    public SpeakerChannel getChannel() {
        return getSpeakerType() == SpeakerType.SUBWOOFER ? SpeakerChannel.SUBWOOFER : channel;
    }

    public void bindToAmplifier(@Nullable BlockPos newAmpPos, SpeakerChannel newChannel) {
        SpeakerType type = getSpeakerType();
        SpeakerChannel normalized = (type == SpeakerType.SUBWOOFER)
                ? SpeakerChannel.SUBWOOFER
                : (newChannel == null ? SpeakerChannel.SURROUND : newChannel);

        if (this.level instanceof ServerLevel serverLevel) {
            detachFromCurrentTargets(serverLevel);
            this.boundAmplifierPos = newAmpPos == null ? null : newAmpPos.immutable();
            this.boundScreenPos = null;
            this.channel = normalized;
            this.setChanged();
            serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);

            if (this.boundAmplifierPos != null && serverLevel.isLoaded(this.boundAmplifierPos)
                    && serverLevel.getBlockEntity(this.boundAmplifierPos) instanceof CinemaAmplifierBlockEntity ampBe) {
                ampBe.upsertSpeaker(this.worldPosition, type, this.channel);
            }
        } else {
            this.boundAmplifierPos = newAmpPos == null ? null : newAmpPos.immutable();
            this.boundScreenPos = null;
            this.channel = normalized;
            this.setChanged();
        }
    }

    public void bindToScreen(@Nullable BlockPos newScreenPos, SpeakerChannel newChannel) {
        SpeakerType type = getSpeakerType();
        SpeakerChannel normalized = (type == SpeakerType.SUBWOOFER)
                ? SpeakerChannel.SUBWOOFER
                : (newChannel == null ? SpeakerChannel.SURROUND : newChannel);

        if (this.level instanceof ServerLevel serverLevel) {
            detachFromCurrentTargets(serverLevel);
            this.boundAmplifierPos = null;
            this.boundScreenPos = newScreenPos == null ? null : newScreenPos.immutable();
            this.channel = normalized;
            this.setChanged();
            serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);

            if (this.boundScreenPos != null && serverLevel.isLoaded(this.boundScreenPos)
                    && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity screenBe) {
                screenBe.upsertSpeaker(this.worldPosition, type, this.channel);
            }
        } else {
            this.boundAmplifierPos = null;
            this.boundScreenPos = newScreenPos == null ? null : newScreenPos.immutable();
            this.channel = normalized;
            this.setChanged();
        }
    }

    public void disconnectAll() {
        if (this.level instanceof ServerLevel serverLevel) {
            detachFromCurrentTargets(serverLevel);
            this.boundAmplifierPos = null;
            this.boundScreenPos = null;
            this.setChanged();
            serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);
        }
    }

    public SpeakerChannel cycleChannel() {
        SpeakerType type = getSpeakerType();
        SpeakerChannel next = getChannel().nextForType(type);
        if (this.boundAmplifierPos != null) {
            bindToAmplifier(this.boundAmplifierPos, next);
        } else {
            bindToScreen(this.boundScreenPos, next);
        }
        return next;
    }

    public void notifyRemoved() {
        if (this.level instanceof ServerLevel serverLevel) {
            detachFromCurrentTargets(serverLevel);
        }
    }

    private void detachFromCurrentTargets(ServerLevel serverLevel) {
        if (this.boundAmplifierPos != null && serverLevel.isLoaded(this.boundAmplifierPos)
                && serverLevel.getBlockEntity(this.boundAmplifierPos) instanceof CinemaAmplifierBlockEntity oldAmp) {
            oldAmp.removeSpeaker(this.worldPosition);
        }
        if (this.boundScreenPos != null && serverLevel.isLoaded(this.boundScreenPos)
                && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity oldScreen) {
            oldScreen.removeSpeaker(this.worldPosition);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("Channel", getChannel().name());
        if (this.boundAmplifierPos != null) {
            tag.putBoolean("HasAmp", true);
            tag.putInt("AmpX", this.boundAmplifierPos.getX());
            tag.putInt("AmpY", this.boundAmplifierPos.getY());
            tag.putInt("AmpZ", this.boundAmplifierPos.getZ());
        } else {
            tag.putBoolean("HasAmp", false);
        }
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
        if (tag.getBoolean("HasAmp")) {
            this.boundAmplifierPos = new BlockPos(tag.getInt("AmpX"), tag.getInt("AmpY"), tag.getInt("AmpZ"));
        } else {
            this.boundAmplifierPos = null;
        }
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
