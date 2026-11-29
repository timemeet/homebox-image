#!/usr/bin/env python3
"""
Homebox firmware 固件工具链 —— 阶段 A: MstarUpgrade.bin 解包

用法:
  python3 extract.py <MstarUpgrade.bin> <output_dir>

功能:
  1. 解析 header 脚本(文本协议),产出 manifest.json: 每分区的段偏移/长度/写入目标
  2. 按 manifest 提取各分区镜像到 extract/
  3. 对 Android sparse 镜像做 simg2img(纯 Python 实现)
  4. 校验: 段拼接长度 = 原包总长(容差 ≤ 64KB)

设计参考: firmware design doc 阶段 A
"""
import json, os, re, struct, sys, hashlib

SPARSE_MAGIC = 0xED26FF3A
CHUNK_TYPE_RAW = 0xCAC1
CHUNK_TYPE_FILL = 0xCAC2
CHUNK_TYPE_DONT_CARE = 0xCAC3
CHUNK_TYPE_CRC32 = 0xCAC4


def parse_header_script(data: bytes, limit=8192):
    """MStar 包头是文本脚本: '# <name>' 注释分节, filepartload 声明偏移/长度.
    协议格式:
      # boot
      filepartload 0x20200000 $(UpgradeImage) 0x4000 0x1800000
      mmc erase.p boot
      mmc write.p 0x20200000 boot 0x1800000 1
      # system
      ...
      # PostEnv
      setenv devicestate unlock / avbab disable-verity / saveenv ...
      % <- this is end of file symbol
    """
    text = data[:limit].decode('ascii', errors='ignore')
    text = text.split('%')[0] if '%' in text else text  # % 为结束符
    sections = []
    postenv_cmds = []
    current = None
    for ln in text.split('\n'):
        s = ln.strip()
        if not s or s.startswith('# MSTAR') or s.startswith('# Build'):
            continue
        m = re.match(r'^#\s*(\S+)\s*$', s)
        if m:
            current = m.group(1)
            continue
        fl = re.match(r'^filepartload\s+(0x[0-9A-Fa-f]+)\s+\$\(UpgradeImage\)\s+(0x[0-9A-Fa-f]+)\s+(0x[0-9A-Fa-f]+)', s)
        if fl:
            sections.append({'name': current or f'seg{len(sections)}',
                             'addr': int(fl.group(1), 16),
                             'offset': int(fl.group(2), 16),
                             'length': int(fl.group(3), 16)})
            continue
        if current == 'PostEnv':
            postenv_cmds.append(s)
    return sections, postenv_cmds


def simg2img_raw(sparse: bytes, name: str = '?'):
    """纯 Python sparse → raw. 返回 (raw, ok)."""
    if len(sparse) < 32:
        return sparse, True  # 太短,当 raw 原样返回
    magic, major, minor, file_hdr_sz, chunk_hdr_sz, blk_sz, blk_cnt = struct.unpack(
        '<IHHHHII', sparse[:20])
    if magic != SPARSE_MAGIC:
        return sparse, True  # 已是 raw
    assert file_hdr_sz >= 28 and chunk_hdr_sz == 12
    out = bytearray()
    pos = file_hdr_sz
    total_blks = 0
    while pos + 12 <= len(sparse) and total_blks < blk_cnt:
        ctype, reserved, blk_count = struct.unpack('<HHI', sparse[pos:pos + 8])
        data_sz = struct.unpack('<I', sparse[pos + 8:pos + 12])[0]
        pos += chunk_hdr_sz
        if ctype == CHUNK_TYPE_RAW:
            nbytes = blk_count * blk_sz
            out += sparse[pos:pos + nbytes]
            pos += nbytes
        elif ctype == CHUNK_TYPE_FILL:
            pat = sparse[pos:pos + 4]
            fill = (pat * (blk_count * blk_sz // 4 + 1))[:blk_count * blk_sz]
            out += fill
            pos += 4
        elif ctype == CHUNK_TYPE_DONT_CARE:
            out += b'\x00' * (blk_count * blk_sz)
        elif ctype == CHUNK_TYPE_CRC32:
            pos += 4
        else:
            return bytes(out), False
        total_blks += blk_count
    return bytes(out), total_blks == blk_cnt


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(1)
    src, outdir = sys.argv[1], sys.argv[2]
    os.makedirs(outdir, exist_ok=True)
    size = os.path.getsize(src)

    with open(src, 'rb') as f:
        head = f.read(8192)
    sections, postenv_cmds = parse_header_script(head)

    # 按段类型归类: 同名分区多段(system 6段)按出现顺序拼接
    by_part = {}
    for s in sections:
        by_part.setdefault(s['name'], []).append(s)

    manifest = {
        'source': os.path.basename(src),
        'source_size': size,
        'source_sha256': hashlib.sha256(open(src, 'rb').read()).hexdigest(),
        'partitions': {},
        'postenv': postenv_cmds,
    }

    print(f'包: {src} ({size:,} bytes)')
    print(f'解析出 {len(sections)} 段, {len(by_part)} 个分区:')
    covered = 0
    with open(src, 'rb') as f:
        for name, segs in by_part.items():
            part = {'segments': []}
            for sg in segs:
                covered += sg['length']
                part['segments'].append({
                    'offset': sg['offset'], 'length': sg['length'], 'addr': sg['addr']})
            fn = os.path.join(outdir, f'{name}.img')
            if len(segs) == 1:
                f.seek(segs[0]['offset'])
                blob = f.read(segs[0]['length'])
                part['sparse'] = blob[:4] == struct.pack('<I', SPARSE_MAGIC)
                raw, ok = simg2img_raw(blob, name)
                part['concat_len'] = len(blob)
                part['raw_len'] = len(raw)
                with open(fn, 'wb') as o:
                    o.write(raw)
            else:
                # MStar 多段 sparse: 每段是独立 sparse(同 blk_cnt),段内 DONT_CARE
                # 表示该块由其它段提供。逐段重建到全分区文件的正确块偏移。
                f.seek(segs[0]['offset'])
                hdr = f.read(20)
                magic, _, _, _, _, blk_sz, blk_cnt = struct.unpack('<IHHHHII', hdr)
                total = blk_cnt * blk_sz
                with open(fn, 'wb') as o:
                    o.truncate(total)
                written = 0
                with open(fn, 'r+b') as o:
                    for sg in segs:
                        f.seek(sg['offset'])
                        blob = f.read(sg['length'])
                        m2 = struct.unpack('<IHHHHII', blob[:20])
                        blk_sz2, blk_cnt2 = m2[5], m2[6]
                        assert blk_sz2 == blk_sz and blk_cnt2 == blk_cnt, f'{name} 段头不一致'
                        pos = struct.unpack('<H', blob[8:10])[0]   # file_hdr_sz
                        chunk_hdr = struct.unpack('<H', blob[10:12])[0]
                        cur = 0
                        while pos + 12 <= len(blob) and cur < blk_cnt:
                            ctype, _, nblk = struct.unpack('<HHI', blob[pos:pos + 8])
                            pos += chunk_hdr
                            if ctype == CHUNK_TYPE_RAW:
                                data = blob[pos:pos + nblk * blk_sz]
                                pos += nblk * blk_sz
                                o.seek(cur * blk_sz)
                                o.write(data)
                                written += nblk
                            elif ctype == CHUNK_TYPE_FILL:
                                pat = blob[pos:pos + 4]
                                pos += 4
                                data = (pat * (nblk * blk_sz // 4 + 1))[:nblk * blk_sz]
                                o.seek(cur * blk_sz)
                                o.write(data)
                                written += nblk
                            elif ctype == CHUNK_TYPE_DONT_CARE:
                                pass
                            elif ctype == CHUNK_TYPE_CRC32:
                                pos += 4
                            cur += nblk
                part['sparse'] = True
                part['concat_len'] = sum(s['length'] for s in segs)
                part['raw_len'] = total
                part['blocks_written'] = written
                part['blocks_total'] = blk_cnt
            part['file'] = os.path.basename(fn)
            h = hashlib.sha256()
            with open(fn, 'rb') as o:
                while True:
                    chunk = o.read(1 << 20)
                    if not chunk:
                        break
                    h.update(chunk)
            part['file_sha256'] = h.hexdigest()
            manifest['partitions'][name] = part
            cov = part.get('blocks_written', 0) / part['blocks_total'] * 100 if part.get('blocks_total') else 100
            print(f'  {name:14s} 段数:{len(segs)} 拼接:{part["concat_len"]/1e6:8.1f}MB '
                  f'→ raw:{part["raw_len"]/1e6:8.1f}MB sparse={part["sparse"]} 覆盖:{cov:.0f}%')

    # 校验覆盖率
    gap = size - covered
    print(f'\n段总覆盖: {covered:,} bytes / 包总长 {size:,} (差 {gap:,} bytes)')
    manifest['coverage'] = {'segments': covered, 'total': size, 'gap': gap}
    if abs(gap) > 65536:
        print('⚠️ 覆盖缺口超过 64KB, manifest 可能不完整(header 只读前 8KB)')
    with open(os.path.join(outdir, 'manifest.json'), 'w') as f:
        json.dump(manifest, f, indent=2)
    print(f'manifest.json 已写入 {outdir}')


if __name__ == '__main__':
    main()
