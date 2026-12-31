package com.dingdong.wake;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent == null ? null : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)
                || "android.intent.action.QUICKBOOT_POWERON".equals(a)) {
            WakeService.log("BOOT_COMPLETED → 启动服务");
            Intent si = new Intent(context, WakeService.class);
            si.setAction(WakeService.ACTION_CMD);
            si.putExtra("cmd", "start");
            context.startService(si);
        }
    }
}
