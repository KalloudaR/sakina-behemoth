package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class AdhanReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Prefs.migrate(c);
        if ("com.gathin.tvhome.ADHAN".equals(i.getAction())) {
            long late = System.currentTimeMillis() - i.getLongExtra("at", 0);
            // A TV that was asleep stays quiet rather than calling out of time.
            boolean remind = i.getBooleanExtra("remind", false);
            if (remind) late += Adhan.REMIND_MS;
            if ((remind ? Adhan.remind(c) : Adhan.on(c)) && late < 120_000L) {
                Log.i("GlassTV", (remind ? "reminder " : "adhan ") + i.getIntExtra("prayer", 0));
                c.startActivity(new Intent(c, AdhanActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("prayer", i.getIntExtra("prayer", 0)).putExtra("remind", remind).putExtra("at", i.getLongExtra("at", 0)));
            }
        }
        Adhan.schedule(c);
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) Update.reopen(c);  // after an update from Settings
    }
}
