package com.omarea.scene_mode;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import com.omarea.store.SpfConfig;
import java.util.regex.Pattern;

// 应用偏见（添加完快捷方式后冻结应用）
public class ReceiverShortcut extends BroadcastReceiver {
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*");

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && intent.hasExtra("packageName")) {
            String packageName = intent.getStringExtra("packageName");
            if (packageName == null || !PACKAGE_NAME.matcher(packageName).matches() ||
                    packageName.equals(context.getPackageName())) {
                return;
            }

            SharedPreferences config = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE);
            boolean useSuspendMode = config.getBoolean(SpfConfig.GLOBAL_SPF_FREEZE_SUSPEND, true);
            if (useSuspendMode) {
                SceneMode.Companion.suspendApp(packageName);
            } else {
                SceneMode.Companion.freezeApp(packageName);
            }
        }
    }
}
