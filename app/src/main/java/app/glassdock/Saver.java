package app.glassdock;

import android.content.Context;
import android.content.Intent;

/** Starts the screen saver by hand. Whether the TV also starts it by itself is chosen on the TV's own page. */
final class Saver {
    private Saver() {
    }

    static Intent start(Context c) {
        return new Intent(c, SaverActivity.class);
    }
}
