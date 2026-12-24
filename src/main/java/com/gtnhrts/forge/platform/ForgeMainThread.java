package com.gtnhrts.forge.platform;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;

/** Forge 1.7.10 client main-thread adapter; background tasks are scheduled onto the client thread. */
public final class ForgeMainThread implements MainThread {

    private static final String MESSAGE_KEY = "rts.core.runtime.mainThreadTaskFailed";
    private final DiagnosticSink diagnostics;

    public ForgeMainThread(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override
    public boolean isMainThread() {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft != null && minecraft.func_152345_ab();
    }

    @Override
    public void execute(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (isMainThread()) {
            runIsolated("inline", task);
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null) {
            throw new IllegalStateException("Minecraft client is not available for main-thread dispatch");
        }
        minecraft.func_152344_a((Runnable) () -> runIsolated("scheduled", task));
    }

    private void runIsolated(String mode, Runnable task) {
        try {
            task.run();
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath) {
                throw (ThreadDeath) failure;
            }
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("message_key", MESSAGE_KEY);
            fields.put("mode", mode);
            fields.put("exception_class", failure.getClass().getName());
            try {
                diagnostics.emit(new DiagnosticEvent(0L, 0L, "forge.mainThread", RuntimeCodes.BACKGROUND_FAILURE,
                        Severity.WARN, null, "runtime", fields, failure.getClass().getName(), null));
            } catch (RuntimeException ignored) {
                // Diagnostics must never break the client thread.
            }
        }
    }
}
