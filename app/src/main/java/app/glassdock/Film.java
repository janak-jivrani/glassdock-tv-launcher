package app.glassdock;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Surface;
import android.view.TextureView;

import java.io.IOException;

/** Plays one video, filling the view or fitted into it. The player lives only as long as the view is on screen. */
final class Film extends TextureView implements TextureView.SurfaceTextureListener {
    private final boolean fill, mute;
    private final Runnable ended, failed;
    private MediaPlayer player;
    private Surface surface;
    private Uri uri;
    private boolean ready, paused;

    Film(Context c, boolean fill, boolean mute, Runnable ended, Runnable failed) {
        super(c);
        this.fill = fill;
        this.mute = mute;
        this.ended = ended;
        this.failed = failed;
        setSurfaceTextureListener(this);
    }

    void play(Uri uri) {
        this.uri = uri;
        paused = false;
        start();
    }

    private void start() {
        stop();
        if (surface == null || uri == null) return;
        MediaPlayer p = new MediaPlayer();
        player = p;
        try {
            p.setDataSource(getContext(), uri);
            p.setSurface(surface);
            if (mute) p.setVolume(0, 0);
            p.setOnVideoSizeChangedListener((x, w, h) -> fit(w, h));
            p.setOnPreparedListener(x -> {
                if (player != p) return;
                ready = true;
                if (!paused) p.start();
            });
            p.setOnCompletionListener(x -> {
                if (player == p) ended.run();
            });
            p.setOnErrorListener((x, what, extra) -> {
                if (player == p) fail();
                return true;
            });
            p.prepareAsync();
        } catch (IOException | RuntimeException broken) {
            fail();
        }
    }

    private void fail() {
        stop();
        post(failed);
    }

    private void stop() {
        ready = false;
        MediaPlayer p = player;
        player = null;
        if (p != null) p.release();
    }

    private void fit(int w, int h) {
        if (w <= 0 || h <= 0 || getWidth() == 0) return;
        float x = getWidth() / (float) w, y = getHeight() / (float) h, k = fill ? Math.max(x, y) : Math.min(x, y);
        Matrix m = new Matrix();
        m.setScale(k / x, k / y, getWidth() / 2f, getHeight() / 2f);
        setTransform(m);
    }

    void toggle() {
        if (!ready) return;
        paused = player.isPlaying();
        if (paused) player.pause();
        else player.start();
    }

    boolean paused() {
        return paused;
    }

    void seek(int seconds) {
        if (ready) player.seekTo(Math.max(0, Math.min(player.getDuration() - 500, player.getCurrentPosition() + seconds * 1000)));
    }

    /** How far it is, from 0 to 1. */
    float place() {
        return !ready || player.getDuration() <= 0 ? 0 : player.getCurrentPosition() / (float) player.getDuration();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
        surface = new Surface(s);
        start();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {
        if (ready) fit(player.getVideoWidth(), player.getVideoHeight());
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
        stop();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture s) {
    }
}
