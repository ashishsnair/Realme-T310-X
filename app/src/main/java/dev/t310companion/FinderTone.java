package dev.t310companion;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

/**
 * Plays a pulsing high-visibility locator chime over Bluetooth A2DP with true Left / Right / Both
 * stereo panning. Refuses to play if no Bluetooth A2DP audio output is connected, fades in over
 * the first 2 seconds, and always restores the user's previous media volume on stop.
 */
final class FinderTone {
    private static final int SAMPLE_RATE = 44100;
    private static final long AUTO_STOP_MS = 30_000L;

    interface Callback {
        void onStopped();
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean playing;
    private Thread thread;
    private AudioTrack track;
    private Integer savedVolume;
    private String activeSide = "none";
    private Callback callback;

    FinderTone(Context context) {
        this.context = context.getApplicationContext();
    }

    boolean isPlaying() {
        return playing;
    }

    String activeSide() {
        return activeSide;
    }

    private AudioDeviceInfo findBluetoothOutputDevice() {
        AudioManager am = context.getSystemService(AudioManager.class);
        if (am == null) return null;
        for (AudioDeviceInfo dev : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = dev.getType();
            if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                return dev;
            }
        }
        return null;
    }

    boolean isBluetoothAudioConnected() {
        return findBluetoothOutputDevice() != null;
    }

    /** Returns null on success, or a human-readable error message. */
    synchronized String start(final String side, final Callback onAutoStop) {
        if (!isBluetoothAudioConnected()) {
            return "Bluetooth audio is not connected to the earbuds.";
        }
        stop();

        final AudioManager am = context.getSystemService(AudioManager.class);
        if (am != null) {
            try {
                savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
            } catch (SecurityException ignored) {
                savedVolume = null;
            }
        }

        final float leftGain = "right".equals(side) ? 0f : 1f;
        final float rightGain = "left".equals(side) ? 0f : 1f;
        final AudioDeviceInfo btDevice = findBluetoothOutputDevice();
        final int minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        final int bufBytes = Math.max(minBuf, SAMPLE_RATE / 5 * 4);

        final AudioTrack at = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        if (btDevice != null) {
            at.setPreferredDevice(btDevice);
        }
        // Explicitly silence the opposite stereo channel at AudioTrack mixer level too
        at.setStereoVolume(leftGain, rightGain);

        track = at;
        activeSide = side;
        callback = onAutoStop;
        playing = true;
        main.postDelayed(autoStopTask, AUTO_STOP_MS);

        thread = new Thread("t310-finder-tone") {
            @Override
            public void run() {
                short[] pcm = new short[2048]; // 1024 stereo frames per chunk
                long frameIndex = 0;
                double phase = 0.0;
                try {
                    at.play();
                    while (playing) {
                        for (int i = 0; i < pcm.length; i += 2) {
                            double tSec = (double) frameIndex / SAMPLE_RATE;
                            // Pulsing locator beep: 3 sharp chirps per 0.9 s cycle (2.8 -> 3.6 kHz)
                            double cycle = tSec % 0.9;
                            boolean on = (cycle < 0.14)
                                    || (cycle >= 0.22 && cycle < 0.36)
                                    || (cycle >= 0.44 && cycle < 0.58);
                            double sample = 0.0;
                            if (on) {
                                double freq = 2900.0 + 700.0 * ((cycle % 0.14) / 0.14);
                                phase += 2.0 * Math.PI * freq / SAMPLE_RATE;
                                if (phase > 2.0 * Math.PI) phase -= 2.0 * Math.PI;
                                // Gentle 2-second ramp up to avoid startling the user
                                double ramp = Math.min(1.0, tSec / 2.0);
                                sample = Math.sin(phase) * (0.35 + 0.60 * ramp);
                            }
                            short l = (short) Math.max(-32767, Math.min(32767, sample * leftGain * 32767));
                            short r = (short) Math.max(-32767, Math.min(32767, sample * rightGain * 32767));
                            pcm[i] = l;
                            pcm[i + 1] = r;
                            frameIndex++;
                        }
                        if (!playing) break;
                        at.write(pcm, 0, pcm.length);
                    }
                } catch (IllegalStateException ignored) {
                    // Track was stopped
                }
            }
        };
        thread.start();
        return null;
    }

    private final Runnable autoStopTask = new Runnable() {
        @Override
        public void run() {
            if (playing) {
                Callback cb = callback;
                stop();
                if (cb != null) cb.onStopped();
            }
        }
    };

    synchronized void stop() {
        main.removeCallbacks(autoStopTask);
        boolean wasPlaying = playing;
        playing = false;
        activeSide = "none";
        callback = null;

        AudioTrack at = track;
        track = null;
        if (at != null) {
            try {
                at.pause();
                at.flush();
                at.stop();
            } catch (IllegalStateException ignored) {}
            at.release();
        }
        thread = null;

        if (savedVolume != null && (wasPlaying || savedVolume >= 0)) {
            AudioManager am = context.getSystemService(AudioManager.class);
            if (am != null) {
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
                } catch (SecurityException ignored) {}
            }
            savedVolume = null;
        }
    }
}
