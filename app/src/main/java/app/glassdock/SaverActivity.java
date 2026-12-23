package app.glassdock;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;

/** Shows the screen saver at once, because many TVs have no way to start a screen saver by hand. */
public class SaverActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Text.load(this);
        View saver = Savers.create(this);
        saver.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        setContentView(saver);
    }

    /** Any button ends it. On release, so that the home screen does not get half of the key press. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_UP && seenDown) {
            DockActivity.saverEnded(this);
            finish();
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) seenDown = true;
        return true;
    }

    private boolean seenDown;
}
