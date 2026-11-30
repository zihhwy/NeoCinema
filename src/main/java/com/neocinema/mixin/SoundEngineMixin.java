package com.neocinema.mixin;

import com.neocinema.client.video.CinemaAudioOutput;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SoundEngine.class)
abstract class SoundEngineMixin {
    @Inject(method = "destroy", at = @At("HEAD"))
    private void neocinema$detachAudioBeforeContextDestruction(CallbackInfo callback) {
        CinemaAudioOutput.beforeSoundEngineDestroy();
    }
}
