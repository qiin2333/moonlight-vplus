package com.limelight.compat;

import android.content.ClipboardManager;
import android.content.Context;

/** Per-instance service reference used by the Compose UI 1.9.0 build-time backport. */
public final class ComposeClipboardService {
    private final Context context;
    private ClipboardManager service;

    private ComposeClipboardService(Context context, ClipboardManager service) {
        this.context = context;
        this.service = service;
    }

    public static ComposeClipboardService fromContext(Context context) {
        return new ComposeClipboardService(context, null);
    }

    public static ComposeClipboardService fromService(ClipboardManager service) {
        return new ComposeClipboardService(null, service);
    }

    public synchronized ClipboardManager get() {
        if (service == null && context != null) {
            Object value = context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (value == null) {
                throw new NullPointerException("null cannot be cast to non-null type android.content.ClipboardManager");
            }
            service = (ClipboardManager) value;
        }
        return service;
    }
}
