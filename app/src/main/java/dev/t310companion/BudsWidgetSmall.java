package dev.t310companion;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.widget.RemoteViews;

/** 2x2 home-screen widget showing color-matched T310 buds with L/R battery bars. */
public class BudsWidgetSmall extends AppWidgetProvider {
    private static String lastSignature = "";

    static boolean hasAnyWidget(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        if (mgr == null) return false;
        return mgr.getAppWidgetIds(new ComponentName(ctx, BudsWidgetSmall.class)).length > 0;
    }

    static void refresh(T310App app) {
        Battery b = app.battery();
        String sig = app.isConnected() + "|" + app.activeColor() + "|"
                + b.left + "|" + b.right + "|"
                + b.chargingLeft + "|" + b.chargingRight;
        if (sig.equals(lastSignature)) return;
        lastSignature = sig;
        draw(app);
    }

    static int leftBudRes(String color) {
        if ("purple".equals(color)) return R.drawable.widget_bud_l_purple;
        if ("black".equals(color)) return R.drawable.widget_bud_l_black;
        return R.drawable.widget_bud_l_white;
    }

    static int rightBudRes(String color) {
        if ("purple".equals(color)) return R.drawable.widget_bud_r_purple;
        if ("black".equals(color)) return R.drawable.widget_bud_r_black;
        return R.drawable.widget_bud_r_white;
    }

    static int batIconRes(Integer pct, boolean charging) {
        if (pct == null) return R.drawable.widget_bat_empty;
        if (pct <= Battery.LOW && !charging) return R.drawable.widget_bat_low;
        return R.drawable.widget_bat_green;
    }

    static String formatPct(Integer val) {
        return val == null ? "—" : (val + "%");
    }

    static void draw(T310App app) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ComponentName cn = new ComponentName(app, BudsWidgetSmall.class);
        if (mgr == null || mgr.getAppWidgetIds(cn).length == 0) return;

        Battery b = app.battery();
        String color = app.activeColor();
        RemoteViews v = new RemoteViews(app.getPackageName(), R.layout.widget_small);

        v.setImageViewResource(R.id.ws_bud_left, leftBudRes(color));
        v.setImageViewResource(R.id.ws_bud_right, rightBudRes(color));

        v.setImageViewResource(R.id.ws_bat_icon_l, batIconRes(b.left, b.chargingLeft));
        v.setTextViewText(R.id.ws_bat_val_l, formatPct(b.left));
        v.setImageViewResource(R.id.ws_bat_icon_r, batIconRes(b.right, b.chargingRight));
        v.setTextViewText(R.id.ws_bat_val_r, formatPct(b.right));

        v.setOnClickPendingIntent(R.id.widget_small_root, app.openAppIntent());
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
