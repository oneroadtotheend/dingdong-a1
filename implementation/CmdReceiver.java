package com.dingdong.wake;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Internal commands only. External broadcasts are disabled in the public build. */
public class CmdReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Intent si = new Intent(context, WakeService.class);
        si.setAction(WakeService.ACTION_CMD);
        si.putExtras(intent);
        if (intent.getExtras() == null || intent.getStringExtra("cmd") == null) {
            si.putExtra("cmd", "status");
        }
        context.startService(si);
    }
}
