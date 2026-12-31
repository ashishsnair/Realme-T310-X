package dev.t310companion;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.widget.RemoteViews;

/** Minimal 2x1 pill home-screen widget displaying L/R circular battery rings, %, and TWS icon. */
public class BudsWidgetPill extends AppWidgetProvider {
    private static String lastSignature = "";

    static boolean hasAnyWidget(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        if (mgr == null) return false;
        return mgr.getAppWidgetIds(new ComponentName(ctx, BudsWidgetPill.class)).length > 0;
    }

    static void refresh(T310App app) {
        Battery b = app.battery();
        boolean dark = (app.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        String sig = dark + "|" + app.isConnected() + "|" + b.left + "|" + b.right + "|"
                + b.chargingLeft + "|" + b.chargingRight;
        if (sig.equals(lastSignature)) return;
        lastSignature = sig;
        draw(app);
    }

    private static Bitmap renderRing(T310App app, String label, Integer pct, boolean charging) {
        final int size = 240;
        final float stroke = 15f;
        final float pad = stroke / 2f + 6f;
        final Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        final float cx = size / 2f;
        final float cy = size / 2f;
        final RectF oval = new RectF(pad, pad, size - pad, size - pad);

        int trackColor = app.getColor(R.color.widget_ring_track);
        int fillColor = app.getColor(R.color.widget_ring_fill);
        int textColor = app.getColor(R.color.widget_text_ink);
        int centerBg = app.getColor(R.color.widget_ring_center_bg);
        int centerInk = app.getColor(R.color.widget_ring_center_ink);
        if (pct != null && pct <= Battery.LOW && !charging) {
            fillColor = 0xFFEF4444;
        }

        // Background track ring
        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(stroke);
        track.setColor(trackColor);
        c.drawOval(oval, track);

        // Active clockwise arc starting at 12 o'clock
        if (pct != null && pct > 0) {
            int clamped = Math.max(0, Math.min(100, pct));
            Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
            arc.setStyle(Paint.Style.STROKE);
            arc.setStrokeWidth(stroke);
            arc.setStrokeCap(Paint.Cap.BUTT);
            arc.setColor(fillColor);
            c.drawArc(oval, -90f, 360f * (clamped / 100f), false, arc);
        }

        // Percentage text inside upper half of the ring (matching reference layout)
        String pctStr = pct == null ? "—" : (pct + "%");
        Paint pctPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        pctPaint.setColor(textColor);
        pctPaint.setTextAlign(Paint.Align.CENTER);
        pctPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL));
        pctPaint.setTextSize(pct != null && pct == 100 ? 46f : 52f);
        Paint.FontMetrics pfm = pctPaint.getFontMetrics();
        float pctY = cy - 16f - (pfm.ascent + pfm.descent) / 2f;
        c.drawText(pctStr, cx, pctY, pctPaint);

        // L / R circular badge seated below percentage inside the ring
        float badgeCy = cy + 48f;
        float badgeR = 26f;
        Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
        circle.setStyle(Paint.Style.FILL);
        circle.setColor(centerBg);
        c.drawCircle(cx, badgeCy, badgeR, circle);

        Paint lblPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        lblPaint.setColor(centerInk);
        lblPaint.setTextAlign(Paint.Align.CENTER);
        lblPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        lblPaint.setTextSize(28f);
        Paint.FontMetrics lfm = lblPaint.getFontMetrics();
        float lblY = badgeCy - (lfm.ascent + lfm.descent) / 2f;
        c.drawText(label, cx, lblY, lblPaint);

        return bmp;
    }

    static void draw(T310App app) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ComponentName cn = new ComponentName(app, BudsWidgetPill.class);
        if (mgr == null || mgr.getAppWidgetIds(cn).length == 0) return;

        Battery b = app.battery();
        RemoteViews v = new RemoteViews(app.getPackageName(), R.layout.widget_pill);
        v.setImageViewBitmap(R.id.wp_ring_l, renderRing(app, "L", b.left, b.chargingLeft));
        v.setImageViewBitmap(R.id.wp_ring_r, renderRing(app, "R", b.right, b.chargingRight));
        v.setImageViewResource(R.id.wp_tws_icon, R.drawable.ic_widget_tws);
        v.setOnClickPendingIntent(R.id.widget_pill_root, app.openAppIntent());
        mgr.updateAppWidget(cn, v);
    }

    @Override
    public void onEnabled(Context context) {
        lastSignature = "";
        T310App app = T310App.of(context);
        draw(app);
        app.syncForWidget();
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        lastSignature = "";
        T310App app = T310App.of(context);
        draw(app);
        app.syncForWidget();
    }
}
