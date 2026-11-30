package com.neocinema.block;

import com.neocinema.registry.ModRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public final class CinemaProjectorBlockEntity extends BlockEntity {
    private static final String SCREEN_POS = "ScreenPos";
    @Nullable
    private BlockPos screenPos;

    public CinemaProjectorBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistries.CINEMA_PROJECTOR_BE.get(), pos, state);
    }

    @Nullable
    public BlockPos getScreenPos() {
        return screenPos;
    }

    public void bindToScreen(BlockPos screenPos) {
        this.screenPos = screenPos.immutable();
        setChanged();
        if (level != null) {
            BlockState state = getBlockState();
            level.sendBlockUpdated(worldPosition, state, state, Block.UPDATE_CLIENTS);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (screenPos != null) {
            tag.putLong(SCREEN_POS, screenPos.asLong());
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        screenPos = tag.contains(SCREEN_POS, Tag.TAG_LONG) ? BlockPos.of(tag.getLong(SCREEN_POS)) : null;
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
