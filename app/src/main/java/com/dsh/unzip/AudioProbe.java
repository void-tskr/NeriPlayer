package com.dsh.unzip;

import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.RandomAccessFile;

/** 读取音频专业参数：编码、采样率、声道、码率、位深、时长。 */
final class AudioProbe {

    String codec = "未知";
    String mime = "";
    int sampleRate;
    int channels;
    int bitrate;
    int bitDepth; // 0 表示未知/不适用
    long durationMs;

    static AudioProbe probe(File f) {
        AudioProbe p = new AudioProbe();
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat fmt = ex.getTrackFormat(i);
                String m = fmt.getString(MediaFormat.KEY_MIME);
                if (m == null || !m.startsWith("audio/")) {
                    continue;
                }
                p.mime = m;
                p.codec = shortName(m);
                if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    p.sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                }
                if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    p.channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
                if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                    p.bitrate = fmt.getInteger(MediaFormat.KEY_BIT_RATE);
                }
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    p.durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000;
                }
                break;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                ex.release();
            } catch (Exception ignored) {
            }
        }
        String n = f.getName().toLowerCase(java.util.Locale.US);
        if (n.endsWith(".wav")) {
            readWav(f, p);
        } else if (n.endsWith(".flac")) {
            readFlac(f, p);
        }
        return p;
    }

    /** WAV：读 RIFF fmt 块，拿位深与 PCM 类型。 */
    private static void readWav(File f, AudioProbe p) {
        try {
            RandomAccessFile r = new RandomAccessFile(f, "r");
            byte[] head = new byte[4096];
            int n = r.read(head);
            r.close();
            if (n < 44) {
                return;
            }
            int pos = 12;
            while (pos + 8 < n) {
                String id = new String(head, pos, 4, "US-ASCII");
                int size = (head[pos + 4] & 0xFF) | ((head[pos + 5] & 0xFF) << 8)
                        | ((head[pos + 6] & 0xFF) << 16) | ((head[pos + 7] & 0xFF) << 24);
                if ("fmt ".equals(id)) {
                    int fmt = (head[pos + 8] & 0xFF) | ((head[pos + 9] & 0xFF) << 8);
                    int ch = (head[pos + 10] & 0xFF) | ((head[pos + 11] & 0xFF) << 8);
                    int sr = (head[pos + 12] & 0xFF) | ((head[pos + 13] & 0xFF) << 8)
                            | ((head[pos + 14] & 0xFF) << 16) | ((head[pos + 15] & 0xFF) << 24);
                    int bits = (head[pos + 22] & 0xFF) | ((head[pos + 23] & 0xFF) << 8);
                    p.sampleRate = sr;
                    p.channels = ch;
                    p.bitDepth = bits;
                    p.codec = fmt == 3 ? "PCM (float)" : "PCM";
                    if (sr > 0 && ch > 0 && bits > 0) {
                        p.bitrate = sr * ch * bits;
                    }
                    return;
                }
                pos += 8 + size + (size & 1);
            }
        } catch (Exception ignored) {
        }
    }

    /** FLAC：读 STREAMINFO，拿位深与总采样数。 */
    private static void readFlac(File f, AudioProbe p) {
        try {
            RandomAccessFile r = new RandomAccessFile(f, "r");
            byte[] head = new byte[64];
            int n = r.read(head);
            r.close();
            if (n < 42 || head[0] != 'f' || head[1] != 'L' || head[2] != 'a' || head[3] != 'C') {
                return;
            }
            int pos = 4;
            while (pos + 4 <= n) {
                int type = head[pos] & 0x7F;
                int len = ((head[pos + 1] & 0xFF) << 16) | ((head[pos + 2] & 0xFF) << 8)
                        | (head[pos + 3] & 0xFF);
                if (type == 0 && pos + 4 + 34 <= n) {
                    int b = pos + 4;
                    long sr = ((long) (head[b + 10] & 0xFF) << 12)
                            | ((head[b + 11] & 0xFF) << 4)
                            | ((head[b + 12] & 0xF0) >> 4);
                    int ch = ((head[b + 12] & 0x0E) >> 1) + 1;
                    int bps = (((head[b + 12] & 0x01) << 4) | ((head[b + 13] & 0xF0) >> 4)) + 1;
                    p.sampleRate = (int) sr;
                    p.channels = ch;
                    p.bitDepth = bps;
                    p.codec = "FLAC";
                    if (sr > 0 && ch > 0 && bps > 0) {
                        p.bitrate = (int) (sr * ch * bps);
                    }
                    return;
                }
                if ((head[pos] & 0x80) != 0) {
                    break;
                }
                pos += 4 + len;
            }
        } catch (Exception ignored) {
        }
    }

    private static String shortName(String mime) {
        if (mime.contains("mpeg")) {
            return "MP3";
        }
        if (mime.contains("mp4a") || mime.contains("aac")) {
            return "AAC";
        }
        if (mime.contains("flac")) {
            return "FLAC";
        }
        if (mime.contains("opus")) {
            return "Opus";
        }
        if (mime.contains("vorbis")) {
            return "Vorbis";
        }
        if (mime.contains("raw")) {
            return "PCM";
        }
        if (mime.contains("alac")) {
            return "ALAC";
        }
        return mime.replace("audio/", "").toUpperCase(java.util.Locale.US);
    }

    String sampleRateText() {
        if (sampleRate <= 0) {
            return "—";
        }
        return String.format(java.util.Locale.US, "%.1f kHz", sampleRate / 1000.0);
    }

    String bitDepthText() {
        if (bitDepth <= 0) {
            return (mime.contains("mpeg") || mime.contains("mp4a")) ? "不适用" : "—";
        }
        return bitDepth + " bit";
    }

    String bitrateText() {
        if (bitrate <= 0) {
            return "—";
        }
        return (bitrate / 1000) + " kbps";
    }

    String channelText() {
        if (channels <= 0) {
            return "—";
        }
        return channels == 1 ? "1 (单声道)" : channels == 2 ? "2 (立体声)" : channels + " 声道";
    }

    String durationText() {
        if (durationMs <= 0) {
            return "—";
        }
        long s = durationMs / 1000;
        return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
