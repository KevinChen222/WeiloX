package com.example.weilox; // Replace with your app's code namespace.

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.Arrays;

public final class LauncherIconSwitcher {
    private LauncherIconSwitcher() {}

    /** Toggles the desktop launcher entry. Invoke from a user action in settings. */
    public static synchronized void useWIcon(Context context, boolean useW) {
        PackageManager pm = context.getPackageManager();
        String id = context.getPackageName();
        ComponentName foldedW = new ComponentName(id, id + ".Launcher8ManW");
        ComponentName eightMan = new ComponentName(id, id + ".Launcher8Man");
        ComponentName on = useW ? foldedW : eightMan;
        ComponentName off = useW ? eightMan : foldedW;
        int enabled = PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        int disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        int flags = PackageManager.DONT_KILL_APP;
        if (Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(Arrays.asList(
                new PackageManager.ComponentEnabledSetting(on, enabled, flags),
                new PackageManager.ComponentEnabledSetting(off, disabled, flags)
            ));
        } else {
            pm.setComponentEnabledSetting(on, enabled, flags);
            pm.setComponentEnabledSetting(off, disabled, flags);
        }
    }
}
