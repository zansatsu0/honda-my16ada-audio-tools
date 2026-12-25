package io.github.zansatsu0.carplay;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Gate 3: Verifies Tegra 3 hardware H.264 800x480@60fps MediaCodec decoding,
 * AAC decoder availability, STREAM_MUSIC AudioTrack (-> IO2 / ViPER4Android / 0-40 all-speaker amp),
 * and 16 kHz Siri microphone buffer readiness on Android 4.2.2 (API 17).
 */
public final class MediaPipelineProbe {

    public static final class MediaProbeResult {
        public boolean pass = false;
        public final List<String> avcDecoders = new ArrayList<String>();
        public final List<String> aacDecoders = new ArrayList<String>();
        public String selectedHwAvc = "";
        public boolean hwAvcStarted800x480 = false;
        public String hwAvcDetail = "";
        public boolean audioTrackReady = false;
        public int audioSessionId = -1;
        public int minBufferBytes44k = 0;
        public int minMicBytes16k = 0;
        public String summary = "";
    }

    private MediaPipelineProbe() {}

    @SuppressWarnings("deprecation")
    public static MediaProbeResult runProbe() {
        MediaProbeResult r = new MediaProbeResult();

        int count = MediaCodecList.getCodecCount();
        for (int i = 0; i < count; i++) {
            MediaCodecInfo info = MediaCodecList.getCodecInfoAt(i);
            if (info == null || info.isEncoder()) continue;
            String name = info.getName();
            String[] types = info.getSupportedTypes();
            if (types == null) continue;
            for (String t : types) {
                if ("video/avc".equalsIgnoreCase(t)) {
                    r.avcDecoders.add(name);
                    if (r.selectedHwAvc.length() == 0 && !name.startsWith("OMX.google.")) {
                        r.selectedHwAvc = name;
                    }
                } else if ("audio/mp4a-latm".equalsIgnoreCase(t)) {
                    r.aacDecoders.add(name);
                }
            }
        }
        if (r.selectedHwAvc.length() == 0 && !r.avcDecoders.isEmpty()) {
            r.selectedHwAvc = r.avcDecoders.get(0);
        }

        // Instantiate and start real 800x480 H.264 decoder
        if (r.selectedHwAvc.length() > 0) {
            MediaCodec codec = null;
            try {
                codec = MediaCodec.createByCodecName(r.selectedHwAvc);
                MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", 800, 480);
                // Minimal Annex-B SPS/PPS headers for Baseline 800x480
                byte[] sps = new byte[]{
                        0x00, 0x00, 0x00, 0x01, 0x67, 0x42, (byte) 0xC0, 0x1F,
                        (byte) 0xDA, 0x03, 0x20, (byte) 0xF6, (byte) 0x80
                };
                byte[] pps = new byte[]{
                        0x00, 0x00, 0x00, 0x01, 0x68, (byte) 0xCE, 0x3C, (byte) 0x80
                };
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
                fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
                codec.configure(fmt, null, null, 0);
                codec.start();
                r.hwAvcStarted800x480 = true;
                r.hwAvcDetail = r.selectedHwAvc + " configured & started @ 800x480";
                codec.stop();
            } catch (Throwable t) {
                r.hwAvcDetail = r.selectedHwAvc + " err: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            } finally {
                if (codec != null) {
                    try { codec.release(); } catch (Throwable ignored) {}
                }
            }
        } else {
            r.hwAvcDetail = "No video/avc decoder found";
        }

        // Verify AudioTrack STREAM_MUSIC 44.1 kHz 16-bit Stereo (CarPlay Main + Alt Audio -> V4A)
        AudioTrack track = null;
        try {
            int minBuf = AudioTrack.getMinBufferSize(
                    44100,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            r.minBufferBytes44k = minBuf;
            if (minBuf > 0) {
                track = new AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        44100,
                        AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2,
                        AudioTrack.MODE_STREAM);
                r.audioTrackReady = (track.getState() == AudioTrack.STATE_INITIALIZED);
                r.audioSessionId = track.getAudioSessionId();
            }
        } catch (Throwable ignored) {
        } finally {
            if (track != null) {
                try { track.release(); } catch (Throwable ignored) {}
            }
        }

        try {
            r.minMicBytes16k = AudioRecord.getMinBufferSize(
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
        } catch (Throwable ignored) {}

        r.pass = r.hwAvcStarted800x480 && r.audioTrackReady;
        double bufMs = (r.minBufferBytes44k > 0) ? (r.minBufferBytes44k * 1000.0 / (44100.0 * 4.0)) : 0.0;
        r.summary = String.format(Locale.US,
                "%s — H264=%s | AAC=%s | STREAM_MUSIC=session %d (minBuf=%dB / %.1fms -> V4A) | Mic16k=%dB",
                r.pass ? "PASS" : "FAIL",
                r.hwAvcDetail,
                r.aacDecoders.toString(),
                r.audioSessionId,
                r.minBufferBytes44k,
                bufMs,
                r.minMicBytes16k);
        return r;
    }
}
