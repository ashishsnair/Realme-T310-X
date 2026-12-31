package dev.t310companion;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.widget.RemoteViews;

/** 4x2 home-screen widget with Case/L/R batteries, color-matched buds, and ANC pill buttons. */
public class BudsWidgetWide extends AppWidgetProvider {
    private static String lastSignature = "";

    static boolean hasAnyWidget(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        if (mgr == null) return false;
        return mgr.getAppWidgetIds(new ComponentName(ctx, BudsWidgetWide.class)).length > 0;
    }

    static void refresh(T310App app) {
        Battery b = app.battery();
        String sig = app.isConnected() + "|" + app.mode() + "|" + app.activeColor() + "|"
                + b.left + "|" + b.right + "|" + b.box + "|"
                + b.chargingLeft + "|" + b.chargingRight + "|" + b.chargingBox;
        if (sig.equals(lastSignature)) return;
        lastSignature = sig;
        draw(app);
    }

    private static void styleButton(
            T310App app,
            RemoteViews v,
            int containerId,
            int iconId,
            int textId,
            boolean active) {
        int bgRes = active ? R.drawable.widget_btn_active_bg : R.drawable.widget_btn_idle_bg;
        int ink = app.getColor(active ? R.color.widget_btn_active_ink : R.color.widget_btn_idle_ink);
        v.setInt(containerId, "setBackgroundResource", bgRes);
        v.setTextColor(textId, ink);
        v.setInt(iconId, "setColorFilter", ink);
    }

    static void draw(T310App app) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ComponentName cn = new ComponentName(app, BudsWidgetWide.class);
        if (mgr == null || mgr.getAppWidgetIds(cn).length == 0) return;

        Battery b = app.battery();
        String color = app.activeColor();
        String mode = app.mode();
        boolean connected = app.isConnected();
        boolean ancActive = connected && mode != null && mode.startsWith("ANC");
        boolean transActive = connected && "TRANSPARENCY".equals(mode);
        boolean offActive = connected && "OFF".equals(mode);

        RemoteViews v = new RemoteViews(app.getPackageName(), R.layout.widget_wide);

        v.setImageViewResource(R.id.ww_bud_left, BudsWidgetSmall.leftBudRes(color));
        v.setImageViewResource(R.id.ww_bud_right, BudsWidgetSmall.rightBudRes(color));

        v.setImageViewResource(R.id.ww_bat_icon_c, BudsWidgetSmall.batIconRes(b.box, b.chargingBox));
        v.setTextViewText(R.id.ww_bat_val_c, BudsWidgetSmall.formatPct(b.box));
        v.setImageViewResource(R.id.ww_bat_icon_l, BudsWidgetSmall.batIconRes(b.left, b.chargingLeft));
        v.setTextViewText(R.id.ww_bat_val_l, BudsWidgetSmall.formatPct(b.left));
        v.setImageViewResource(R.id.ww_bat_icon_r, BudsWidgetSmall.batIconRes(b.right, b.chargingRight));
        v.setTextViewText(R.id.ww_bat_val_r, BudsWidgetSmall.formatPct(b.right));

        styleButton(app, v, R.id.ww_btn_anc, R.id.ww_ico_anc, R.id.ww_txt_anc, ancActive);
        styleButton(app, v, R.id.ww_btn_off, R.id.ww_ico_off, R.id.ww_txt_off, offActive);
        styleButton(app, v, R.id.ww_btn_trans, R.id.ww_ico_trans, R.id.ww_txt_trans, transActive);

        v.setOnClickPendingIntent(R.id.ww_buds_area, app.openAppIntent());
        v.setOnClickPendingIntent(R.id.ww_btn_anc, StatusService.setNoisePendingIntent(app, 10, "ANC"));
        v.setOnClickPendingIntent(R.id.ww_btn_off, StatusService.setNoisePendingIntent(app, 11, "OFF"));
        v.setOnClickPendingIntent(R.id.ww_btn_trans, StatusService.setNoisePendingIntent(app, 12, "TRANSPARENCY"));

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
