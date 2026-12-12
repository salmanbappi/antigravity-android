"""
enterprise_auth.py - Patches authclient.(*EnterpriseAuthValidator).Validate gate:
1. Legacy byte signature: ldrb w3,[x0,#8] -> mov w3,#1 ; strb w3,[x0,#8] (23 00 80 52 03 20 00 39).
2. Go pclntab symbol fallback (2.40.0+): branches past the enterprise token check to Valid=true.
"""
import os
import re
import struct
import sys
from typing import Tuple, Dict, Any, List, Optional

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PATCHES_ROOT = os.path.dirname(os.path.dirname(SCRIPT_DIR))
sys.path.insert(0, os.path.join(PATCHES_ROOT, "engine"))

import elf_scanner
import pclntab_scanner

_ARM64_TBZ_W3_BIT0 = rb"[\x03\x23\x43\x63\x83\xa3\xc3\xe3]..\x36"
_ARM64_TOKEN_SETUP = rb"(?:....){1,2}\x03\x10\x06\xa9"
SIG_MGR_RAW = re.compile(rb"(\x03\x20\x40\x39" + _ARM64_TBZ_W3_BIT0 + _ARM64_TOKEN_SETUP + rb")", re.S)
SIG_MGR_PATCHED = re.compile(rb"(\x23\x00\x80\x52\x03\x20\x00\x39" + _ARM64_TOKEN_SETUP + rb")", re.S)
REPL_MGR = b"\x23\x00\x80\x52\x03\x20\x00\x39"
VALIDATE_FUNC = "google3/third_party/jetski/language_server/auth_client/authclient.(*EnterpriseAuthValidator).Validate"
EXPECTED_COUNT = 1


def _is_ldrb_w0_sp(insn: int) -> bool:
    return (insn & 0xFFC003FF) == 0x394003E0


def _decode_tbz_w0_bit0(insn: int, off: int) -> Optional[int]:
    if (insn & 0xFFF8001F) == 0x36000000:
        imm14 = (insn >> 5) & 0x3FFF
        if imm14 & 0x2000:
            imm14 -= 0x4000
        return off + imm14 * 4
    return None


def _encode_b(src_off: int, dst_off: int) -> bytes:
    imm26 = ((dst_off - src_off) >> 2) & 0x03FFFFFF
    return struct.pack("<I", 0x14000000 | imm26)


def _scan_validate_symbol(data: bytes) -> Tuple[List[Tuple[int, bytes]], List[int]]:
    """Locate raw and patched gate checks inside (*EnterpriseAuthValidator).Validate via pclntab."""
    raw_sites: List[Tuple[int, bytes]] = []
    pat_sites: List[int] = []
    bases = elf_scanner.find_elf_headers(data)
    for idx, base in enumerate(bases):
        region_end = bases[idx + 1] if idx + 1 < len(bases) else len(data)
        text = elf_scanner.get_text_section(data, base)
        pcln = pclntab_scanner.find_pclntab(data, base, region_end)
        if not text or not pcln:
            continue
        found = pclntab_scanner.find_function(data, pcln, VALIDATE_FUNC)
        if not found:
            continue
        entry_off, size = found
        if size <= 16:
            continue
        start = text[0] + entry_off
        body = data[start:start + size]
        for rel in range(0, len(body) - 16, 4):
            i0, i1, i2, i3 = struct.unpack_from("<IIII", body, rel)
            if not _is_ldrb_w0_sp(i2):
                continue
            t1 = _decode_tbz_w0_bit0(i1, rel + 4)
            t2 = _decode_tbz_w0_bit0(i3, rel + 12)
            if t1 is None or t2 is None or not (0 <= t1 < len(body) - 8):
                continue
            ti0, ti1 = struct.unpack_from("<II", body, t1)
            if not (_is_ldrb_w0_sp(ti0) and _decode_tbz_w0_bit0(ti1, t1 + 4) is not None):
                continue
            target_rel = t1 + 8
            if _is_ldrb_w0_sp(i0):
                raw_sites.append((start + rel, _encode_b(rel, target_rel)))
            elif (i0 & 0xFC000000) == 0x14000000:
                expected_b = struct.unpack("<I", _encode_b(rel, target_rel))[0]
                if i0 == expected_b:
                    pat_sites.append(start + rel)
    return raw_sites, pat_sites


def scan(data: bytes) -> Tuple[List[int], List[int]]:
    raw = [m.start(1) for m in SIG_MGR_RAW.finditer(data)]
    pat = [m.start(1) for m in SIG_MGR_PATCHED.finditer(data)]
    return raw, pat


def apply(data: bytearray, verify: bool = False, dry_run: bool = False, allow_missing: bool = False) -> Tuple[bool, Dict[str, Any]]:
    raw, pat = scan(data)
    sym_raw: List[Tuple[int, bytes]] = []
    sym_pat: List[int] = []
    if len(raw) + len(pat) == 0:
        sym_raw, sym_pat = _scan_validate_symbol(data)

    raw_offsets = raw + [off for off, _ in sym_raw]
    pat_offsets = pat + sym_pat
    total = len(raw_offsets) + len(pat_offsets)

    info = {
        "name": "enterprise_auth_gate",
        "expected": EXPECTED_COUNT,
        "raw_count": len(raw_offsets),
        "patched_count": len(pat_offsets),
        "raw_offsets": [hex(x) for x in raw_offsets],
        "patched_offsets": [hex(x) for x in pat_offsets],
    }

    if total == 0:
        if allow_missing:
            info["status"] = "skipped_missing"
            return True, info
        info["status"] = "missing_signature"
        return False, info

    if total != EXPECTED_COUNT:
        info["status"] = f"unexpected_count_{total}"
        return False, info

    if verify:
        ok = (len(raw_offsets) == 0 and len(pat_offsets) == EXPECTED_COUNT)
        info["status"] = "verified" if ok else "unverified"
        return ok, info

    if len(raw_offsets) == 0:
        info["status"] = "already_patched"
        return True, info

    if not dry_run:
        for off in raw:
            data[off:off + len(REPL_MGR)] = REPL_MGR
        for off, repl in sym_raw:
            data[off:off + len(repl)] = repl
        info["status"] = "patched"
    else:
        info["status"] = "dry_run"

    return True, info
