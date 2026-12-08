"""Get everything the build needs out of your own Pacific Warriors disc image.
Usage: unpack_disc.py DISC OUTDIR     DISC is a .cue (its .bin beside it), a .iso or a .bin

Writes OUTDIR/pw.exe, OUTDIR/game/, OUTDIR/disc.label and, from a .cue,
OUTDIR/music/track02.mp3 to track07.mp3 (needs ffmpeg).

The disc holds the game inside SETUP.EXE, made with Clickteam's installer, whose
data is a variant of deflate. Nothing on the disc is run."""
import os
import re
import shutil
import struct
import subprocess
import sys

# ---- the installer's compression: 4-bit block headers (type 5 fixed, 6 dynamic,
# 7 stored; bit 3 marks the last), stored blocks without the length's complement,
# code lengths in the order 18, 17, 16, 0..15 ----
ORDER = [18, 17, 16] + list(range(16))
LBASE = [3,4,5,6,7,8,9,10,11,13,15,17,19,23,27,31,35,43,51,59,67,83,99,115,131,163,195,227,258]
LEXT = [0]*8 + [1]*4 + [2]*4 + [3]*4 + [4]*4 + [5]*4 + [0]
DBASE = [1,2,3,4,5,7,9,13,17,25,33,49,65,97,129,193,257,385,513,769,1025,1537,2049,3073,4097,6145,8193,12289,16385,24577]
DEXT = [0,0,0,0] + [i for i in range(1, 14) for _ in range(2)]

def table(lengths):
    """-> (lookup indexed by the next `bits` bits: symbol<<4|length, bits)"""
    bits = max(lengths) or 1
    count = [0]*(bits+1)
    for n in lengths:
        if n: count[n] += 1
    code, nxt = 0, [0]*(bits+1)
    for n in range(1, bits+1):
        code = (code + count[n-1]) << 1
        nxt[n] = code
    look = [0]*(1 << bits)
    for sym, n in enumerate(lengths):
        if not n: continue
        c = nxt[n]; nxt[n] += 1
        r = int(format(c, '0%db' % n)[::-1], 2)
        v = sym << 4 | n
        for i in range(r, 1 << bits, 1 << n):
            look[i] = v
    return look, bits

FIXED = (table([8]*144 + [9]*112 + [7]*24 + [8]*8), table([5]*30))

def inflate(data, pos, size):
    """decompress exactly `size` bytes starting at data[pos]"""
    out = bytearray()
    buf = nbits = 0
    end = len(data)
    def need(n):
        nonlocal buf, nbits, pos
        while nbits < n:
            if pos < end:
                buf |= data[pos] << nbits
            elif pos > end + 8:
                raise ValueError('the data ends too soon')
            pos += 1
            nbits += 8
    def take(n):
        nonlocal buf, nbits
        need(n)
        v = buf & ((1 << n) - 1)
        buf >>= n; nbits -= n
        return v
    def decode(t):
        nonlocal buf, nbits
        look, bits = t
        need(bits)
        v = look[buf & ((1 << bits) - 1)]
        n = v & 15
        if not n: raise ValueError('bad code')
        buf >>= n; nbits -= n
        return v >> 4
    while True:
        head = take(4)
        kind = head & 7
        if kind == 7:
            take(nbits & 7)
            for _ in range(take(16)):
                out.append(take(8))
        elif kind in (5, 6):
            if kind == 5:
                lit, dist = FIXED
            else:
                nlit, ndist, ncl = take(5) + 257, take(5) + 1, take(4) + 4
                cl = [0]*19
                for i in range(ncl):
                    cl[ORDER[i]] = take(3)
                ct = table(cl)
                lens = []
                while len(lens) < nlit + ndist:
                    s = decode(ct)
                    if s < 16: lens.append(s)
                    elif s == 16: lens += [lens[-1]] * (3 + take(2))
                    elif s == 17: lens += [0] * (3 + take(3))
                    else: lens += [0] * (11 + take(7))
                lit, dist = table(lens[:nlit]), table(lens[nlit:])
            ll, lb = lit; lmask = (1 << lb) - 1
            dl, db = dist; dmask = (1 << db) - 1
            append = out.append
            while True:                                   # the hot loop, kept flat
                while nbits < 48 and pos < end:
                    buf |= data[pos] << nbits; pos += 1; nbits += 8
                if nbits < 48: need(48)
                v = ll[buf & lmask]
                n = v & 15
                if not n: raise ValueError('bad code')
                buf >>= n; nbits -= n
                s = v >> 4
                if s < 256:
                    append(s); continue
                if s == 256: break
                s -= 257
                e = LEXT[s]
                length = LBASE[s] + (buf & ((1 << e) - 1))
                buf >>= e; nbits -= e
                v = dl[buf & dmask]
                n = v & 15
                if not n: raise ValueError('bad distance code')
                buf >>= n; nbits -= n
                s = v >> 4
                e = DEXT[s]
                back = DBASE[s] + (buf & ((1 << e) - 1))
                buf >>= e; nbits -= e
                start = len(out) - back
                if start < 0: raise ValueError('copy from before the start')
                if back >= length:
                    out += out[start:start+length]
                else:
                    piece = out[start:]
                    out += (piece * (length // back + 1))[:length]
        else:
            raise ValueError('unknown block type %d' % kind)
        if head & 8 or len(out) >= size:
            break
    if len(out) != size:
        raise ValueError('got %d bytes, expected %d' % (len(out), size))
    return bytes(out)


# ---- the disc ----
class Disc:
    """the data track, as 2048-byte sectors, from raw (2352) or cooked (2048) images"""
    def __init__(self, path):
        self.f = open(path, 'rb')
        if self.f.read(12) == b'\0' + b'\xff' * 10 + b'\0':
            mode = self.f.read(4)[3]
            self.step, self.skip = 2352, 24 if mode == 2 else 16
        else:
            self.step, self.skip = 2048, 0

    def sectors(self, first, size):
        out = bytearray()
        for n in range(first, first + (size + 2047) // 2048):
            self.f.seek(n * self.step + self.skip)
            out += self.f.read(2048)
        return bytes(out[:size])

    def open_volume(self):
        v = self.sectors(16, 2048)
        if v[1:6] != b'CD001':
            sys.exit('this is not a CD image with a file system')
        self.name = v[40:72].decode('ascii', 'replace').strip()
        first, size = struct.unpack('<I4xI', v[158:170])
        self.root = self.sectors(first, size)

    def file(self, wanted):
        """a file in the top folder"""
        d, i = self.root, 0
        while i < len(d):
            n = d[i]
            if not n:
                i = (i // 2048 + 1) * 2048
                continue
            name = d[i + 33:i + 33 + d[i + 32]].split(b';')[0].decode('latin-1')
            if name.upper() == wanted:
                first, size = struct.unpack('<I4xI', d[i + 2:i + 14])
                return self.sectors(first, size)
            i += n
        sys.exit('the disc has no %s: is it the Pacific Warriors CD?' % wanted)


# ---- the installer ----
def blocks(exe):
    """the numbered blocks after the installer program: {id: (position, size)}"""
    pe = struct.unpack_from('<I', exe, 60)[0]
    count, optional = struct.unpack_from('<H12xH', exe, pe + 6)
    end = 0
    for i in range(count):
        size, at = struct.unpack_from('<II', exe, pe + 24 + optional + 40 * i + 16)
        end = max(end, at + size)
    found = {}
    while end + 8 <= len(exe):
        ident, _, size = struct.unpack_from('<HHI', exe, end)
        found[ident] = (end + 8, size)
        end += 8 + size
    return found


def unpack_installer(exe, game):
    found = blocks(exe)
    if 0x123A not in found or 0x7F7F not in found:
        sys.exit('SETUP.EXE is not the installer this was made for')
    at, size = found[0x123A]                          # the list of files
    listing = inflate(exe[:at + size], at + 4, struct.unpack_from('<I', exe, at)[0])
    data = found[0x7F7F][0] + 4
    p, names = 4, []
    for _ in range(struct.unpack_from('<I', listing)[0]):
        length = struct.unpack_from('<I', listing, p)[0]
        entry, p = listing[p + 6:p + length], p + length
        offset, packed, plain, _, kind = struct.unpack_from('<5I', entry)
        if kind != 8:                                 # the uninstaller, not part of the game
            continue
        parts = entry[52:].split(b'\0')[0].decode('latin-1').split('\\')
        if any(part in ('', '.', '..') or ':' in part or '/' in part for part in parts):
            sys.exit('SETUP.EXE names a file outside the game folder')
        path = os.path.join(game, *parts)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'wb') as f:
            f.write(inflate(exe[data + offset:data + offset + packed], 0, plain) if plain else b'')
        names.append('/'.join(parts))
    return names


# ---- the music ----
def music(cue, image, out):
    """audio tracks 2 to 7 as MP3"""
    tracks = {}                                       # number -> (type, first sector)
    for number, kind, m, s, f in re.findall(
            r'TRACK\s+(\d+)\s+(\S+)(?:(?!TRACK)[\s\S])*?INDEX\s+01\s+(\d+):(\d+):(\d+)', cue):
        tracks[int(number)] = (kind, (int(m) * 60 + int(s)) * 75 + int(f))
    missing = [n for n in range(2, 8) if tracks.get(n, ('',))[0] != 'AUDIO']
    if missing:
        sys.exit('this disc image lacks audio tracks %s' % missing)
    os.makedirs(out)
    starts = sorted(start for _, start in tracks.values()) + [os.path.getsize(image) // 2352]
    with open(image, 'rb') as disc:
        for n in range(2, 8):
            start = tracks[n][1]
            stop = next(s for s in starts if s > start)
            disc.seek(start * 2352)
            subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 's16le', '-ar', '44100', '-ac', '2',
                            '-i', 'pipe:0', '-b:a', '192k', os.path.join(out, 'track%02d.mp3' % n)],
                           input=disc.read((stop - start) * 2352), check=True)


def image_named_by(path, text):
    named = re.findall(r'FILE\s+"([^"]+)"\s+BINARY', text)
    if len(named) != 1:
        sys.exit('the .cue must name one .bin holding every track, not %d' % len(named))
    folder = os.path.dirname(os.path.abspath(path))
    image = os.path.join(folder, os.path.basename(named[0].replace('\\', '/')))
    if not os.path.isfile(image):                     # renamed on the way, as upload sites do
        beside = [n for n in os.listdir(folder) if n.lower().endswith('.bin')]
        if len(beside) != 1:
            sys.exit('cannot find the .bin that the .cue names')
        image = os.path.join(folder, beside[0])
    return image


def main(source, out):
    cue = None
    image = source
    if source.lower().endswith('.cue'):
        with open(source, encoding='latin-1') as f:
            cue = f.read()
        image = image_named_by(source, cue)
    disc = Disc(image)
    disc.open_volume()
    shutil.rmtree(out, ignore_errors=True)
    game = os.path.join(out, 'game')
    os.makedirs(game)
    print('disc "%s": unpacking the game from its installer (about half a minute)' % disc.name, flush=True)
    names = unpack_installer(disc.file('SETUP.EXE'), game)
    if 'Pacific Warriors.exe' not in names or 'Pw.dat' not in names:
        sys.exit('the installer did not hold the game')
    os.replace(os.path.join(game, 'Pacific Warriors.exe'), os.path.join(out, 'pw.exe'))
    with open(os.path.join(out, 'disc.label'), 'w') as f:
        f.write(disc.name + '\n')
    if cue:
        music(cue, image, os.path.join(out, 'music'))
    else:
        print('no .cue: the app will have no music (a .iso cannot hold the audio tracks)')
    print('%d files unpacked%s' % (len(names), ', 6 music tracks read' if cue else ''))


main(*sys.argv[1:3])
