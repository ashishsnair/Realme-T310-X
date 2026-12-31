package dev.t310companion;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.audiofx.LoudnessEnhancer;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;

/**
 * Plays a high-visibility locator tone over Bluetooth A2DP with true Left / Right / Both stereo
 * panning. Supports both the synthesized pulsing chime and the looped boosted high-pitch clip.
 * Always refuses to play when Bluetooth audio is disconnected and restores media volume on stop.
 */
final class FinderTone {
    static final String MODE_CHIME = "chime";
    static final String MODE_HIGH_PITCH = "high_pitch";

    private static final int SAMPLE_RATE = 44100;
    private static final long AUTO_STOP_MS = 30_000L;
    private static final int HIGH_PITCH_BOOST_MB = 300; // +3 dB on top of normalized 0 dB asset

    interface Callback {
        void onStopped();
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean playing;
    private Thread thread;
    private AudioTrack track;
    private MediaPlayer player;
    private LoudnessEnhancer enhancer;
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
    synchronized String start(final String side, final String mode, final Callback onAutoStop) {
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

        if (MODE_HIGH_PITCH.equals(mode)) {
            String err = startHighPitch(btDevice, leftGain, rightGain);
            if (err != null) {
                restoreVolume();
                return err;
            }
        } else {
            startChime(btDevice, leftGain, rightGain);
        }

        activeSide = side;
        callback = onAutoStop;
        playing = true;
        main.postDelayed(autoStopTask, AUTO_STOP_MS);
        return null;
    }

    private String startHighPitch(AudioDeviceInfo btDevice, float leftGain, float rightGain) {
        try {
            android.content.res.AssetFileDescriptor afd =
                    context.getResources().openRawResourceFd(R.raw.finder_high_pitch);
            if (afd == null) return "High-pitch finder audio missing.";
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mp.setLooping(true);
            mp.prepare();
            if (btDevice != null) {
                mp.setPreferredDevice(btDevice);
            }
            mp.setVolume(leftGain, rightGain);

            try {
                LoudnessEnhancer le = new LoudnessEnhancer(mp.getAudioSessionId());
                le.setTargetGain(HIGH_PITCH_BOOST_MB);
                le.setEnabled(true);
                enhancer = le;
            } catch (RuntimeException ignored) {
                enhancer = null;
            }

            mp.start();
            player = mp;
            return null;
        } catch (IOException | RuntimeException e) {
            return "Unable to play high-pitch audio: " + e.getMessage();
        }
    }

    private void startChime(AudioDeviceInfo btDevice, final float leftGain, final float rightGain) {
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
        at.setStereoVolume(leftGain, rightGain);

        track = at;
        thread = new Thread("t310-finder-tone") {
            @Override
            public void run() {
                short[] pcm = new short[2048];
                long frameIndex = 0;
                double phase = 0.0;
                try {
                    at.play();
                    while (playing) {
                        for (int i = 0; i < pcm.length; i += 2) {
                            double tSec = (double) frameIndex / SAMPLE_RATE;
                            double cycle = tSec % 0.9;
                            boolean on = (cycle < 0.14)
                                    || (cycle >= 0.22 && cycle < 0.36)
                                    || (cycle >= 0.44 && cycle < 0.58);
                            double sample = 0.0;
                            if (on) {
                                double freq = 2900.0 + 700.0 * ((cycle % 0.14) / 0.14);
                                phase += 2.0 * Math.PI * freq / SAMPLE_RATE;
                                if (phase > 2.0 * Math.PI) phase -= 2.0 * Math.PI;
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
                } catch (IllegalStateException ignored) {}
            }
        };
        thread.start();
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

    private void restoreVolume() {
        if (savedVolume != null) {
            AudioManager am = context.getSystemService(AudioManager.class);
            if (am != null) {
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
                } catch (SecurityException ignored) {}
            }
            savedVolume = null;
        }
    }

    synchronized void stop() {
        main.removeCallbacks(autoStopTask);
        boolean wasPlaying = playing;
        playing = false;
        activeSide = "none";
        callback = null;

        LoudnessEnhancer le = enhancer;
        enhancer = null;
        if (le != null) {
            try {
                le.setEnabled(false);
                le.release();
            } catch (RuntimeException ignored) {}
        }

        MediaPlayer mp = player;
        player = null;
        if (mp != null) {
            try {
                if (mp.isPlaying()) mp.stop();
            } catch (IllegalStateException ignored) {}
            mp.release();
        }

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

        if (wasPlaying || savedVolume != null) {
            restoreVolume();
        }
    }
}
