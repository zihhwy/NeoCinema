package com.neocinema.registry;

import com.neocinema.NeoCinemaMod;
import com.neocinema.block.CinemaAmplifierBlock;
import com.neocinema.block.CinemaAmplifierBlockEntity;
import com.neocinema.block.CinemaProjectorBlock;
import com.neocinema.block.CinemaProjectorBlockEntity;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.block.CinemaScreenPartBlock;
import com.neocinema.block.CinemaSpeakerBlock;
import com.neocinema.block.CinemaSpeakerBlockEntity;
import com.neocinema.item.AudioTunerItem;
import com.neocinema.item.CinemaRemoteItem;
import com.neocinema.sync.SpeakerType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModRegistries {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(NeoCinemaMod.MOD_ID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(NeoCinemaMod.MOD_ID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, NeoCinemaMod.MOD_ID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, NeoCinemaMod.MOD_ID);

    public static final DeferredBlock<CinemaScreenBlock> CINEMA_SCREEN_BLOCK = BLOCKS.register(
            "cinema_screen",
            () -> new CinemaScreenBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.5F, 6.0F)
                    .sound(SoundType.METAL)
                    .noOcclusion()
                    .lightLevel(state -> 4))
    );

    public static final DeferredBlock<CinemaProjectorBlock> CINEMA_PROJECTOR_BLOCK = BLOCKS.register(
            "cinema_projector",
            () -> new CinemaProjectorBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.5F, 6.0F)
                    .sound(SoundType.METAL)
                    .noOcclusion())
    );

    public static final DeferredBlock<CinemaScreenPartBlock> CINEMA_SCREEN_PART_BLOCK = BLOCKS.register(
            "cinema_screen_part",
            () -> new CinemaScreenPartBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.0F, 6.0F)
                    .sound(SoundType.METAL)
                    .noOcclusion()
                    .noLootTable())
    );

    public static final DeferredBlock<CinemaAmplifierBlock> CINEMA_AMPLIFIER_BLOCK = BLOCKS.register(
            "cinema_amplifier",
            () -> new CinemaAmplifierBlock(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.5F, 6.0F)
                    .sound(SoundType.METAL)
                    .noOcclusion()
                    .lightLevel(state -> 3))
    );

    public static final DeferredBlock<CinemaSpeakerBlock> CINEMA_MAIN_SPEAKER_BLOCK = BLOCKS.register(
            "cinema_main_speaker",
            () -> new CinemaSpeakerBlock(SpeakerType.MAIN_TOWER, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.2F, 5.5F)
                    .sound(SoundType.WOOD)
                    .noOcclusion())
    );

    public static final DeferredBlock<CinemaSpeakerBlock> CINEMA_SUBWOOFER_BLOCK = BLOCKS.register(
            "cinema_subwoofer",
            () -> new CinemaSpeakerBlock(SpeakerType.SUBWOOFER, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.5F, 6.0F)
                    .sound(SoundType.WOOD)
                    .noOcclusion())
    );

    public static final DeferredBlock<CinemaSpeakerBlock> CINEMA_SPEAKER_BLOCK = BLOCKS.register(
            "cinema_speaker",
            () -> new CinemaSpeakerBlock(SpeakerType.SURROUND_WALL, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_BLACK)
                    .strength(2.0F, 5.0F)
                    .sound(SoundType.WOOD)
                    .noOcclusion())
    );

    public static final DeferredItem<BlockItem> CINEMA_SCREEN_ITEM = ITEMS.registerSimpleBlockItem(
            "cinema_screen",
            CINEMA_SCREEN_BLOCK,
            new Item.Properties()
    );

    public static final DeferredItem<BlockItem> CINEMA_PROJECTOR_ITEM = ITEMS.registerSimpleBlockItem(
            "cinema_projector", CINEMA_PROJECTOR_BLOCK, new Item.Properties()
    );

    public static final DeferredItem<BlockItem> CINEMA_AMPLIFIER_ITEM = ITEMS.registerSimpleBlockItem(
            "cinema_amplifier",
            CINEMA_AMPLIFIER_BLOCK,
            new Item.Properties()
    );

    public static final DeferredItem<BlockItem> CINEMA_MAIN_SPEAKER_ITEM = ITEMS.registerSimpleBlockItem(
            "cinema_main_speaker",
            CINEMA_MAIN_SPEAKER_BLOCK,
            new Item.Properties()
    );

    public static final DeferredItem<BlockItem> CINEMA_SUBWOOFER_ITEM = ITEMS.registerSimpleBlockItem(
            "cinema_subwoofer",
            CINEMA_SUBWOOFER_BLOCK,
            new Item.Properties()
    );

    public static final DeferredItem<BlockItem> CINEMA_SPEAKER_ITEM = ITEMS.registerSimpleBlockItem(
            "cinema_speaker",
            CINEMA_SPEAKER_BLOCK,
            new Item.Properties()
    );

    public static final DeferredItem<CinemaRemoteItem> CINEMA_REMOTE_ITEM = ITEMS.register(
            "cinema_remote",
            () -> new CinemaRemoteItem(new Item.Properties().stacksTo(1))
    );

    public static final DeferredItem<AudioTunerItem> AUDIO_TUNER_ITEM = ITEMS.register(
            "audio_tuner",
            () -> new AudioTunerItem(new Item.Properties().stacksTo(1))
    );

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CinemaScreenBlockEntity>> CINEMA_SCREEN_BE =
            BLOCK_ENTITIES.register(
                    "cinema_screen",
                    () -> BlockEntityType.Builder.of(
                            CinemaScreenBlockEntity::new,
                            CINEMA_SCREEN_BLOCK.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CinemaProjectorBlockEntity>> CINEMA_PROJECTOR_BE =
            BLOCK_ENTITIES.register("cinema_projector", () -> BlockEntityType.Builder.of(
                    CinemaProjectorBlockEntity::new, CINEMA_PROJECTOR_BLOCK.get()
            ).build(null));

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CinemaAmplifierBlockEntity>> CINEMA_AMPLIFIER_BE =
            BLOCK_ENTITIES.register(
                    "cinema_amplifier",
                    () -> BlockEntityType.Builder.of(
                            CinemaAmplifierBlockEntity::new,
                            CINEMA_AMPLIFIER_BLOCK.get()
                    ).build(null)
            );

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CinemaSpeakerBlockEntity>> CINEMA_SPEAKER_BE =
            BLOCK_ENTITIES.register(
                    "cinema_speaker",
                    () -> BlockEntityType.Builder.of(
                            CinemaSpeakerBlockEntity::new,
                            CINEMA_SPEAKER_BLOCK.get(),
                            CINEMA_MAIN_SPEAKER_BLOCK.get(),
                            CINEMA_SUBWOOFER_BLOCK.get()
                    ).build(null)
            );

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> NEOCINEMA_TAB = CREATIVE_TABS.register(
            "neocinema",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.neocinema"))
                    .icon(() -> CINEMA_SCREEN_ITEM.get().getDefaultInstance())
                    .displayItems((params, output) -> {
                        output.accept(CINEMA_SCREEN_ITEM.get());
                        output.accept(CINEMA_PROJECTOR_ITEM.get());
                        output.accept(CINEMA_AMPLIFIER_ITEM.get());
                        output.accept(CINEMA_MAIN_SPEAKER_ITEM.get());
                        output.accept(CINEMA_SUBWOOFER_ITEM.get());
                        output.accept(CINEMA_SPEAKER_ITEM.get());
                        output.accept(AUDIO_TUNER_ITEM.get());
                        output.accept(CINEMA_REMOTE_ITEM.get());
                    })
                    .build()
    );

    private ModRegistries() {
    }

    public static void register(IEventBus modEventBus) {
        BLOCKS.register(modEventBus);
        ITEMS.register(modEventBus);
        BLOCK_ENTITIES.register(modEventBus);
        CREATIVE_TABS.register(modEventBus);
    }
}
