package com.neocinema.block;

import com.neocinema.registry.ModRegistries;
import com.neocinema.sync.AmplifierProfile;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.DspPreset;
import com.neocinema.sync.SpeakerBinding;
import com.neocinema.sync.SpeakerChannel;
import com.neocinema.sync.SpeakerType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Server-authoritative BlockEntity for the Cinema AV Amplifier / DSP Receiver (影院AV功放主机).
 * Manages connected Main Towers, Center/Surround Monitors, and LFE Subwoofers, and syncs its DSP profile
 * (Master Gain, Subwoofer Crossover Gain, Center Vocal Clarity, Hall Reverb Preset) to its linked Cinema Screen.
 */
public class CinemaAmplifierBlockEntity extends BlockEntity {
    @Nullable
    private BlockPos boundScreenPos = null;
    private float masterGain = 1.0f;
    private float subwooferGain = 1.25f;
    private float centerVocalGain = 1.15f;
    private DspPreset dspPreset = DspPreset.CINEMA_HALL;
    private final List<SpeakerBinding> speakers = new ArrayList<>();

    public CinemaAmplifierBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistries.CINEMA_AMPLIFIER_BE.get(), pos, state);
    }

    @Nullable
    public BlockPos getBoundScreenPos() {
        return boundScreenPos;
    }

    public List<SpeakerBinding> getSpeakers() {
        return Collections.unmodifiableList(speakers);
    }

    public AmplifierProfile buildProfile() {
        return new AmplifierProfile(true, this.worldPosition.immutable(),
                masterGain, subwooferGain, centerVocalGain, dspPreset);
    }

    public void linkToScreen(@Nullable BlockPos newScreenPos) {
        if (this.level instanceof ServerLevel serverLevel) {
            if (this.boundScreenPos != null && !this.boundScreenPos.equals(newScreenPos)
                    && serverLevel.isLoaded(this.boundScreenPos)
                    && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity oldScreen) {
                oldScreen.detachAmplifier(this.worldPosition);
            }
            this.boundScreenPos = newScreenPos == null ? null : newScreenPos.immutable();
            markDirtyAndPush(serverLevel);
        } else {
            this.boundScreenPos = newScreenPos == null ? null : newScreenPos.immutable();
            this.setChanged();
        }
    }

    public void updateParameters(float master, float sub, float vocal, DspPreset preset) {
        this.masterGain = Mth.clamp(master, 0.0f, 2.0f);
        this.subwooferGain = Mth.clamp(sub, 0.0f, 2.0f);
        this.centerVocalGain = Mth.clamp(vocal, 0.5f, 2.0f);
        this.dspPreset = preset == null ? DspPreset.CINEMA_HALL : preset;
        if (this.level instanceof ServerLevel serverLevel) {
            markDirtyAndPush(serverLevel);
        } else {
            this.setChanged();
        }
    }

    public void upsertSpeaker(BlockPos spPos, SpeakerType type, SpeakerChannel channel) {
        if (spPos == null || type == null || channel == null) return;
        SpeakerChannel normalized = (type == SpeakerType.SUBWOOFER) ? SpeakerChannel.SUBWOOFER : channel;
        boolean found = false;
        for (int i = 0; i < speakers.size(); i++) {
            if (speakers.get(i).pos().equals(spPos)) {
                speakers.set(i, new SpeakerBinding(spPos.immutable(), type, normalized));
                found = true;
                break;
            }
        }
        if (!found && speakers.size() < CinemaPlaybackState.MAX_SPEAKERS) {
            speakers.add(new SpeakerBinding(spPos.immutable(), type, normalized));
        }
        if (this.level instanceof ServerLevel serverLevel) {
            markDirtyAndPush(serverLevel);
        } else {
            this.setChanged();
        }
    }

    public void removeSpeaker(BlockPos spPos) {
        if (spPos == null) return;
        if (speakers.removeIf(sb -> sb.pos().equals(spPos))) {
            if (this.level instanceof ServerLevel serverLevel) {
                markDirtyAndPush(serverLevel);
            } else {
                this.setChanged();
            }
        }
    }

    public void notifyRemoved() {
        if (this.level instanceof ServerLevel serverLevel && this.boundScreenPos != null
                && serverLevel.isLoaded(this.boundScreenPos)
                && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity screenBe) {
            screenBe.detachAmplifier(this.worldPosition);
        }
    }

    public void markDirtyAndPush(ServerLevel serverLevel) {
        this.setChanged();
        serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);
        if (this.boundScreenPos != null && serverLevel.isLoaded(this.boundScreenPos)
                && serverLevel.getBlockEntity(this.boundScreenPos) instanceof CinemaScreenBlockEntity screenBe) {
            screenBe.updateAmplifierAndSpeakers(buildProfile(), new ArrayList<>(this.speakers));
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (boundScreenPos != null) {
            tag.putBoolean("HasScreen", true);
            tag.putInt("ScreenX", boundScreenPos.getX());
            tag.putInt("ScreenY", boundScreenPos.getY());
            tag.putInt("ScreenZ", boundScreenPos.getZ());
        } else {
            tag.putBoolean("HasScreen", false);
        }
        tag.putFloat("MasterGain", masterGain);
        tag.putFloat("SubwooferGain", subwooferGain);
        tag.putFloat("CenterVocalGain", centerVocalGain);
        tag.putString("DspPreset", dspPreset.name());
        ListTag list = new ListTag();
        for (SpeakerBinding sb : speakers) {
            list.add(sb.toNbt());
        }
        tag.put("Speakers", list);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.getBoolean("HasScreen")) {
            boundScreenPos = new BlockPos(tag.getInt("ScreenX"), tag.getInt("ScreenY"), tag.getInt("ScreenZ"));
        } else {
            boundScreenPos = null;
        }
        masterGain = tag.contains("MasterGain") ? Mth.clamp(tag.getFloat("MasterGain"), 0.0f, 2.0f) : 1.0f;
        subwooferGain = tag.contains("SubwooferGain") ? Mth.clamp(tag.getFloat("SubwooferGain"), 0.0f, 2.0f) : 1.25f;
        centerVocalGain = tag.contains("CenterVocalGain") ? Mth.clamp(tag.getFloat("CenterVocalGain"), 0.5f, 2.0f) : 1.15f;
        dspPreset = DspPreset.fromName(tag.getString("DspPreset"));
        speakers.clear();
        if (tag.contains("Speakers", Tag.TAG_LIST)) {
            ListTag list = tag.getList("Speakers", Tag.TAG_COMPOUND);
            int max = Math.min(list.size(), CinemaPlaybackState.MAX_SPEAKERS);
            for (int i = 0; i < max; i++) {
                speakers.add(SpeakerBinding.fromNbt(list.getCompound(i)));
            }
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
