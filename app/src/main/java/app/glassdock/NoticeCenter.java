package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.service.notification.StatusBarNotification;
import android.text.format.DateFormat;
import android.view.Gravity;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Notifications, those of one app lying on each other, and widgets below them. OK opens a pile or a notification, Right
 * clears it, Left closes a pile again.
 */
final class NoticeCenter extends Sheet {
    interface Host {
        Bitmap icon(String pkg);

        void open(StatusBarNotification n);

        /** Leads to the page where the owner allows notifications. */
        void allow();

        List<String> widgets();

        void preview(Canvas c, String id, float x, float y, float size);

        void edit();
    }

    /** Most widgets it holds. */
    static final int MAX = 8;
    private static final float W = 680, H = 980, PAD = 24, TOP = 92, CARD = 140, BUTTON = 70, CELL = (W - 2 * PAD) / 2;
    private final Host host;
    private final Set<String> open = new HashSet<>();            // piles that lie spread out
    private final List<List<StatusBarNotification>> cards = new ArrayList<>();   // more than one: a pile
    private boolean allowed;
    private Pane pane;
    private int at, clear, first, edit;    // the entries: cards, Clear all or -1, widgets from first on, Edit widgets
    private float scroll;

    NoticeCenter(Context c, boolean dark, Supplier<Bitmap> behind, Host host) {
        super(c, dark, behind, W, H, Gravity.TOP | Gravity.RIGHT, 28, 64);
        this.host = host;
        update();
    }

    @Override
    protected void onStart() {
        super.onStart();
        later(this::tick, 1000);
    }

    /** Clocks among the widgets go on. */
    private void tick() {
        if (!isShowing()) return;
        if (host.widgets().contains("clock")) refresh();
        later(this::tick, 1000);
    }

    @Override
    protected void update() {
        if (host == null) return;
        allowed = Notices.allowed();
        Map<String, List<StatusBarNotification>> piles = new LinkedHashMap<>();
        for (StatusBarNotification n : Notices.list()) piles.computeIfAbsent(n.getPackageName(), k -> new ArrayList<>()).add(n);
        cards.clear();
        for (Map.Entry<String, List<StatusBarNotification>> e : piles.entrySet()) {
            if (!open.contains(e.getKey())) cards.add(e.getValue());
            else for (StatusBarNotification n : e.getValue()) cards.add(new ArrayList<>(java.util.Collections.singletonList(n)));
        }
        int top = Math.max(1, cards.size());   // without any, one card says so
        clear = cards.isEmpty() ? -1 : top;
        first = clear < 0 ? top : top + 1;
        edit = first + host.widgets().size();
        List<Pane.Group> groups = new ArrayList<>();
        groups.add(new Pane.Group(0, null, null, W - 2 * PAD, CARD));
        if (clear > 0) groups.add(new Pane.Group(clear, null, null, W - 2 * PAD, BUTTON));
        groups.add(new Pane.Group(first, null, null, CELL, CELL));
        groups.add(new Pane.Group(edit, null, null, W - 2 * PAD, BUTTON));
        pane = new Pane(edit + 1, groups, W - 2 * PAD, 0);
        at = Math.min(at, edit);
    }

    @Override
    protected void move(int dx, int dy) {
        if (at < cards.size() && dx != 0) {
            List<StatusBarNotification> pile = cards.get(at);
            String pkg = pile.get(0).getPackageName();
            if (dx > 0) for (StatusBarNotification n : pile) Notices.clear(n);
            else if (open.remove(pkg)) {
                update();
                for (int i = 0; i < cards.size(); i++) if (cards.get(i).get(0).getPackageName().equals(pkg)) at = i;
            }
            return;
        }
        int to = pane.move(at, dx, dy);
        if (to >= 0) at = to;
    }

    @Override
    protected void ok() {
        if (at == edit) {
            dismiss();
            host.edit();
        } else if (at == clear) for (StatusBarNotification n : Notices.list()) Notices.clear(n);
        else if (at < cards.size()) {
            StatusBarNotification n = cards.get(at).get(0);
            if (cards.get(at).size() > 1) {
                open.add(n.getPackageName());
                update();
                return;
            }
            dismiss();
            host.open(n);
        } else if (at == 0 && !allowed) {
            dismiss();
            host.allow();
        }
    }

    @Override
    protected String describe() {
        if (at == edit) return Text.t("Edit widgets");
        if (at == clear) return Text.t("Clear all");
        if (at >= first) return Text.t(Widgets.name(host.widgets().get(at - first)));
        if (cards.isEmpty()) return Text.t(allowed ? "No notifications" : "Allow notifications");
        List<StatusBarNotification> pile = cards.get(at);
        return Notices.title(pile.get(0)) + ". " + Notices.body(pile.get(0)) + (pile.size() > 1 ? ". " + Text.t(pile.size() - 1 + " more") : "");
    }

    @Override
    protected void draw(Canvas c) {
        label(c, "Notification Center", 34, 60, 32, bold, fg, Paint.Align.LEFT, 0);
        float room = H - TOP - 16;
        scroll = pane.scroll(scroll, at, room);
        c.save();
        c.clipRect(0, TOP - 8, W, H - 8);
        c.translate(PAD, TOP - scroll);
        for (int i = 0; i <= edit; i++) {
            float[] r = pane.at[i];
            if (r[1] + r[3] < scroll - 20 || r[1] > scroll + room + 20) continue;
            boolean on = i == at;
            if (i == clear || i == edit) button(c, i == edit ? "Edit widgets" : "Clear all", r, on);
            else if (i >= first) {
                String id = host.widgets().get(i - first);
                float x = r[0] + 10, y = r[1] + 10, size = r[2] - 20;
                host.preview(c, id, x, y, size);
                if (on) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(6);
                    paint.setColor(Look.accent);
                    c.drawRoundRect(x - 4, y - 4, x + size + 4, y + size + 4, 60, 60, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
            } else if (cards.isEmpty()) {
                box(c, 0, r[1], r[2], r[1] + CARD - 16, 30, on && !allowed ? Look.accent : tile);
                int ink = on && !allowed ? Look.ink : fg;
                label(c, allowed ? "No notifications" : "Allow notifications", r[2] / 2, r[1] + (allowed ? 72 : 56), 27, medium, ink, Paint.Align.CENTER, r[2] - 40);
                if (!allowed) label(c, "Nothing is stored or sent anywhere.", r[2] / 2, r[1] + 92, 21, regular, ink & 0xCCFFFFFF, Paint.Align.CENTER, r[2] - 40);
            } else card(c, cards.get(i), r, on);
        }
        c.restore();
    }

    private void button(Canvas c, String s, float[] r, boolean on) {
        float mid = r[0] + r[2] / 2;
        box(c, mid - 150, r[1] + 6, mid + 150, r[1] + 56, 25, on ? Look.accent : tile);
        label(c, s, mid, r[1] + 40, 24, medium, on ? Look.ink : fg, Paint.Align.CENTER, 280);
    }

    private void card(Canvas c, List<StatusBarNotification> pile, float[] r, boolean on) {
        StatusBarNotification n = pile.get(0);
        float y = r[1], w = r[2];
        if (pile.size() > 1) box(c, 22, y + 60, w - 22, y + CARD - 6, 26, dark ? 0x1FFFFFFF : 0x59FFFFFF);
        box(c, 0, y, w, y + CARD - 16, 30, on ? Look.accent : tile);
        Bitmap b = host.icon(n.getPackageName());
        if (b != null) picture(c, b, 22, y + 28, 68, true);
        else Glyphs.draw(c, "Notifications", 22, y + 28, 68, 0xFFFFFFFF);
        int main = on ? Look.ink : fg, small = on ? Look.ink & 0xCCFFFFFF : dim;
        label(c, DateFormat.getTimeFormat(getContext()).format(new Date(n.getPostTime())), w - 24, y + 48, 20, regular, small, Paint.Align.RIGHT, 0);
        label(c, Notices.title(n), 110, y + 52, 25, medium, main, Paint.Align.LEFT, w - 270);
        String more = pile.size() > 1 ? Text.t(pile.size() - 1 + " more") : "";
        label(c, Notices.body(n), 110, y + 88, 22, regular, small, Paint.Align.LEFT, w - (more.isEmpty() ? 140 : 270));
        if (!more.isEmpty()) label(c, more, w - 24, y + 88, 20, medium, small, Paint.Align.RIGHT, 0);
    }
}
