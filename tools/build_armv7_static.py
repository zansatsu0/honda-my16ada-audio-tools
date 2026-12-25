#!/usr/bin/env python3
"""
Deterministic freestanding ARMv7a ELF32 static linker for MY16ADA root helpers
(e.g., waa_ap0_ctl.c and mfi_i2c_helper.c).

Compiles a single freestanding C source file with clang to an ARM32 ET_REL
object and resolves ARM ELF32 relocations directly into a compact standalone
Linux ARM EABI static executable (zero Android NDK or cross-binutils required).

Usage:
    build_armv7_static.py <src.c> <out_elf> [obj.o]
"""

import os
import shutil
import struct
import subprocess
import sys

BASE_VADDR = 0x00010000
ELF_HDR_SIZE = 52 + 32  # Elf32_Ehdr (52) + 1x Elf32_Phdr (32) = 84 bytes

# ARM ELF32 relocation types
R_ARM_ABS32 = 2
R_ARM_REL32 = 3
R_ARM_CALL = 28
R_ARM_JUMP24 = 29
R_ARM_MOVW_ABS_NC = 43
R_ARM_MOVT_ABS = 44


def find_clang() -> str:
    env_cc = os.environ.get("ARMV7_CLANG") or os.environ.get("CC")
    if env_cc and "clang" in os.path.basename(env_cc):
        resolved = shutil.which(env_cc)
        if resolved:
            return resolved
    for cand in ("clang-21", "clang-20", "clang-19", "clang-18", "clang-17", "clang-16", "clang"):
        resolved = shutil.which(cand)
        if resolved:
            return resolved
    raise RuntimeError(
        "No clang compiler found on PATH. Install clang (e.g. `sudo apt install clang`) "
        "or set ARMV7_CLANG=/path/to/clang."
    )


def link_armv7_static(src_c: str, out_elf: str, obj_path: str) -> int:
    os.makedirs(os.path.dirname(os.path.abspath(out_elf)), exist_ok=True)
    os.makedirs(os.path.dirname(os.path.abspath(obj_path)), exist_ok=True)

    clang_bin = find_clang()
    subprocess.check_call([
        clang_bin,
        "--target=armv7a-linux-androideabi",
        "-marm",
        "-march=armv7-a",
        "-Oz",
        "-ffreestanding",
        "-nostdlib",
        "-fno-builtin",
        "-fno-stack-protector",
        "-fno-unwind-tables",
        "-fno-asynchronous-unwind-tables",
        "-Wall",
        "-Wextra",
        "-c",
        src_c,
        "-o",
        obj_path,
    ])

    with open(obj_path, "rb") as f:
        raw = f.read()

    e_shoff = struct.unpack_from("<I", raw, 32)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<3H", raw, 46)
    shdrs = []
    for i in range(e_shnum):
        sh = raw[e_shoff + i * e_shentsize : e_shoff + (i + 1) * e_shentsize]
        shdrs.append(struct.unpack("<10I", sh))

    shstr_off, shstr_sz = shdrs[e_shstrndx][4], shdrs[e_shstrndx][5]
    shstr = raw[shstr_off : shstr_off + shstr_sz]

    def sec_name(idx: int) -> str:
        nm_off = shdrs[idx][0]
        return shstr[nm_off:].split(b"\x00", 1)[0].decode("ascii", "replace")

    # Place .text.entry first, then remaining SHF_ALLOC sections
    alloc_order = []
    for idx, sh in enumerate(shdrs):
        if sh[2] & 0x2:  # SHF_ALLOC
            nm = sec_name(idx)
            if nm.startswith(".ARM.exidx"):
                continue
            alloc_order.append((0 if nm == ".text.entry" else 1, idx, nm))
    alloc_order.sort()

    image = bytearray()
    sec_vaddr = {}
    for _, idx, _ in alloc_order:
        sh_type, _, _, sh_offset, sh_size, _, _, sh_addralign, _ = shdrs[idx][1:]
        align = max(4, sh_addralign)
        while (ELF_HDR_SIZE + len(image)) % align != 0:
            image.append(0)
        sec_vaddr[idx] = BASE_VADDR + ELF_HDR_SIZE + len(image)
        if sh_type == 8:  # SHT_NOBITS (.bss)
            image.extend(b"\x00" * sh_size)
        else:
            image.extend(raw[sh_offset : sh_offset + sh_size])

    symtab_idx = next(i for i, sh in enumerate(shdrs) if sh[1] == 2)  # SHT_SYMTAB
    sym_off, sym_sz, str_idx = shdrs[symtab_idx][4], shdrs[symtab_idx][5], shdrs[symtab_idx][6]
    str_off, str_sz = shdrs[str_idx][4], shdrs[str_idx][5]
    strtab = raw[str_off : str_off + str_sz]

    syms = []
    for pos in range(sym_off, sym_off + sym_sz, 16):
        st_name, st_value, st_size, st_info, st_other, st_shndx = struct.unpack_from("<IIIBBH", raw, pos)
        nm = strtab[st_name:].split(b"\x00", 1)[0].decode("ascii", "replace")
        addr = sec_vaddr[st_shndx] + st_value if st_shndx in sec_vaddr else 0
        syms.append((nm, addr, st_shndx))

    # Apply SHT_REL (type 9) relocations
    for idx, sh in enumerate(shdrs):
        if sh[1] != 9:  # SHT_REL
            continue
        target_sec = sh[7]  # sh_info
        if target_sec not in sec_vaddr:
            continue
        rel_off, rel_sz = sh[4], sh[5]
        for pos in range(rel_off, rel_off + rel_sz, 8):
            r_offset, r_info = struct.unpack_from("<II", raw, pos)
            sym_i = r_info >> 8
            r_type = r_info & 0xFF
            sym_nm, S, sym_shndx = syms[sym_i]
            if sym_shndx == 0:
                raise RuntimeError(f"Undefined external symbol: {sym_nm}")
            P = sec_vaddr[target_sec] + r_offset
            img_off = P - (BASE_VADDR + ELF_HDR_SIZE)
            insn = struct.unpack_from("<I", image, img_off)[0]

            if r_type == R_ARM_ABS32:
                A = insn
                struct.pack_into("<I", image, img_off, (S + A) & 0xFFFFFFFF)
            elif r_type == R_ARM_REL32:
                A = insn if insn < 0x80000000 else insn - 0x100000000
                struct.pack_into("<I", image, img_off, (S + A - P) & 0xFFFFFFFF)
            elif r_type in (R_ARM_CALL, R_ARM_JUMP24):
                imm24 = insn & 0x00FFFFFF
                if imm24 & 0x00800000:
                    imm24 -= 0x01000000
                A = imm24 << 2
                disp = (S + A - P) >> 2
                insn = (insn & 0xFF000000) | (disp & 0x00FFFFFF)
                struct.pack_into("<I", image, img_off, insn)
            elif r_type == R_ARM_MOVW_ABS_NC:
                A = ((insn >> 4) & 0xF000) | (insn & 0xFFF)
                if A & 0x8000:
                    A -= 0x10000
                val = (S + A) & 0xFFFF
                insn = (insn & 0xFFF0F000) | ((val & 0xF000) << 4) | (val & 0xFFF)
                struct.pack_into("<I", image, img_off, insn)
            elif r_type == R_ARM_MOVT_ABS:
                A = ((insn >> 4) & 0xF000) | (insn & 0xFFF)
                if A & 0x8000:
                    A -= 0x10000
                val = ((S + A) >> 16) & 0xFFFF
                insn = (insn & 0xFFF0F000) | ((val & 0xF000) << 4) | (val & 0xFFF)
                struct.pack_into("<I", image, img_off, insn)
            else:
                raise RuntimeError(f"Unsupported ARM relocation type {r_type} for {sym_nm}")

    entry_vaddr = BASE_VADDR + ELF_HDR_SIZE
    total_filesz = ELF_HDR_SIZE + len(image)

    e_ident = b"\x7fELF\x01\x01\x01\x00" + b"\x00" * 8
    ehdr = struct.pack(
        "<16sHHIIIIIHHHHHH",
        e_ident,
        2,              # ET_EXEC
        40,             # EM_ARM
        1,              # EV_CURRENT
        entry_vaddr,
        52,             # e_phoff
        0,              # e_shoff
        0x05000200,     # EF_ARM_EABI_VER5 | soft-float ABI
        52,             # e_ehsize
        32,             # e_phentsize
        1,              # e_phnum
        0,
        0,
        0,
    )
    phdr = struct.pack(
        "<IIIIIIII",
        1,              # PT_LOAD
        0,              # p_offset
        BASE_VADDR,     # p_vaddr
        BASE_VADDR,     # p_paddr
        total_filesz,   # p_filesz
        total_filesz,   # p_memsz
        7,              # PF_R | PF_W | PF_X
        0x1000,         # p_align
    )

    with open(out_elf, "wb") as f:
        f.write(ehdr)
        f.write(phdr)
        f.write(image)
    os.chmod(out_elf, 0o755)
    print(f"Built static ARMv7 helper: {out_elf} ({total_filesz} bytes via {os.path.basename(clang_bin)})")
    return 0


def main() -> int:
    if len(sys.argv) < 3 or len(sys.argv) > 4:
        print(f"Usage: {sys.argv[0]} <src.c> <out_elf> [obj.o]", file=sys.stderr)
        return 2
    src_c = os.path.abspath(sys.argv[1])
    out_elf = os.path.abspath(sys.argv[2])
    obj_path = os.path.abspath(sys.argv[3]) if len(sys.argv) == 4 else (out_elf + ".o")
    return link_armv7_static(src_c, out_elf, obj_path)


if __name__ == "__main__":
    sys.exit(main())
