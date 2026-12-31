package dev.t310companion;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile cycling ANC -> Transparency -> Normal on realme Buds T310. */
public class NoiseTile extends TileService implements T310App.Watcher {
    @Override
    public void onStartListening() {
        T310App app = T310App.of(this);
        app.watch(this);
        if (!app.isConnected()) app.connectIfAllowed();
        onChanged();
    }

    @Override
    public void onStopListening() {
        T310App.of(this).unwatch(this);
    }

    @Override
    public void onChanged() {
        Tile tile = getQsTile();
        if (tile == null) return;
        T310App app = T310App.of(this);
        boolean connected = app.isConnected();
        String mode = app.mode();
        boolean active = connected && mode != null && !"OFF".equals(mode);
        String subtitle = connected
                ? getString(Modes.label(mode))
                : getString(R.string.status_disconnected);

        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(getString(R.string.tile_label));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.setSubtitle(subtitle);
        } else {
            tile.setLabel(subtitle);
        }
        tile.updateTile();
    }

    @Override
    public void onClick() {
        T310App app = T310App.of(this);
        if (app.isConnected()) {
            app.cycleNoise();
        } else {
            openApp();
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @SuppressWarnings("deprecation")
    private void openApp() {
        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                    PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
