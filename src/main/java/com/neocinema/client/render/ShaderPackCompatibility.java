package com.neocinema.client.render;

import com.neocinema.NeoCinemaMod;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;

final class ShaderPackCompatibility {
    private static final boolean IRIS_LOADED = ModList.get().isLoaded("iris");
    private static @Nullable IrisHooks iris = findIris();

    private ShaderPackCompatibility() {
    }

    static boolean isActive() {
        IrisHooks hooks = iris;
        return hooks == null ? IRIS_LOADED : query(hooks, hooks.shaderPackInUse(), true);
    }

    static boolean isShadowPass() {
        IrisHooks hooks = iris;
        return hooks != null && query(hooks, hooks.shadowPass(), false);
    }

    private static @Nullable IrisHooks findIris() {
        if (!IRIS_LOADED) {
            return null;
        }
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            return new IrisHooks(api.getMethod("getInstance").invoke(null),
                    api.getMethod("isShaderPackInUse"), api.getMethod("isRenderingShadowPass"));
        } catch (ReflectiveOperationException | LinkageError exception) {
            NeoCinemaMod.LOGGER.debug("[NeoCinema] Iris API unavailable. Using the compatible render path.", exception);
            return null;
        }
    }

    private static boolean query(IrisHooks hooks, Method method, boolean fallback) {
        try {
            return (boolean) method.invoke(hooks.instance());
        } catch (ReflectiveOperationException | LinkageError exception) {
            iris = null;
            NeoCinemaMod.LOGGER.debug("[NeoCinema] Iris API query failed. Using the compatible render path.", exception);
            return fallback;
        }
    }

    private record IrisHooks(Object instance, Method shaderPackInUse, Method shadowPass) {
    }
}
