package com.neocinema.client.video;

import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenPartBlock;
import com.neocinema.block.CinemaSpeakerBlock;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.SpeakerBinding;
import com.neocinema.sync.SpeakerChannel;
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
 * Computes per-speaker 3D world acoustic emitter states on the client tick thread,
 * including distance rolloff, multi-speaker power balancing, and block-raycast architectural soundproofing
 * (solid walls muffle & attenuate; Wool / Carpets / Tinted Glass act as heavy cinema acoustic insulation!).
 */
public final class SoundOcclusionHelper {

    public record EmitterState(
            double x,
            double y,
            double z,
            SpeakerChannel channel,
            float finalGain,
            float lowPassGainHf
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
        float baseMasterGain = state.volume() * personalMult * mcMaster * mcRecords;
        int maxRange = Math.max(4, state.audioRange());

        List<SpeakerBinding> boundSpeakers = state.speakers();

        // Case A: No Cinema Speaker blocks bound -> single 3D emitter at screen center
        if (boundSpeakers == null || boundSpeakers.isEmpty()) {
            double cx = screenControllerPos.getX() + 0.5D + screenFacing.getStepX() * 0.55D;
            double cy = screenControllerPos.getY() + Math.max(1, state.screenHeight()) * 0.5D;
            double cz = screenControllerPos.getZ() + 0.5D + screenFacing.getStepZ() * 0.55D;

            double dist = listenerEarPos.distanceTo(new Vec3(cx, cy, cz));
            float distGain = computeDistanceGain(dist, Math.max(3.5D, state.screenWidth() * 0.45D), maxRange);
            float gain = Mth.clamp(baseMasterGain * distGain, 0.0f, 1.5f);
            return List.of(new EmitterState(cx, cy, cz, SpeakerChannel.SURROUND, gain, 1.0f));
        }

        // Case B: 1..N Cinema Surround Speakers bound -> true 3D multi-point L/R/M soundstage + architectural soundproofing!
        int count = boundSpeakers.size();
        // Gentle power normalization when multiple speakers cover the auditorium so 6~12 speakers sound lush without clipping
        float arrayNorm = count <= 2 ? 1.0f : (float) (1.18D / Math.sqrt(count * 0.5D));
        arrayNorm = Mth.clamp(arrayNorm, 0.42f, 1.0f);

        List<EmitterState> out = new ArrayList<>(count);
        for (SpeakerBinding sb : boundSpeakers) {
            BlockPos spPos = sb.pos();
            double sx = spPos.getX() + 0.5D;
            double sy = spPos.getY() + 0.55D;
            double sz = spPos.getZ() + 0.5D;

            // Nudge acoustic origin slightly out of the speaker's front baffle if loaded
            if (level.isLoaded(spPos)) {
                BlockState bs = level.getBlockState(spPos);
                if (bs.getBlock() instanceof CinemaSpeakerBlock && bs.hasProperty(CinemaSpeakerBlock.FACING)) {
                    Direction f = bs.getValue(CinemaSpeakerBlock.FACING);
                    sx += f.getStepX() * 0.45D;
                    sz += f.getStepZ() * 0.45D;
                }
            }

            Vec3 spOrigin = new Vec3(sx, sy, sz);
            double dist = listenerEarPos.distanceTo(spOrigin);
            if (dist >= maxRange || baseMasterGain <= 0.0005f) {
                out.add(new EmitterState(sx, sy, sz, sb.channel(), 0.0f, 1.0f));
                continue;
            }

            float distGain = computeDistanceGain(dist, 3.2D, maxRange);
            OcclusionResult occ = computeRayOcclusion(level, spPos, spOrigin, listenerEarPos);

            float finalGain = Mth.clamp(baseMasterGain * arrayNorm * distGain * occ.gainMultiplier(), 0.0f, 1.5f);
            out.add(new EmitterState(sx, sy, sz, sb.channel(), finalGain, occ.lowPassHf()));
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
        // Smooth perceptual curve (natural rolloff without abrupt drop)
        return (float) Math.pow(linear, 1.35D);
    }

    private record OcclusionResult(float gainMultiplier, float lowPassHf) {
    }

    /**
     * Traces acoustic absorption between a speaker and the listener's ears.
     * - Inside theater (0 wall blocks): gain = 1.0, HF = 1.0 (crystal clear stereo)
     * - 1 closed door / thin wall: muffled low-frequency rumble (~15%~24% volume, HF = 0.14)
     * - 2+ solid wall blocks OR any Wool / Acoustic Carpet layer: near-zero or 0.0 (completely silent outside!)
     */
    private static OcclusionResult computeRayOcclusion(ClientLevel level, BlockPos speakerBlockPos, Vec3 start, Vec3 end) {
        double totalDist = start.distanceTo(end);
        if (totalDist < 0.75D) {
            return new OcclusionResult(1.0f, 1.0f);
        }

        // Check direct acoustic path AND a slightly raised ceiling diffraction path (so a low seat backrest inside
        // the theater doesn't falsely mute a speaker, while real enclosed cinema walls block both paths!)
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
        // >= 2.25 absorption units (e.g. 2 solid stone/concrete walls, or 1 Wool acoustic block!) -> complete silence outside!
        if (effectiveAbsorption >= 2.25f) {
            return new OcclusionResult(0.0f, 0.05f);
        }

        float gainMult = (float) Math.pow(0.14D, effectiveAbsorption);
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
                    || bs.getBlock() instanceof CinemaSpeakerBlock) {
                continue;
            }
            // Open doors / trapdoors / fence gates let sound pass freely when open!
            if (bs.getBlock() instanceof DoorBlock && bs.hasProperty(DoorBlock.OPEN) && bs.getValue(DoorBlock.OPEN)) {
                continue;
            }
            if (bs.getBlock() instanceof TrapDoorBlock && bs.hasProperty(TrapDoorBlock.OPEN) && bs.getValue(TrapDoorBlock.OPEN)) {
                continue;
            }
            if (bs.getBlock() instanceof FenceGateBlock && bs.hasProperty(FenceGateBlock.OPEN) && bs.getValue(FenceGateBlock.OPEN)) {
                continue;
            }

            // Wool & Wool Carpets act as dedicated high-absorption cinema soundproofing material!
            if (bs.is(BlockTags.WOOL)) {
                absorption += 2.40f;
            } else if (bs.is(BlockTags.WOOL_CARPETS)) {
                absorption += 1.25f;
            } else if (bs.is(Blocks.TINTED_GLASS)) {
                absorption += 1.85f;
            } else if (bs.getBlock() instanceof DoorBlock || bs.getBlock() instanceof TrapDoorBlock) {
                absorption += 0.90f;
            } else if (bs.isSolidRender(level, mpos)) {
                // Full opaque building blocks (stone, concrete, wood planks, bricks, terracotta...)
                absorption += 1.20f;
            } else if (!bs.getCollisionShape(level, mpos).isEmpty()) {
                // Partial blocks (glass, stairs, slabs)
                absorption += 0.55f;
            }

            if (absorption >= 2.50f) {
                break;
            }
        }
        return absorption;
    }
}
