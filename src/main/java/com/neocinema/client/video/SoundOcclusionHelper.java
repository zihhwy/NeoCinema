package com.neocinema.client.video;

import com.neocinema.block.CinemaAmplifierBlock;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenPartBlock;
import com.neocinema.block.CinemaSpeakerBlock;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.AmplifierProfile;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.DspPreset;
import com.neocinema.sync.SpeakerBinding;
import com.neocinema.sync.SpeakerChannel;
import com.neocinema.sync.SpeakerType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Computes per-speaker 3D acoustic emitter states, OpenAL EFX active crossover filter modes
 * (Subwoofer <140Hz LFE low-pass, Main Tower high-pass crossover, Center Vocal dialogue band-pass),
 * hall reverb send levels, and architectural wall/wool soundproofing!
 */
public final class SoundOcclusionHelper {

    public enum FilterMode {
        NONE,
        SUBWOOFER_LFE,
        MAIN_HIGHPASS,
        CENTER_VOCAL,
        WALL_LOWPASS
    }

    public record EmitterState(
            double x,
            double y,
            double z,
            SpeakerChannel channel,
            float finalGain,
            FilterMode filterMode,
            float filterParamLf,
            float filterParamHf,
            boolean enableHallReverb,
            float reverbDecaySec,
            float reverbSlotGain
    ) {
    }

    private SoundOcclusionHelper() {
    }

    public static List<EmitterState> buildEmitters(ClientLevel level, BlockPos screenControllerPos, Direction screenFacing,
                                                   CinemaPlaybackState state, Vec3 listenerEarPos) {
        Minecraft mc = Minecraft.getInstance();
        float mcMaster = mc.options.getSoundSourceVolume(SoundSource.MASTER);
        float mcRecords = mc.options.getSoundSourceVolume(SoundSource.RECORDS);
        float personalMult = NeoCinemaConfig.CLIENT.clientVolumeMultiplier.get().floatValue();

        AmplifierProfile amp = state.amplifier();
        float ampMaster = amp.active() ? amp.masterGain() : 1.0f;
        DspPreset dsp = amp.active() ? amp.dspPreset() : DspPreset.DIRECT;

        float baseMasterGain = state.volume() * ampMaster * personalMult * mcMaster * mcRecords;
        int maxRange = Math.max(4, state.audioRange());

        List<SpeakerBinding> boundSpeakers = state.speakers();

        // Case A: No external speakers bound -> small built-in screen speaker at screen center
        if (boundSpeakers == null || boundSpeakers.isEmpty()) {
            double cx = screenControllerPos.getX() + 0.5D + screenFacing.getStepX() * 0.55D;
            double cy = screenControllerPos.getY() + Math.max(1, state.screenHeight()) * 0.5D;
            double cz = screenControllerPos.getZ() + 0.5D + screenFacing.getStepZ() * 0.55D;

            double dist = listenerEarPos.distanceTo(new Vec3(cx, cy, cz));
            float distGain = computeDistanceGain(dist, Math.max(3.0D, state.screenWidth() * 0.40D), maxRange);
            float gain = Mth.clamp(baseMasterGain * distGain, 0.0f, 1.5f);
            return List.of(new EmitterState(cx, cy, cz, SpeakerChannel.SURROUND, gain,
                    FilterMode.NONE, 1.0f, 1.0f, false, 0.0f, 0.0f));
        }

        // Case B: Full 3D Multi-Speaker Cinema Rig (Main Towers, Center Vocal, Surround Monitors, LFE Subwoofers)
        boolean systemHasSubwoofer = state.hasSubwoofer();
        int nonSubCount = 0;
        for (SpeakerBinding sb : boundSpeakers) {
            if (sb.type() != SpeakerType.SUBWOOFER && sb.channel() != SpeakerChannel.SUBWOOFER) {
                nonSubCount++;
            }
        }
        float arrayNorm = nonSubCount <= 2 ? 1.0f : (float) (1.20D / Math.sqrt(nonSubCount * 0.5D));
        arrayNorm = Mth.clamp(arrayNorm, 0.42f, 1.0f);

        boolean wantReverb = amp.active() && dsp.reverbSendGain() > 0.02f && dsp.reverbDecaySec() > 0.1f;

        List<EmitterState> out = new ArrayList<>(boundSpeakers.size());
        for (SpeakerBinding sb : boundSpeakers) {
            BlockPos spPos = sb.pos();
            SpeakerType sType = sb.type();
            SpeakerChannel ch = (sType == SpeakerType.SUBWOOFER) ? SpeakerChannel.SUBWOOFER : sb.channel();

            double sx = spPos.getX() + 0.5D;
            double sy = spPos.getY() + 0.55D;
            double sz = spPos.getZ() + 0.5D;

            if (level.isLoaded(spPos)) {
                BlockState bs = level.getBlockState(spPos);
                if (bs.getBlock() instanceof CinemaSpeakerBlock && bs.hasProperty(CinemaSpeakerBlock.FACING)) {
                    Direction f = bs.getValue(CinemaSpeakerBlock.FACING);
                    sx += f.getStepX() * 0.45D;
                    sz += f.getStepZ() * 0.45D;
                }
            }

            boolean isSub = (sType == SpeakerType.SUBWOOFER || ch == SpeakerChannel.SUBWOOFER);
            double effectiveMaxRange = isSub ? (maxRange * 1.25D) : maxRange;

            Vec3 spOrigin = new Vec3(sx, sy, sz);
            double dist = listenerEarPos.distanceTo(spOrigin);
            if (dist >= effectiveMaxRange || baseMasterGain <= 0.0005f) {
                out.add(new EmitterState(sx, sy, sz, ch, 0.0f, FilterMode.NONE, 1.0f, 1.0f, false, 0.0f, 0.0f));
                continue;
            }

            float distGain = computeDistanceGain(dist, isSub ? 4.2D : 3.2D, effectiveMaxRange);
            OcclusionResult occ = computeRayOcclusion(level, spPos, spOrigin, listenerEarPos, isSub);

            float roleGain;
            FilterMode filterMode;
            float lf = 1.0f;
            float hf = 1.0f;
            boolean sendToReverb = false;

            if (isSub) {
                // Dedicated LFE Subwoofer: steep low-pass filter cuts >97% of mids/highs, leaving pure deep sub-bass!
                float subKnob = amp.active() ? (amp.subwooferGain() * dsp.subMultiplier()) : 1.25f;
                roleGain = subKnob * 1.32f;
                filterMode = FilterMode.SUBWOOFER_LFE;
                hf = Mth.clamp(0.026f * occ.lowPassHf(), 0.008f, 0.030f);
                // Never feed LFE sub-bass into hall reverb (keeps cinema bass tight & punchy!)
                sendToReverb = false;
            } else if (ch == SpeakerChannel.CENTER) {
                // Center Dialogue Speaker: boosts vocal clarity & anchors speech onto the screen
                float vocalKnob = amp.active() ? (amp.centerVocalGain() * dsp.vocalMultiplier()) : 1.15f;
                roleGain = arrayNorm * vocalKnob;
                if (occ.lowPassHf() < 0.85f) {
                    filterMode = FilterMode.WALL_LOWPASS;
                    hf = occ.lowPassHf();
                } else {
                    filterMode = FilterMode.CENTER_VOCAL;
                    lf = systemHasSubwoofer ? 0.28f : 0.48f;
                    hf = 0.86f;
                }
                sendToReverb = wantReverb && occ.gainMultiplier() > 0.5f;
            } else if (sType == SpeakerType.MAIN_TOWER) {
                // Main Left/Right Floor-Standing Towers: engage high-pass crossover when Subwoofer handles LFE!
                roleGain = arrayNorm * 1.12f;
                if (occ.lowPassHf() < 0.85f) {
                    filterMode = FilterMode.WALL_LOWPASS;
                    hf = occ.lowPassHf();
                } else if (systemHasSubwoofer) {
                    filterMode = FilterMode.MAIN_HIGHPASS;
                    lf = 0.26f;
                } else {
                    filterMode = FilterMode.NONE;
                }
                sendToReverb = wantReverb && occ.gainMultiplier() > 0.4f;
            } else {
                // Left/Right/Rear Surround Wall Monitors
                roleGain = arrayNorm * 0.96f;
                if (occ.lowPassHf() < 0.85f) {
                    filterMode = FilterMode.WALL_LOWPASS;
                    hf = occ.lowPassHf();
                } else if (systemHasSubwoofer) {
                    filterMode = FilterMode.MAIN_HIGHPASS;
                    lf = 0.32f;
                } else {
                    filterMode = FilterMode.NONE;
                }
                sendToReverb = wantReverb && occ.gainMultiplier() > 0.35f;
            }

            float finalGain = Mth.clamp(baseMasterGain * roleGain * distGain * occ.gainMultiplier(), 0.0f, 1.85f);
            out.add(new EmitterState(
                    sx, sy, sz, ch, finalGain,
                    filterMode, lf, hf,
                    sendToReverb && finalGain > 0.01f,
                    dsp.reverbDecaySec(),
                    dsp.reverbSendGain()
            ));
        }

        return out;
    }

    public static double minDistanceToAnyEmitter(BlockPos screenPos, CinemaPlaybackState state, Vec3 eyePos) {
        double best = eyePos.distanceTo(Vec3.atCenterOf(screenPos));
        for (SpeakerBinding sb : state.speakers()) {
            double d = eyePos.distanceTo(Vec3.atCenterOf(sb.pos()));
            if (d < best) {
                best = d;
            }
        }
        return best;
    }

    private static float computeDistanceGain(double dist, double fullVolRadius, double maxRange) {
        if (dist >= maxRange) {
            return 0.0f;
        }
        if (dist <= fullVolRadius) {
            return 1.0f;
        }
        double t = (dist - fullVolRadius) / Math.max(1.0D, maxRange - fullVolRadius);
        double linear = 1.0D - Mth.clamp(t, 0.0D, 1.0D);
        return (float) Math.pow(linear, 1.35D);
    }

    private record OcclusionResult(float gainMultiplier, float lowPassHf) {
    }

    private static OcclusionResult computeRayOcclusion(ClientLevel level, BlockPos speakerBlockPos,
                                                       Vec3 start, Vec3 end, boolean isSubwoofer) {
        double totalDist = start.distanceTo(end);
        if (totalDist < 0.75D) {
            return new OcclusionResult(1.0f, 1.0f);
        }

        float directAbsorption = tracePathAbsorption(level, speakerBlockPos, start, end);
        if (directAbsorption <= 0.05f) {
            return new OcclusionResult(1.0f, 1.0f);
        }

        Vec3 raisedMid = start.lerp(end, 0.5D).add(0.0D, 1.15D, 0.0D);
        float diffractedAbsorption = tracePathAbsorption(level, speakerBlockPos, start, raisedMid)
                + tracePathAbsorption(level, speakerBlockPos, raisedMid, end) + 0.18f;

        float effectiveAbsorption = Math.min(directAbsorption, diffractedAbsorption);
        if (effectiveAbsorption <= 0.05f) {
            return new OcclusionResult(1.0f, 1.0f);
        }

        // Wool soundproofed walls (>= 2.25) completely silence BOTH full-range speakers AND subwoofers outside!
        if (effectiveAbsorption >= 2.25f) {
            return new OcclusionResult(0.0f, 0.05f);
        }

        // Sub-bass penetrates a single closed non-wool door slightly more realistically than high frequencies
        double baseAtten = isSubwoofer ? 0.24D : 0.14D;
        float gainMult = (float) Math.pow(baseAtten, effectiveAbsorption);
        if (gainMult < 0.015f) {
            gainMult = 0.0f;
        }
        float hf = Mth.clamp(1.0f - effectiveAbsorption * 0.52f, 0.06f, 1.0f);
        return new OcclusionResult(gainMult, hf);
    }

    private static float tracePathAbsorption(ClientLevel level, BlockPos speakerPos, Vec3 from, Vec3 to) {
        double dist = from.distanceTo(to);
        if (dist < 0.35D) {
            return 0.0f;
        }
        int steps = Math.min(160, Math.max(2, (int) Math.ceil(dist / 0.42D)));
        Vec3 stepVec = to.subtract(from).scale(1.0D / steps);

        Set<Long> visitedBlocks = new HashSet<>();
        visitedBlocks.add(speakerPos.asLong());

        float absorption = 0.0f;
        BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
        Vec3 cur = from;
        for (int i = 1; i < steps; i++) {
            cur = cur.add(stepVec);
            mpos.set(Mth.floor(cur.x), Mth.floor(cur.y), Mth.floor(cur.z));
            long packed = mpos.asLong();
            if (!visitedBlocks.add(packed)) {
                continue;
            }
            if (!level.isLoaded(mpos)) {
                continue;
            }
            BlockState bs = level.getBlockState(mpos);
            if (bs.isAir()) {
                continue;
            }
            if (bs.getBlock() instanceof CinemaScreenBlock
                    || bs.getBlock() instanceof CinemaScreenPartBlock
                    || bs.getBlock() instanceof CinemaSpeakerBlock
                    || bs.getBlock() instanceof CinemaAmplifierBlock) {
                continue;
            }
            if (bs.getBlock() instanceof DoorBlock && bs.hasProperty(DoorBlock.OPEN) && bs.getValue(DoorBlock.OPEN)) {
                continue;
            }
            if (bs.getBlock() instanceof TrapDoorBlock && bs.hasProperty(TrapDoorBlock.OPEN) && bs.getValue(TrapDoorBlock.OPEN)) {
                continue;
            }
            if (bs.getBlock() instanceof FenceGateBlock && bs.hasProperty(FenceGateBlock.OPEN) && bs.getValue(FenceGateBlock.OPEN)) {
                continue;
            }

            if (bs.is(BlockTags.WOOL)) {
                absorption += 2.40f;
            } else if (bs.is(BlockTags.WOOL_CARPETS)) {
                absorption += 1.25f;
            } else if (bs.is(Blocks.TINTED_GLASS)) {
                absorption += 1.85f;
            } else if (bs.getBlock() instanceof DoorBlock || bs.getBlock() instanceof TrapDoorBlock) {
                absorption += 0.90f;
            } else if (bs.isSolidRender(level, mpos)) {
                absorption += 1.20f;
            } else if (!bs.getCollisionShape(level, mpos).isEmpty()) {
                absorption += 0.55f;
            }

            if (absorption >= 2.50f) {
                break;
            }
        }
        return absorption;
    }
}
