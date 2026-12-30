package com.tvbox.android44.feature.live;

import com.bu.cc.tv.NativeCmgDecryptor;

import java.util.Arrays;

/**
 * Pure-Java port of cmg_driver2.c (auto mode): decrypts CMG-encrypted H.264 inside an MPEG-TS
 * segment by calling the native CMG runtime (yangshipin.so / NativeCmgDecryptor) NAL by NAL.
 *
 * Mirrors the C driver: TS packet scan -> PES payload collection -> Annex-B NAL walk ->
 * SPS probe (live decode flag) + VCL (type 1/5) decodeNalRangeInPlace -> compaction -> TS writeback.
 */
public final class YangshipinTsDecryptor {
    private static final String TAG = "YspCmg";

    private final String playerTag;
    // NativeWasmTv restarts the CMG wasm runtime every 150 VCL NALs at an SPS boundary.
    // We reset the runtime per segment anyway (see decrypt()), so this is just a safety bound.
    private final int vclBudget = 150;

    // runtime state, mirrors Ctx
    private int vclSinceRestart;
    private boolean liveVideoDecodeEnabled;
    private int stepCalls;
    private int decodeCalls;
    private int decodeOk;
    private int decodeFail;
    private int spsCalls;

    public YangshipinTsDecryptor(String playerTag) {
        this.playerTag = playerTag;
    }

    /** Decrypt one TS segment in place-ish (returns a new array identical to cmg_driver2's output). */
    public synchronized byte[] decrypt(byte[] input) {
        if (input == null || input.length < 188) return null;
        if (!NativeCmgDecryptor.ensureLoaded()) return null;
        byte[] ts = Arrays.copyOf(input, input.length);
        int sz = ts.length;
        int vpid = findVideoPid(ts, sz);
        if (vpid < 0) return null;

        // Fresh runtime per segment. IMPORTANT: the native runtime is process-global; after the
        // first segment g_initialized stays true, and configureRuntimeForProbe is silently IGNORED
        // ("already initialized") unless we resetRuntimeForProbe() first. Without the reset,
        // segment 2+ was decrypted with stale CMG wasm state -> garbage H.264 -> green screen.
        resetState();
        NativeCmgDecryptor.setClockForProbe(System.currentTimeMillis());
        NativeCmgDecryptor.resetRuntimeForProbe();
        NativeCmgDecryptor.configureLocationForProbe("https://www.yangshipin.cn/tv/home");
        NativeCmgDecryptor.configureRuntimeForProbe(playerTag, 0);
        if (!NativeCmgDecryptor.initializeRuntimeForProbe()) return null;

        // PES accumulator
        byte[] pesBytes = new byte[2 * 1024 * 1024];
        int pesLen = 0;
        int headerOffset = -1;
        int headerLength = 0;
        int packetLength = 0;
        int[] packetOffsets = new int[65536];
        int[] transportOffsets = new int[65536];
        int slotCount = 0;

        for (int off = 0; off + 188 <= sz; off += 188) {
            if (ts[off] != 0x47) continue;
            int pid = ((ts[off + 1] & 0x1f) << 8) | (ts[off + 2] & 0xff);
            if (pid != vpid) continue;
            int p = payloadOffset(ts, off);
            if (p < 0) continue;
            boolean pusi = (ts[off + 1] & 0x40) != 0;
            if (pusi) {
                if (pesLen > 0) {
                    int dl = decryptPesNals(ts, pesBytes, pesLen);
                    writebackPes(ts, packetOffsets, transportOffsets, slotCount, headerOffset, headerLength, packetLength, pesBytes, dl);
                }
                pesLen = 0; slotCount = 0; headerOffset = -1;
                if (p + 9 <= off + 188 && ts[p] == 0 && ts[p + 1] == 0 && ts[p + 2] == 1) {
                    headerLength = 9 + (ts[p + 8] & 0xff);
                    packetLength = ((ts[p + 4] & 0xff) << 8) | (ts[p + 5] & 0xff);
                    headerOffset = p;
                    int remain = packetLength > 0 ? packetLength - (headerLength - 6) : -1;
                    int avail = off + 188 - (p + headerLength);
                    int take = avail;
                    if (remain >= 0 && remain < avail) take = remain;
                    if (take > 0) System.arraycopy(ts, p + headerLength, pesBytes, 0, take);
                    pesLen = take;
                    packetOffsets[0] = off; transportOffsets[0] = p + headerLength; slotCount = 1;
                }
            } else if (pesLen > 0 && headerOffset >= 0) {
                int take = off + 188 - p;
                if (pesLen + take <= pesBytes.length) {
                    System.arraycopy(ts, p, pesBytes, pesLen, take);
                    if (slotCount < 65536) {
                        packetOffsets[slotCount] = off; transportOffsets[slotCount] = p; slotCount++;
                    }
                    pesLen += take;
                }
            }
        }
        if (pesLen > 0 && headerOffset >= 0) {
            int dl = decryptPesNals(ts, pesBytes, pesLen);
            writebackPes(ts, packetOffsets, transportOffsets, slotCount, headerOffset, headerLength, packetLength, pesBytes, dl);
        }
        if (decodeCalls == 0) return null;   // not a CMG stream / nothing decrypted
        normalizeVideoContinuityCounters(ts, vpid);
        return ts;
    }

    private void resetState() {
        vclSinceRestart = 0;
        liveVideoDecodeEnabled = false;
        stepCalls = 0;
        decodeCalls = 0; decodeOk = 0; decodeFail = 0; spsCalls = 0;
    }

    private void restartRuntime() {
        NativeCmgDecryptor.setClockForProbe(System.currentTimeMillis());
        NativeCmgDecryptor.resetRuntimeForProbe();
        NativeCmgDecryptor.initializeRuntimeForProbe();
        liveVideoDecodeEnabled = false;
        vclSinceRestart = 0;
    }

    private int updateSession(int nalType) {
        NativeCmgDecryptor.setPlayerTagForProbe(playerTag);
        NativeCmgDecryptor.setClockForProbe(System.currentTimeMillis());
        int tag = NativeCmgDecryptor.updateSessionForProbe();
        if (tag != 0) NativeCmgDecryptor.setUpdateTagForProbe(tag);
        return tag;
    }

    /** Decrypt all NALs of one PES payload with compaction; returns new payload length. */
    private int decryptPesNals(byte[] ts, byte[] d, int len) {
        int outOff = 0, writeOff = 0;
        boolean compacting = false;
        int off = findStart(d, 0, len);
        while (off < len) {
            if (off + 3 >= len) break;
            int prefix = (d[off + 2] == 1) ? 3 : 4;
            int ns = off + prefix;
            if (ns >= len) break;
            int ne = findStart(d, ns + 1, len);
            int nt = d[ns] & 0x1f;
            int replacement = -1;

            if (nt == 7 && vclSinceRestart >= vclBudget) restartRuntime();
            updateSession(nt);

            if (nt == 7) {
                int nl = ne - ns;
                byte[] nal = Arrays.copyOfRange(d, ns, ne);
                byte[] dec = NativeCmgDecryptor.decodeNalForProbe(nal, true, true);
                spsCalls++; stepCalls++;
                if (dec != null) {
                    if (!liveVideoDecodeEnabled && dec.length > 2) {
                        liveVideoDecodeEnabled = ((dec[2] & 3) == 1) || ((dec[2] & 3) == 2);
                    }
                    if (dec.length < nl) replacement = dec.length;
                }
                // SPS compatibility (NativeWasmTv h264SpsCompatibility, default true): clear the
                // constraint_set flags in the SPS byte after profile_idc (0x01 -> 0x00), so the
                // codec is reported as avc1.640029 instead of avc1.640129. Hardware decoders on
                // phones reject/garble the raw constraint byte (green screen).
                if (ne > ns + 3) {
                    int before = d[ns + 2] & 0xff;
                    int after = before & 0xfc;
                    if (before != after) d[ns + 2] = (byte) after;
                }
            } else if (liveVideoDecodeEnabled && (nt == 1 || nt == 5)) {
                int nl = ne - ns;
                byte[] copy = Arrays.copyOf(d, len);
                int dl = NativeCmgDecryptor.decodeNalRangeInPlace(copy, ns, nl, true, true);
                decodeCalls++;
                if (dl >= 0) {
                    decodeOk++;
                    System.arraycopy(copy, 0, d, 0, Math.min(copy.length, d.length));
                    if (dl < nl) replacement = dl;
                } else {
                    decodeFail++;
                }
            }
            if (nt == 1 || nt == 5) vclSinceRestart++;

            if (replacement >= 0 && replacement < ne - ns) compacting = true;
            if (compacting) {
                // outOff <= writeOff always, so copy direction is to the left: a forward
                // arraycopy is safe and mirrors C memmove.
                int gap = ns - writeOff;
                System.arraycopy(d, writeOff, d, outOff, gap);
                outOff += gap;
                int count = (replacement < 0) ? (ne - ns) : replacement;
                System.arraycopy(d, ns, d, outOff, count);
                outOff += count;
                writeOff = ne;
            }
            off = ne;
        }
        if (compacting) {
            int tail = len - writeOff;
            System.arraycopy(d, writeOff, d, outOff, tail);
            len = outOff + tail;
        }
        return len;
    }

    private void writebackPes(byte[] ts, int[] packetOffsets, int[] transportOffsets, int slotCount,
                              int headerOffset, int headerLength, int packetLength, byte[] data, int dataLen) {
        if (headerOffset >= 0 && packetLength != 0) {
            int updated = dataLen + headerLength - 6;
            if (updated > 0 && updated <= 0xffff) {
                ts[headerOffset + 4] = (byte) ((updated >> 8) & 0xff);
                ts[headerOffset + 5] = (byte) (updated & 0xff);
            }
        }
        int dataOff = 0;
        for (int s = 0; s < slotCount; s++) {
            int po = packetOffsets[s];
            int to = transportOffsets[s];
            int pe = po + 188;
            int capacity = pe - to;
            int remaining = dataLen - dataOff;
            int count = Math.min(capacity, Math.max(remaining, 0));
            if (count == capacity) {
                System.arraycopy(data, dataOff, ts, to, count);
                dataOff += count;
                continue;
            }
            for (int i = po + 4; i < pe; i++) ts[i] = (byte) 0xff;
            int header = ts[po + 3] & 0xff;
            if (count <= 0) {
                ts[po + 1] = (byte) (ts[po + 1] & ~0x40);
                ts[po + 3] = (byte) ((header & 0xcf) | 0x20);
                ts[po + 4] = (byte) 183; ts[po + 5] = 0;
            } else {
                int payloadOff = pe - count;
                int adaptLen = payloadOff - po - 5;
                ts[po + 3] = (byte) ((header & 0xcf) | 0x30);
                ts[po + 4] = (byte) adaptLen;
                if (adaptLen > 0) ts[po + 5] = 0;
                System.arraycopy(data, dataOff, ts, payloadOff, count);
                dataOff += count;
            }
        }
    }

    /**
     * After TS writeback the adaptation-field layout may change (a packet loses or gains payload),
     * so continuity counters must be recomputed as NativeWasmTv's normalizeVideoContinuityCounters
     * does: payload packets increment the counter, adaptation-only packets keep it.
     */
    private static void normalizeVideoContinuityCounters(byte[] ts, int videoPid) {
        int lastCounter = -1;
        for (int packetOffset = 0; packetOffset + 188 <= ts.length; packetOffset += 188) {
            if (ts[packetOffset] != 0x47) continue;
            int pid = ((ts[packetOffset + 1] & 0x1f) << 8) | (ts[packetOffset + 2] & 0xff);
            if (pid != videoPid) continue;
            int adaptationControl = (ts[packetOffset + 3] >> 4) & 3;
            boolean hasPayload = (adaptationControl & 1) != 0;
            int originalCounter = ts[packetOffset + 3] & 0x0f;
            int nextCounter;
            if (lastCounter < 0) nextCounter = originalCounter;
            else if (hasPayload) nextCounter = (lastCounter + 1) & 0x0f;
            else nextCounter = lastCounter;
            if (originalCounter != nextCounter) {
                ts[packetOffset + 3] = (byte) ((ts[packetOffset + 3] & 0xf0) | nextCounter);
            }
            lastCounter = nextCounter;
        }
    }

    private static int payloadOffset(byte[] ts, int off) {
        int afc = (ts[off + 3] >> 4) & 3;
        if ((afc & 1) == 0) return -1;
        int p = off + 4;
        if ((afc & 2) != 0) p += 1 + (ts[p] & 0xff);
        return p < off + 188 ? p : -1;
    }

    private static int findVideoPid(byte[] ts, int len) {
        int pmt = -1;
        for (int off = 0; off + 188 <= len; off += 188) {
            if (ts[off] != 0x47) continue;
            int pid = ((ts[off + 1] & 0x1f) << 8) | (ts[off + 2] & 0xff);
            boolean pusi = (ts[off + 1] & 0x40) != 0;
            int p = payloadOffset(ts, off);
            if (p < 0 || !pusi) continue;
            int ptr = ts[p] & 0xff;
            int s = p + 1 + ptr;
            if (s + 3 > off + 188) continue;
            int slen = ((ts[s + 1] & 0x0f) << 8) | (ts[s + 2] & 0xff);
            int send = s + 3 + slen;
            if (send > off + 188) send = off + 188;
            if (pid == 0) {
                for (int i = s + 8; i + 4 <= send - 4; i += 4) {
                    int prog = ((ts[i] & 0xff) << 8) | (ts[i + 1] & 0xff);
                    if (prog != 0) { pmt = ((ts[i + 2] & 0x1f) << 8) | (ts[i + 3] & 0xff); break; }
                }
            } else if (pid == pmt && pmt >= 0) {
                if ((ts[s] & 0xff) != 2) continue;
                int pil = ((ts[s + 10] & 0x0f) << 8) | (ts[s + 11] & 0xff);
                int i = s + 12 + pil;
                while (i + 5 <= send - 4) {
                    int st = ts[i] & 0xff;
                    int ep = ((ts[i + 1] & 0x1f) << 8) | (ts[i + 2] & 0xff);
                    int il = ((ts[i + 3] & 0x0f) << 8) | (ts[i + 4] & 0xff);
                    if (st == 0x1b || st == 0x24) return ep;
                    i += 5 + il;
                }
            }
        }
        return -1;
    }

    private static int findStart(byte[] d, int from, int len) {
        for (int i = from; i + 3 < len; i++) {
            if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) return i;
            if (i + 4 < len && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 0 && d[i + 3] == 1) return i;
        }
        return len;
    }
}
