#!/usr/bin/env python3
"""
阶段 C-3: 组装 MstarUpgrade-HarmonyTV.bin
- 按原包协议重写文本 header: system 换 6 新段(偏移重算), 其余分区原样搬运
- 段布局: header(16KB) → boot → system×6 → vendor → vbmeta → dtb → recovery
          → dtbo → product → param → tvservice → tvcertificate → tvconfig → '%'
- 校验: 解析产出包的 header 与段布局自洽;PostEnv 原样保留
用法: python3 repack-bin.py <原包> <新段目录> <输出.bin>
"""
import hashlib, json, os, re, struct, sys

HEADER_SIZE = 16384  # 原包 header 区(第一段 offset=0x4000=16384)
SPARSE_MAGIC = 0xED26FF3A


def build_header(new_system_segs):
    """生成 MStar 文本 header, system 段偏移/长度来自新段。"""
    # 布局: header 16KB + boot(25165824) + system 6 段 + 其余原序
    boot_len = 25165824  # 原包 boot 段长
    off = HEADER_SIZE
    lines = []
    # boot
    lines.append(f'# boot')
    lines.append(f'filepartload 0x20200000 $(UpgradeImage) {hex(off)} {hex(boot_len)}')
    lines.append('mmc erase.p boot')
    lines.append('mmc write.p 0x20200000 boot 0x1800000 1')
    off += boot_len
    # system 6 段(新)
    lines.append('# system')
    lines.append('mmc erase.p system')
    for seg in new_system_segs:
        ln = os.path.getsize(seg)
        lines.append(f'filepartload 0x20200000 $(UpgradeImage) {hex(off)} {hex(ln)}')
        lines.append('sparse_write mmc 0x20200000 system ' + hex(ln))
        off += ln
    # 其余分区按原包顺序与参数(偏移重算,长度不变)
    rest = [
        ('vendor', 0x4D7B540, 'sparse'),
        ('vbmeta', 0x20000, 'raw'),
        ('dtb', 0x100000, 'raw'),
        ('recovery', 0x2000000, 'raw'),
        ('dtbo', 0x800000, 'raw'),
        ('product', 0xA00000, 'raw'),
        ('param', 0xF00000, 'raw'),
        ('tvservice', 0x3600000, 'raw'),
        ('tvcertificate', 0x800000, 'raw'),
        ('tvconfig', 0x1000000, 'raw'),
    ]
    for name, ln, kind in rest:
        lines.append(f'# {name}')
        lines.append(f'filepartload 0x20200000 $(UpgradeImage) {hex(off)} {hex(ln)}')
        lines.append(f'mmc erase.p {name}')
        if kind == 'sparse':
            lines.append(f'sparse_write mmc 0x20200000 {name} {hex(ln)}')
        else:
            lines.append(f'mmc write.p 0x20200000 {name} {hex(ln)} 1')
        off += ln
    # PostEnv (与原包逐字一致)
    lines.append('# PostEnv')
    lines.append('checktee 0x20200000')
    lines.append('setenv devicestate unlock')
    lines.append('avbab disable-verity')
    lines.append('saveenv')
    lines.append('setenv MstarUpgrade_complete 1')
    lines.append('setenv sync_mmap 1')
    lines.append('setenv db_table 0')
    lines.append('saveenv')
    text = '\n'.join(lines) + '\n%\x00'
    data = text.encode('ascii')
    assert len(data) <= HEADER_SIZE, f'header 超长: {len(data)}'
    data += b'\x00' * (HEADER_SIZE - len(data))  # 零填充到 16KB
    return data, off  # off = 文件总长


def main():
    orig_path, segdir, out_path = sys.argv[1], sys.argv[2], sys.argv[3]
    orig = open(orig_path, 'rb')
    # 新 system 段(排序)
    segs = sorted([os.path.join(segdir, f) for f in os.listdir(segdir)
                   if not f.startswith('.') and f.startswith('system.seg')],
                  key=lambda p: int(re.search(r'seg(\d+)', p).group(1)))
    assert len(segs) == 6, f'需 6 段,实际 {len(segs)}'
    header, total = build_header(segs)
    print(f'header: {len(header)} bytes, 预计总长 {total:,}')
    out = open(out_path, 'wb')
    out.write(header)
    # boot + 其它分区从原包原位搬运(偏移与长度按原 manifest)
    m = json.load(open(os.path.join(os.path.dirname(segdir), '..', 'extract', 'manifest.json')))
    parts = m['partitions']
    # 顺序: boot → system(新) → vendor...tvconfig
    # boot 原位 0x4000 len 0x1800000
    for name in ['boot']:
        p = parts[name]
        for sg in p['segments']:
            orig.seek(sg['offset'])
            out.write(orig.read(sg['length']))
    # system 新段
    for s in segs:
        out.write(open(s, 'rb').read())
    # 其余分区
    for name in ['vendor', 'vbmeta', 'dtb', 'recovery', 'dtbo',
                 'product', 'param', 'tvservice', 'tvcertificate', 'tvconfig']:
        p = parts[name]
        for sg in p['segments']:
            orig.seek(sg['offset'])
            out.write(orig.read(sg['length']))
    out.close()
    final = os.path.getsize(out_path)
    print(f'产出: {out_path} {final:,} bytes (原包 {os.path.getsize(orig_path):,}, 差异 {final-os.path.getsize(orig_path):+,})')
    sha = hashlib.sha256(open(out_path, 'rb').read()).hexdigest()
    print(f'sha256: {sha}')
    # 自检: 用 extract.py 的解析器读回产出包
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__))))
    from extract import parse_header_script
    head = open(out_path, 'rb').read(HEADER_SIZE)
    sections, postenv = parse_header_script(head, HEADER_SIZE)
    by = {}
    for s in sections:
        by.setdefault(s['name'], []).append(s)
    print(f'自检: {len(sections)} 段 / {len(by)} 分区; system {len(by["system"])} 段')
    assert len(by['system']) == 6
    # 覆盖连续性校验
    cursor = HEADER_SIZE
    for s in sections:
        assert s['offset'] == cursor, f'段偏移断裂: {s} vs {cursor:#x}'
        cursor += s['length']
    print(f'段布局连续: {cursor:,} == 文件总长 {final:,} → {"✅" if cursor == final else "❌"}')
    if cursor != final:
        sys.exit(1)


if __name__ == '__main__':
    main()
