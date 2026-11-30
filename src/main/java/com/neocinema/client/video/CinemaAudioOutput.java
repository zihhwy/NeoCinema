package com.neocinema.client.video;

import com.neocinema.NeoCinemaMod;
import org.lwjgl.openal.ALC10;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Tracks Minecraft's OpenAL context lifetime, including reloads that reuse a native address. */
public final class CinemaAudioOutput {
    private static final Map<Object, Runnable> ATTACHED_AUDIO = new IdentityHashMap<>();
    private static volatile long revision;
    private static boolean acceptingAudio;

    private CinemaAudioOutput() {
    }

    public static synchronized void onSoundEngineLoad() {
        acceptingAudio = true;
        revision++;
    }

    public static synchronized void beforeSoundEngineDestroy() {
        acceptingAudio = false;
        revision++;
        // ALEngine owns context-local source and buffer IDs. Release them while that context is alive.
        ATTACHED_AUDIO.values().forEach(CinemaAudioOutput::release);
        ATTACHED_AUDIO.clear();
    }

    static long revision() {
        return revision;
    }

    static long context() {
        return ALC10.alcGetCurrentContext();
    }

    static boolean isCurrent(long expectedRevision, long context) {
        return context != 0 && expectedRevision == revision && context == context();
    }

    static synchronized <T> @Nullable T attach(long expectedRevision, long context,
                                               Supplier<T> factory, Consumer<T> close) {
        if (!acceptingAudio || !isCurrent(expectedRevision, context)) {
            return null;
        }
        T audio = factory.get();
        ATTACHED_AUDIO.put(audio, () -> close.accept(audio));
        return audio;
    }

    static synchronized void detach(@Nullable Object audio) {
        Runnable cleanup = ATTACHED_AUDIO.remove(audio);
        if (cleanup != null) {
            release(cleanup);
        }
    }

    private static void release(Runnable cleanup) {
        try {
            cleanup.run();
        } catch (RuntimeException ex) {
            NeoCinemaMod.LOGGER.debug("[NeoCinema] Failed to detach an OpenAL audio engine", ex);
        }
    }
}
