package app.glassdock;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/** After power-on and after an update, makes sure the Home helper is running. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) HomeService.updated = true;
        PendingResult result = goAsync();
        Context app = context.getApplicationContext();
        new Thread(() -> {
            // Android reconnects the helper by itself at this very moment. Stepping in too early breaks that.
            for (int i = 0; i < 10 && !HomeService.connected; i++) SystemClock.sleep(300);
            HomeService.repair(app);
            result.finish();
        }, "home-repair").start();
    }
}
