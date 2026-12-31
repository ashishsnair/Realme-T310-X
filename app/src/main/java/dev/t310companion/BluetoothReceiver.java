package dev.t310companion;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Listens for Bluetooth ACL, A2DP, and adapter state changes to keep the app and widget live. */
public class BluetoothReceiver extends BroadcastReceiver {
    private static final String ACTION_A2DP =
            "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED";

    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (ACTION_A2DP.equals(action)) {
            int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            if (state == BluetoothProfile.STATE_CONNECTED) {
                T310App.of(context).onBluetoothEvent(action, device);
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                T310App.of(context).onBluetoothEvent(BluetoothDevice.ACTION_ACL_DISCONNECTED, device);
            }
            return;
        }
        T310App.of(context).onBluetoothEvent(action, device);
    }
}
