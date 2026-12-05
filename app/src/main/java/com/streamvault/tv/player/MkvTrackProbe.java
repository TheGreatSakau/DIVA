package com.streamvault.tv.player;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight (< 3ms) Matroska (MKV) EBML TrackEntry header reader.
 * Extracts container-level audio metadata (FlagOriginal 0x55AE, ISO-639/BCP-47 language,
 * channel count, default flag) directly from the first 256 KB of a local MKV file so DIVA
 * can accurately identify original audio tracks even when third-party rip labels omit it.
 */
public class MkvTrackProbe {

    public static class AudioTrackInfo {
        public String language;     // 0x22B59C (ISO-639-2, e.g. "mal", "kan", "tam", "eng")
        public String languageIetf; // 0x22B59D (BCP-47, e.g. "ml", "kn", "ta", "en")
        public String name;         // 0x536E
        public String codecId;      // 0x86
        public int channels;        // 0xE1 -> 0x9F
        public boolean isDefault = true;
        public boolean isOriginal = false;

        public String getBestLanguageCode() {
            if (languageIetf != null && !languageIetf.isEmpty()) return languageIetf;
            return language;
        }
    }

    public static class ProbeResult {
        public final List<AudioTrackInfo> audioTracks = new ArrayList<>();
        public String originalLanguageCode; // Language code of track with Matroska FlagOriginal=1
    }

    private static final int MAX_PROBE_BYTES = 262_144; // 256 KB

    public static ProbeResult probeLocalMkv(String filePath) {
        ProbeResult result = new ProbeResult();
        if (filePath == null || filePath.isEmpty()) return result;
        if (filePath.startsWith("http://") || filePath.startsWith("https://")) return result;
        String cleanPath = filePath.startsWith("file://") ? filePath.substring(7) : filePath;
        File file = new File(cleanPath);
        if (!file.exists() || !file.isFile() || file.length() < 64) return result;

        byte[] data;
        try (FileInputStream fis = new FileInputStream(file)) {
            int toRead = (int) Math.min(MAX_PROBE_BYTES, file.length());
            byte[] buf = new byte[toRead];
            int offset = 0;
            while (offset < toRead) {
                int r = fis.read(buf, offset, toRead - offset);
                if (r <= 0) break;
                offset += r;
            }
            if (offset < 32) return result;
            // Verify EBML magic bytes: 0x1A 0x45 0xDF 0xA3
            if ((buf[0] & 0xFF) != 0x1A || (buf[1] & 0xFF) != 0x45
                    || (buf[2] & 0xFF) != 0xDF || (buf[3] & 0xFF) != 0xA3) {
                return result;
            }
            data = buf;
            parseTracksElement(data, offset, result);
        } catch (Throwable ignored) {}
        return result;
    }

    private static void parseTracksElement(byte[] data, int len, ProbeResult out) {
        // Locate real Matroska Tracks element (0x16 0x54 0xAE 0x6B), skipping SeekID refs inside SeekHead
        int idx = -1;
        for (int i = 0; i <= len - 4; i++) {
            if ((data[i] & 0xFF) == 0x16 && (data[i + 1] & 0xFF) == 0x54
                    && (data[i + 2] & 0xFF) == 0xAE && (data[i + 3] & 0xFF) == 0x6B) {
                if (i >= 3 && (data[i - 3] & 0xFF) == 0x53 && (data[i - 2] & 0xFF) == 0xAB && (data[i - 1] & 0xFF) == 0x84) {
                    continue; // Inside SeekHead SeekID
                }
                idx = i;
                break;
            }
        }
        if (idx < 0) return;

        int[] pos = new int[]{idx};
        long tracksId = readVint(data, len, pos, true);
        long tracksSize = readVint(data, len, pos, false);
        if (tracksId < 0 || tracksSize < 0) return;

        int tracksEnd = (int) Math.min(len, pos[0] + tracksSize);
        while (pos[0] < tracksEnd) {
            long eid = readVint(data, tracksEnd, pos, true);
            long esize = readVint(data, tracksEnd, pos, false);
            if (eid < 0 || esize < 0) break;
            int entryEnd = (int) Math.min(tracksEnd, pos[0] + esize);

            if (eid == 0xAE) { // TrackEntry
                int trackType = -1;
                AudioTrackInfo info = new AudioTrackInfo();
                int[] p = new int[]{pos[0]};
                while (p[0] < entryEnd) {
                    long subId = readVint(data, entryEnd, p, true);
                    long subSize = readVint(data, entryEnd, p, false);
                    if (subId < 0 || subSize < 0) break;
                    int subEnd = (int) Math.min(entryEnd, p[0] + subSize);
                    int subLen = subEnd - p[0];

                    if (subId == 0x83) { // TrackType (2 = Audio)
                        trackType = (int) readUint(data, p[0], subLen);
                    } else if (subId == 0x22B59C) { // Language (ISO-639-2)
                        info.language = readUtf8(data, p[0], subLen);
                    } else if (subId == 0x22B59D) { // LanguageIETF (BCP-47)
                        info.languageIetf = readUtf8(data, p[0], subLen);
                    } else if (subId == 0x536E) { // Name
                        info.name = readUtf8(data, p[0], subLen);
                    } else if (subId == 0x86) { // CodecID
                        info.codecId = readUtf8(data, p[0], subLen);
                    } else if (subId == 0x88) { // FlagDefault
                        info.isDefault = readUint(data, p[0], subLen) != 0;
                    } else if (subId == 0x55AE) { // FlagOriginal
                        info.isOriginal = readUint(data, p[0], subLen) != 0;
                    } else if (subId == 0xE1) { // Audio sub-element
                        int[] ap = new int[]{p[0]};
                        while (ap[0] < subEnd) {
                            long aid = readVint(data, subEnd, ap, true);
                            long asz = readVint(data, subEnd, ap, false);
                            if (aid < 0 || asz < 0) break;
                            int aEnd = (int) Math.min(subEnd, ap[0] + asz);
                            if (aid == 0x9F) { // Channels
                                info.channels = (int) readUint(data, ap[0], aEnd - ap[0]);
                            }
                            ap[0] = aEnd;
                        }
                    }
                    p[0] = subEnd;
                }

                if (trackType == 2) {
                    out.audioTracks.add(info);
                    if (info.isOriginal && out.originalLanguageCode == null) {
                        String code = info.getBestLanguageCode();
                        if (code != null && !code.isEmpty() && !"und".equalsIgnoreCase(code)) {
                            out.originalLanguageCode = code;
                        }
                    }
                }
            }
            pos[0] = entryEnd;
        }
    }

    private static long readVint(byte[] data, int limit, int[] pos, boolean keepMarker) {
        if (pos[0] >= limit) return -1;
        int b = data[pos[0]] & 0xFF;
        int mask = 0x80;
        int length = 1;
        while (length <= 8 && (b & mask) == 0) {
            mask >>= 1;
            length++;
        }
        if (length > 8 || pos[0] + length > limit) {
            pos[0] = limit;
            return -1;
        }
        long val = keepMarker ? b : (b & (mask - 1));
        for (int i = 1; i < length; i++) {
            val = (val << 8) | (data[pos[0] + i] & 0xFF);
        }
        pos[0] += length;
        return val;
    }

    private static long readUint(byte[] data, int start, int len) {
        long val = 0;
        for (int i = 0; i < len && i < 8; i++) {
            val = (val << 8) | (data[start + i] & 0xFF);
        }
        return val;
    }

    private static String readUtf8(byte[] data, int start, int len) {
        if (len <= 0) return "";
        int actual = len;
        while (actual > 0 && data[start + actual - 1] == 0) actual--;
        return new String(data, start, actual, StandardCharsets.UTF_8).trim();
    }
}
