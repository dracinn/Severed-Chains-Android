#!/usr/bin/env python3
"""macOS/Linux port of qmqz's 'Make Android 4K.cmd'.

Converts a fresh extraction of the desktop "Legend of Dragoon HD -
Severed Chains 1816" pack into the Dragoon4K/ folder the Android build's
seraphim.* texture readers consume. Pure file moves + deletes per the
embedded 1816 inventory (1011 rows: 882 moves, 129 deletes). No repacking.

Usage: python3 make-android-4k.py <extracted-1816-dir>
Writes <dir>/Dragoon4K/ beside the pack's own folders.
"""
import csv, os, shutil, sys
from pathlib import Path

def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    base = Path(sys.argv[1]).resolve()
    dest = base / 'Dragoon4K'
    inv = Path(__file__).with_name('inventory.csv')

    # same sanity checks as the cmd: must sit beside Install HD.txt in a
    # fresh (unmodified) 1816 extraction, and not inside a game install
    marker = base / 'Install HD.txt'
    if not marker.is_file():
        sys.exit('error: no Install HD.txt in %s' % base)
    if dest.exists():
        sys.exit('error: Dragoon4K already exists. No files changed.')
    for f in ('launch.bat', 'config.dcnf', 'saves', 'files', 'isos', 'jdk25', 'libs'):
        if (base / f).exists():
            sys.exit('error: %s looks like a game installation; use a separate extraction' % f)

    rows = []
    with inv.open() as fh:
        for line in fh:
            line = line.rstrip('\n')
            if '|' in line:
                rows.append(line.split('|'))

    keep, remove, total = [], [], 0
    for name, size, target in rows:
        src = base / name
        if not src.is_file() or src.is_symlink() or src.stat().st_size != int(size):
            sys.exit('error: unexpected file or size for %s — use an unmodified extraction' % name)
        if target == '-':
            remove.append(src)
        else:
            keep.append((src, dest / target))
            total += src.stat().st_size

    print(f'Will move {len(keep)} files into Dragoon4K ({total/2**30:.2f} GiB). No repacking.')
    jars = [p for p in remove if p.suffix == '.jar']
    pngs = [p for p in remove if p.suffix == '.png']
    print('Will delete %d desktop JARs and %d listed ArenaHD/Surface PNGs.' % (len(jars), len(pngs)))
    if input('Type ANDROID to convert, Enter cancels: ') != 'ANDROID':
        sys.exit('Cancelled. No changes.')

    for d in ('', 'Disc1-4K', 'Discs2-4-4K', 'ArenaHD', 'ArenaHD/Sky', 'Packs'):
        (dest / d).mkdir(parents=True, exist_ok=True)
    made = []
    try:
        for src, to in keep:
            to.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(src), to)
            made.append((src, to))
    except Exception:
        for src, to in made:          # rollback like the cmd does
            shutil.move(str(to), src)
        raise
    for f in remove:
        f.unlink()
    print('Done — %s' % dest)

if __name__ == '__main__':
    main()
