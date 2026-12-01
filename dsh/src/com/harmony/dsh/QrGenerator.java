package com.harmony.dsh;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.util.Log;

/**
 * QR 生成 — 纯 Java QR Code Model 2 + Reed-Solomon 纠错 (Level M)。
 * 适配电视大屏: 高对比黑白块, 无依赖(手写 port, 参考 Nayuki QR 库算法)。
 * 仅需编码 ASCII/UTF-8 URL, 容量足够。
 */
public final class QrGenerator {
    private static final String TAG = "HarmonyDsh";

    // ── Galois 域 GF(256) ──
    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
        for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    }

    private static int gmul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[LOG[a] + LOG[b]];
    }

    /** 单模块 quiet zone 后输出位图(放大 scale 倍) */
    public static Bitmap generate(String text, int sizePx) {
        byte[] data = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        // 选版本: v = 5 (37x37, L 纠错 106 字节) 不够则升; 限制 M 级
        int version = chooseVersion(data.length);
        if (version < 1) return null;
        int n = version * 4 + 17;

        boolean[][] modules = new boolean[n][n];
        int[][] table = new int[n][n]; // 功能模块标记
        drawFunctionPatterns(modules, table, version, n);
        byte[] codewords = encode(text, version);
        drawCodewords(modules, table, codewords, n);
        // 掩码 0
        applyMask(modules, table, 0, n);
        // 格式信息(M 级=0, 掩码 0)
        drawFormatBits(modules, table, 1, 0, n);
        drawVersionIfApplicable(modules, table, version, n);

        return toBitmap(modules, n, sizePx);
    }

    private static int chooseVersion(int len) {
        // byte mode, 纠错 M。容量表(简查): v1=14 v2=26 v3=42 v4=62 v5=84 v6=106 v7=122 v8=152 v9=180 v10=213
        int[] cap = {14, 26, 42, 62, 84, 106, 122, 152, 180, 213, 251, 287, 331, 362, 412};
        for (int i = 0; i < cap.length; i++) if (len + 2 <= cap[i]) return i + 1;
        return -1;
    }

    private static void drawFunctionPatterns(boolean[][] m, int[][] t, int version, int n) {
        // timing patterns
        for (int i = 0; i < n; i++) {
            setF(m, t, 6, i, (i % 2 == 0));
            setF(m, t, i, 6, (i % 2 == 0));
        }
        // 3 finder + separators
        drawFinder(m, t, 0, 0, n);
        drawFinder(m, t, n - 7, 0, n);
        drawFinder(m, t, 0, n - 7, n);
        // alignment: 版本>=2 在 (6, 6+2*ceil(v/2)-1+...) 简化: 使用标准表
        int[][] align = alignPositions(version);
        for (int[] a : align) {
            for (int[] b : align) {
                if ((a[0] == 6 && b[1] == 6) || (a[0] == 6 && b[1] == n - 7) || (a[0] == n - 7 && b[1] == 6)) {
                    // 与 finder 重叠则跳过
                    if ((a[0] == 6 && b[0] == 6) || (a[0] == 6 && b[1] == 6)) continue;
                }
                drawAlign(m, t, b[0], a[0], n);
            }
        }
        // reserve format areas
        for (int i = 0; i < 9; i++) {
            if (i != 6) { setF(m, t, 8, i, false); setF(m, t, i, 8, false); }
        }
        for (int i = n - 8; i < n; i++) { setF(m, t, 8, i, false); setF(m, t, i, 8, false); }
        // dark module
        setF(m, t, n - 8, 8, true);
    }

    private static int[][] alignPositions(int version) {
        if (version == 1) return new int[][]{{6, 6}};
        int step = version * 2 + (version < 7 ? 1 : 0) - (version < 7 ? 0 : 0);
        // 通用: positions = 6, 6+step*... 到 n-7。使用标准中心表(v2..v15)
        int[][] centers = {
                {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
                {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50},
                {6, 30, 54}, {6, 32, 58}, {6, 34, 62}, {6, 26, 46, 66}, {6, 26, 48, 68}
        };
        int[] c = centers[Math.min(version, 15)];
        int[][] pairs = new int[c.length * c.length][2];
        int idx = 0;
        for (int x : c) for (int y : c) pairs[idx++] = new int[]{y, x};
        return pairs;
    }

    private static void drawFinder(boolean[][] m, int[][] t, int r, int c, int n) {
        for (int dy = -1; dy <= 7; dy++) {
            for (int dx = -1; dx <= 7; dx++) {
                int rr = r + dy, cc = c + dx;
                if (rr < 0 || cc < 0 || rr >= n || cc >= n) continue;
                boolean dark = (dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6)
                        && !((dx == 1 || dx == 5 || dy == 1 || dy == 5));
                setF(m, t, rr, cc, dark);
            }
        }
    }

    private static void drawAlign(boolean[][] m, int[][] t, int r, int c, int n) {
        if (t[r][c] != 0) return; // 已被 finder 占用
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int rr = r + dy, cc = c + dx;
                if (rr < 0 || cc < 0 || rr >= n || cc >= n) continue;
                boolean dark = Math.max(Math.abs(dx), Math.abs(dy)) != 1;
                setF(m, t, rr, cc, dark);
            }
        }
    }

    private static void setF(boolean[][] m, int[][] t, int r, int c, boolean dark) {
        if (r < 0 || c < 0 || r >= m.length || c >= m[0].length) return;
        m[r][c] = dark;
        t[r][c] = 1; // 功能模块
    }

    // ── 数据编码: byte mode, M 级 ──
    private static byte[] encode(String text, int version) {
        byte[] data = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int capacityBits = capacityBits(version);
        int totalCodewords = totalCodewords(version);
        int[] ecc = eccBlocks(version);
        int numBlocks = ecc[0], eccPerBlock = ecc[1];
        int dataCodewords = totalCodewords - numBlocks * eccPerBlock;

        java.io.ByteArrayOutputStream bits = new java.io.ByteArrayOutputStream();
        BitBuf bb = new BitBuf();
        bb.append(0b0100, 4); // byte mode
        bb.append(data.length, 8);
        for (byte b : data) bb.append(b & 0xFF, 8);

        // terminator
        int cap = capacityBits(version);
        for (int i = 0; i < 4 && bb.bitLength() < cap; i++) bb.append(0, 1);
        while (bb.bitLength() % 8 != 0) bb.append(0, 1);

        // pad
        int dataCodewordsTotal = dataCodewords;
        byte[] dataBytes = bb.bytes();
        java.io.ByteArrayOutputStream padded = new java.io.ByteArrayOutputStream();
        int di = 0;
        int totalDataBytes = dataCodewordsTotal;
        int padToggle = 0xEC;
        for (int i = 0; i < totalDataBytes; i++) {
            if (di < dataBytes.length) padded.write(dataBytes[di++]);
            else padded.write(padToggle);
            if (di >= dataBytes.length) padToggle = (padToggle == 0xEC) ? 0x11 : 0xEC;
        }
        byte[] dataCw = padded.toByteArray();

        // 分块 + RS + 交织
        int[] blockLen = splitBlocks(dataCodewords, numBlocks);
        byte[][] blocks = new byte[numBlocks][];
        int off = 0;
        for (int i = 0; i < numBlocks; i++) {
            blocks[i] = java.util.Arrays.copyOfRange(dataCw, off, off + blockLen[i]);
            off += blockLen[i];
        }
        byte[][] eccs = new byte[numBlocks][];
        for (int i = 0; i < numBlocks; i++) {
            eccs[i] = rsEncode(blocks[i], eccPerBlock);
        }
        // 交织
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int maxLen = 0;
        for (int l : blockLen) maxLen = Math.max(maxLen, l);
        for (int j = 0; j < maxLen; j++) {
            for (int i = 0; i < numBlocks; i++) {
                if (j < blocks[i].length) out.write(blocks[i][j] & 0xFF);
            }
        }
        for (int j = 0; j < eccPerBlock; j++) {
            for (int i = 0; i < numBlocks; i++) out.write(eccs[i][j] & 0xFF);
        }
        byte[] all = out.toByteArray();
        return all;
    }

    private static int[] splitBlocks(int totalDataCodewords, int numBlocks) {
        int base = totalDataCodewords / numBlocks;
        int extra = totalDataCodewords % numBlocks;
        int[] lens = new int[numBlocks];
        for (int i = 0; i < numBlocks; i++) lens[i] = base + (i < extra ? 1 : 0);
        return lens;
    }

    private static byte[] rsEncode(byte[] data, int eccLen) {
        int[] gen = {1}; // polynomial 1
        for (int i = 0; i < eccLen; i++) {
            int[] next = new int[gen.length + 1];
            for (int j = 0; j < gen.length; j++) {
                next[j] ^= gen[j];
                next[j + 1] ^= gmul(gen[j], EXP[i]);
            }
            gen = next;
        }
        // remainder 计算
        int[] rem = new int[eccLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, rem.length - 1);
            rem[rem.length - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < eccLen; j++) {
                    rem[j] ^= gmul(gen[j + 1], factor);
                }
            }
        }
        byte[] out = new byte[eccLen];
        for (int i = 0; i < eccLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int capacityBits(int v) {
        // byte mode M: 码字容量
        return totalCodewords(v) * 8 - 4 - 8 - 8; // 减去 mode+length+terminator 预留
    }

    private static int totalCodewords(int v) {
        int[] total = {26, 44, 70, 100, 134, 172, 196, 242, 292, 346, 404, 466, 532, 581, 655};
        return total[v - 1];
    }

    /** {block 数, 每块 ecc 字节数} — M 级版本 1..15 */
    private static int[] eccBlocks(int v) {
        int[][] m = {
                {1, 10}, {1, 16}, {1, 26}, {2, 18}, {2, 24},
                {4, 16}, {4, 18}, {2, 36}, {3, 36}, {4, 36},
                {4, 38}, {4, 38}, {5, 38}, {6, 38}, {6, 40}
        };
        return m[v - 1];
    }

    private static void drawCodewords(boolean[][] m, int[][] t, byte[] data, int n) {
        int i = 0;
        for (int right = n - 1; right >= 1; right -= 2) {
            int col = (right == 6) ? 5 : right;
            for (int vert = 0; vert < n; vert++) {
                for (int j = 0; j < 2; j++) {
                    int c = col - j;
                    boolean upward = ((col >> 1) & 1) == 0;
                    int r = upward ? n - 1 - vert : vert;
                    if (t[r][c] != 0 || i >= data.length * 8) continue;
                    boolean bit = ((data[i >> 3] >> (7 - (i & 7))) & 1) != 0;
                    m[r][c] = bit;
                    i++;
                }
            }
        }
    }

    private static void applyMask(boolean[][] m, int[][] t, int mask, int n) {
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (t[r][c] != 0) continue;
                boolean invert = false;
                switch (mask) {
                    case 0: invert = ((r + c) % 2) == 0; break;
                }
                if (invert) m[r][c] = !m[r][c];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int[][] t, int ecl, int mask, int n) {
        // ecl: M=1 bits(M=00) → 位置: eclBits: L=01 M=00 Q=11 H=10
        int eclBits = 0; // M
        int data = (eclBits << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >> 9) * 0x537);
        int bits = ((data << 10) | rem) & 0x7FFF;
        // xor 掩码 0x5412
        bits ^= 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean bit = ((bits >> i) & 1) != 0;
            // 左上
            if (i < 6) setF(m, t, 8, i, bit);
            else if (i == 6) setF(m, t, 8, 7, bit);
            else if (i == 7) setF(m, t, 8, 8, bit);
            else if (i == 8) setF(m, t, 7, 8, bit);
            else setF(m, t, 14 - i, 8, bit);
            // 右上/左下
            boolean bit2 = ((bits >> 15 - i) & 1) != 0;
            if (i < 8) setF(m, t, n - 1 - i, 8, bit2);
            else setF(m, t, 8, n - 15 + i, bit2);
        }
    }

    private static void drawVersionIfApplicable(boolean[][] m, int[][] t, int version, int n) {
        if (version < 7) return;
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
        int bits = (version << 12) | (rem & 0xFFF);
        for (int i = 0; i < 18; i++) {
            boolean bit = ((bits >> i) & 1) != 0;
            int a = n - 11 + (i % 3);
            int b = i / 3;
            setF(m, t, b, a, bit);
            setF(m, t, a, b, bit);
        }
    }

    private static Bitmap toBitmap(boolean[][] m, int n, int sizePx) {
        int quiet = 4;
        int scale = Math.max(1, sizePx / (n + quiet * 2));
        int px = (n + quiet * 2) * scale;
        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.RGB_565);
        for (int y = 0; y < px; y++) {
            for (int x = 0; x < px; x++) {
                int mr = y / scale - quiet;
                int mc = x / scale - quiet;
                boolean dark = mr >= 0 && mc >= 0 && mr < n && mc < n && m[mr][mc];
                bmp.setPixel(x, y, dark ? Color.BLACK : Color.WHITE);
            }
        }
        return bmp;
    }

    /** 位缓冲 */
    private static final class BitBuf {
        private java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        private int bitBuf = 0, bitLen = 0;

        void append(int value, int len) {
            for (int i = len - 1; i >= 0; i--) {
                bitBuf = (bitBuf << 1) | ((value >> i) & 1);
                bitLen++;
                if (bitLen == 8) {
                    out.write(bitBuf);
                    bitBuf = 0;
                    bitLen = 0;
                }
            }
        }

        int bitLength() { return out.size() * 8 + bitLen; }
        byte[] bytes() { return out.toByteArray(); }
    }
}
