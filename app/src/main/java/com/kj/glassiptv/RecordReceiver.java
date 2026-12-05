package com.kj.glassiptv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarm for a scheduled recording, and re-arming everything after the stick restarts or the app is updated. */
public class RecordReceiver extends BroadcastReceiver {
    static final String ACTION_START = "com.kj.glassiptv.RECORD_START";

    @Override
    public void onReceive(Context c, Intent i) {
        if (ACTION_START.equals(i.getAction())) {
            long id = i.getLongExtra(RecordService.EXTRA_ID, 0);
            if (id != 0) Recorder.start(c, id);
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) {
            Recorder.rearmAll(c);
            if (IpadServer.enabled(c)) IpadService.start(c);
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) Update.reopen(c);
        }
    }
}
