import io
import struct
import unittest
import zipfile

from verify_apk import check_elf_alignment


def segment(align=16384, address=16384, kind=1):
    return struct.pack("<II6Q", kind, 5, 0, address, 0, 64, 64, align)


def elf(*segments):
    header = bytearray(64)
    header[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<Q", header, 32, 64)
    struct.pack_into("<HH", header, 54, 56, len(segments))
    return bytes(header) + b"".join(segments)


class AlignmentTest(unittest.TestCase):
    def test_packaging(self):
        name = "lib/arm64-v8a/example.so"
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            with self.subTest(method=method), zipfile.ZipFile(io.BytesIO(), "w", method) as z:
                z.writestr(name, elf(segment(), segment(65536, 65536)))
                with z.open(name) as stream:
                    check_elf_alignment(stream, name)

    def test_checks_every_load(self):
        for bad in (segment(4096), segment(24576), segment(address=4096)):
            with self.subTest(bad=bad), self.assertRaisesRegex(SystemExit, "LOAD 1"):
                check_elf_alignment(io.BytesIO(elf(segment(), bad)), "lib.so")

    def test_invalid_library(self):
        for data in (bytes(64), elf(), elf(segment(kind=4)), elf(segment())[:-1]):
            with self.subTest(size=len(data)), self.assertRaises(SystemExit):
                check_elf_alignment(io.BytesIO(data), "lib.so")

    def test_ignores_non_load(self):
        check_elf_alignment(io.BytesIO(elf(segment(4, kind=4), segment())), "lib.so")
