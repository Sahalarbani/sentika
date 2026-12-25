#!/usr/bin/env python3
"""Patch jar TikTokLiveJava supaya bisa jalan di Android.

Library upstream (MIT, github.com/jwdeveloper/TikTokLiveJava) memakai
java.net.http, java.awt, javax.imageio, dan java.util.concurrent.Flow
yang tidak ada di Android. Script ini menulis ulang entri Utf8 constant
pool tiap .class, mengganti referensi paket tersebut ke shim milik
Sentika di id.sentika.httpcompat (implementasi berbasis
HttpURLConnection). Struktur class file tidak berubah, hanya isi
string constant pool.
"""
import struct
import sys
import zipfile

REPLACEMENTS = [
    (b"java/net/http/", b"id/sentika/httpcompat/"),
    (b"java/awt/image/BufferedImage", b"id/sentika/httpcompat/BufferedImage"),
    (b"java/awt/Image", b"id/sentika/httpcompat/Image"),
    (b"javax/imageio/ImageIO", b"id/sentika/httpcompat/ImageIO"),
    (b"java/util/concurrent/Flow", b"id/sentika/httpcompat/Flow"),
]
# Ukuran entri constant pool per tag (selain Utf8=1, Long/Double=5/6 dua slot)
CP_SIZES = {3: 4, 4: 4, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}


def patch_class(data: bytes) -> bytes:
    if data[:4] != b"\xca\xfe\xba\xbe":
        return data
    out = bytearray(data[:8])
    cp_count = struct.unpack(">H", data[8:10])[0]
    out += data[8:10]
    pos = 10
    index = 1
    while index < cp_count:
        tag = data[pos]
        out.append(tag)
        pos += 1
        if tag == 1:  # Utf8
            length = struct.unpack(">H", data[pos:pos + 2])[0]
            raw = data[pos + 2:pos + 2 + length]
            for old, new in REPLACEMENTS:
                raw = raw.replace(old, new)
            out += struct.pack(">H", len(raw)) + raw
            pos += 2 + length
        elif tag in (5, 6):  # Long, Double: dua slot
            out += data[pos:pos + 8]
            pos += 8
            index += 1
        elif tag in CP_SIZES:
            size = CP_SIZES[tag]
            out += data[pos:pos + size]
            pos += size
        else:
            raise ValueError(f"tag constant pool tidak dikenal: {tag}")
        index += 1
    out += data[pos:]
    return bytes(out)


def main(src: str, dst: str) -> None:
    changed = 0
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            data = zin.read(item.filename)
            if item.filename.endswith(".class"):
                patched = patch_class(data)
                if patched != data:
                    changed += 1
                data = patched
            zout.writestr(item, data)
    print(f"{src} -> {dst}: {changed} class dipatch")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
