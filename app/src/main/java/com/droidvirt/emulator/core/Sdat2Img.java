package com.droidvirt.emulator.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/** Pure-Java sdat2img for uncompressed system.new.dat + system.transfer.list (Android 5.x-8.x). */
public final class Sdat2Img {
    private static final int BLOCK_SIZE = 4096;

    public static final class Stats {
        public long outputBytes;
        public long copiedBlocks;
        public int rangeCount;
    }

    private static final class Range {
        final long begin, end;
        Range(long b, long e) { begin = b; end = e; }
    }

    public static Stats convert(File transferList, File newDat, File outputImg) throws IOException {
        if (transferList == null || !transferList.isFile()) throw new IOException("找不到 system.transfer.list");
        if (newDat == null || !newDat.isFile()) throw new IOException("找不到 system.new.dat");

        List<long[]> rawCmds = new ArrayList<>(); // {type(1=new,2=zero/erase), idx} filled below
        List<String> cmdTokens = new ArrayList<>();
        List<List<Range>> cmdRanges = new ArrayList<>();
        List<String> cmdNames = new ArrayList<>();

        int version;
        long totalNewBlocks;
        try (BufferedReader br = new BufferedReader(new FileReader(transferList))) {
            String line1 = br.readLine();
            String line2 = br.readLine();
            if (line1 == null || line2 == null) throw new IOException("transfer.list 格式不完整");
            version = Integer.parseInt(line1.trim());
            totalNewBlocks = Long.parseLong(line2.trim());
            if (version >= 2) { br.readLine(); br.readLine(); } // stash header lines

            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                int sp = line.indexOf(' ');
                String cmd = sp < 0 ? line : line.substring(0, sp);
                String arg = sp < 0 ? "" : line.substring(sp + 1).trim();
                if (cmd.equals("new") || cmd.equals("zero") || cmd.equals("erase") || cmd.equals("add")) {
                    // 'add' on numeric range line in some tools is handled by skipping non-new here (like sdat2img)
                    cmdNames.add(cmd);
                    cmdRanges.add(parseRanges(arg));
                }
            }
        }

        long maxBlock = 0;
        for (int i = 0; i < cmdNames.size(); i++) {
            String cmd = cmdNames.get(i);
            if (cmd.equals("new") || cmd.equals("zero")) {
                for (Range r : cmdRanges.get(i)) {
                    if (r.end < r.begin || r.begin < 0) throw new IOException("非法块范围: " + r.begin + "," + r.end);
                    if (r.end > maxBlock) maxBlock = r.end;
                }
            }
        }
        long outBytes = Math.max(totalNewBlocks, maxBlock) * (long) BLOCK_SIZE;
        if (outBytes <= 0 || outBytes > 32L * 1024 * 1024 * 1024) throw new IOException("转换目标大小异常: " + outBytes);

        Stats st = new Stats();
        st.outputBytes = outBytes;
        outputImg.getParentFile().mkdirs();
        try (RandomAccessFile out = new RandomAccessFile(outputImg, "rw"); RandomAccessFile in = new RandomAccessFile(newDat, "r")) {
            out.setLength(0);
            out.setLength(outBytes);
            long srcPos = 0;
            byte[] buf = new byte[64 * 1024];
            for (int i = 0; i < cmdNames.size(); i++) {
                String cmd = cmdNames.get(i);
                if (!cmd.equals("new")) continue;
                for (Range r : cmdRanges.get(i)) {
                    long blocks = r.end - r.begin;
                    long remainingBytes = blocks * BLOCK_SIZE;
                    out.seek(r.begin * (long) BLOCK_SIZE);
                    st.rangeCount++;
                    while (remainingBytes > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, remainingBytes));
                        if (n < 0) throw new IOException("system.new.dat 数据提前结束（源偏移 " + srcPos + "）");
                        out.write(buf, 0, n);
                        srcPos += n;
                        remainingBytes -= n;
                        st.copiedBlocks += n / BLOCK_SIZE;
                    }
                }
            }
        }
        return st;
    }

    private static List<Range> parseRanges(String s) throws IOException {
        String[] parts = s.split(",");
        List<Long> nums = new ArrayList<>();
        for (String p : parts) { String t = p.trim(); if (!t.isEmpty()) nums.add(Long.parseLong(t)); }
        if (nums.isEmpty() || nums.get(0) != nums.size() - 1 || (nums.size() - 1) % 2 != 0) {
            throw new IOException("rangeset 长度不匹配: " + s);
        }
        List<Range> out = new ArrayList<>();
        for (int i = 1; i < nums.size(); i += 2) out.add(new Range(nums.get(i), nums.get(i + 1)));
        return out;
    }
}
