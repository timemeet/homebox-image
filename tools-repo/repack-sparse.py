#!/usr/bin/env python3
"""
阶段 C-2: ext4 raw → MStar 多段 sparse 包
- 把 build/system-new.img 转 sparse(img2simg 纯Python)
- 按 MStar 协议切成 N 段: 每段独立 sparse header(blk_cnt=全分区), 段间 DONT_CARE 互补
- 可逆自检: 逐段读回, 重建 raw 并与源逐块 hash 对比
用法: python3 repack-sparse.py <raw.img> <out_dir> [max_seg_mb=150]
"""
import hashlib, os, struct, sys

SPARSE_MAGIC = 0xED26FF3A
BLK = 4096
CHUNK_RAW, CHUNK_FILL, CHUNK_DONT_CARE, CHUNK_CRC32 = 0xCAC1, 0xCAC2, 0xCAC3, 0xCAC4


def sparse_header(blk_cnt, file_hdr_sz=28, chunk_hdr_sz=12):
    # 布局: 24字节字段 + 4字节零padding = 28; chunk 从 28 开始
    h = struct.pack('<IHHHHIII', SPARSE_MAGIC, 1, 0, file_hdr_sz, chunk_hdr_sz, BLK, blk_cnt, 0)
    h += b'\x00' * 4  # padding (格式规格)
    assert len(h) == 28
    return h


def chunk_header(ctype, nblk, data_sz=0):
    return struct.pack('<HHII', ctype, 0, nblk, data_sz)


def build_segments(raw: bytes, n_seg=6):
    """按 MStar 方式切固定 N 段: 每段独立 sparse header(blk_cnt=总块数),
    段间 DONT_CARE 互补, 数据量按 RAW 块均衡分桶(段内再归并零区为 FILL)。
    与原包结构一致(6 段, 每段独立可独立 sparse_write)。"""
    total = len(raw) // BLK
    # 1. 找出所有非零块(数据块)
    is_data = []
    append = is_data.append
    zero_blk = b'\x00' * BLK
    for i in range(total):
        append(raw[i * BLK:(i + 1) * BLK] != zero_blk)
    data_cnt = sum(is_data)
    per_seg = data_cnt // n_seg + 1
    # 2. 按数据块量分 6 桶, 得每段覆盖的块区间 [start,end)
    bounds = []
    acc = 0
    start = 0
    cur = 0
    while cur < total:
        if is_data[cur]:
            acc += 1
        if acc >= per_seg and len(bounds) < n_seg - 1:
            bounds.append((start, cur + 1))
            start = cur + 1
            acc = 0
        cur += 1
    bounds.append((start, total))  # 最后一段收尾
    # 3. 逐段生成: 段首 DONT_CARE 到 start, 段内 RAW/FILL 归并, 尾部 DONT_CARE 到 total
    segs = []
    for (s, e) in bounds:
        parts = [sparse_header(total)]
        if s > 0:
            parts.append(chunk_header(CHUNK_DONT_CARE, s))
        i = s
        while i < e:
            # 长零区(≥16 块)→FILL
            z = 0
            while i + z < e and not is_data[i + z]:
                z += 1
            if z >= 16:
                parts.append(chunk_header(CHUNK_FILL, z))
                parts.append(b'\x00\x00\x00\x00')
                i += z
                continue
            # 归并连续块直到长零区
            j = i
            while j < e:
                if not is_data[j]:
                    z2 = 0
                    while j + z2 < e and not is_data[j + z2]:
                        z2 += 1
                    if z2 >= 16:
                        break
                    j += z2
                    continue
                j += 1
            n = j - i
            parts.append(chunk_header(CHUNK_RAW, n))
            parts.append(raw[i * BLK:j * BLK])
            i = j
        # 段尾 DONT_CARE 补齐到 total(保持每段 blk_cnt 一致)
        if e < total:
            parts.append(chunk_header(CHUNK_DONT_CARE, total - e))
        segs.append(b''.join(parts))
    return segs


def verify_segments(segs, raw):
    """可逆校验: 逐段重建并与源 hash 对比"""
    out = bytearray(len(raw))
    for blob in segs:
        magic, major, minor, fhs, chs, blk_sz, blk_cnt = struct.unpack('<IHHHHII', blob[:20])
        assert magic == SPARSE_MAGIC and blk_sz == BLK
        pos, cur = fhs, 0
        while pos + 12 <= len(blob) and cur < blk_cnt:
            ctype, _, nblk = struct.unpack('<HHI', blob[pos:pos + 8])
            pos += chs
            if ctype == CHUNK_RAW:
                out[cur * BLK:(cur + nblk) * BLK] = blob[pos:pos + nblk * BLK]
                pos += nblk * BLK
            elif ctype == CHUNK_FILL:
                pat = blob[pos:pos + 4]
                out[cur * BLK:(cur + nblk) * BLK] = (pat * (nblk * BLK // 4 + 1))[:nblk * BLK]
                pos += 4
            elif ctype == CHUNK_DONT_CARE:
                pass
            else:
                pos += 4
            cur += nblk
    ok = bytes(out) == raw
    return ok, hashlib.sha256(raw).hexdigest()[:16]


def main():
    raw_path, outdir = sys.argv[1], sys.argv[2]
    n_seg = int(sys.argv[3]) if len(sys.argv) > 3 else 6
    os.makedirs(outdir, exist_ok=True)
    raw = open(raw_path, 'rb').read()
    assert len(raw) % BLK == 0
    print(f'源镜像: {len(raw):,} bytes ({len(raw)//BLK:,} 块)')
    segs = build_segments(raw, n_seg)
    print(f'切分为 {len(segs)} 段:')
    total = 0
    for i, s in enumerate(segs):
        fn = os.path.join(outdir, f'system.seg{i}')
        open(fn, 'wb').write(s)
        print(f'  seg{i}: {len(s):,} bytes')
        total += len(s)
    print(f'段总大小: {total:,} bytes (压缩率 {total/len(raw)*100:.1f}%)')
    ok, h = verify_segments(segs, raw)
    print(f'可逆校验: {"✅ 通过" if ok else "❌ 失败"} (源 sha256[:16]={h})')
    if not ok:
        sys.exit(1)


if __name__ == '__main__':
    main()
