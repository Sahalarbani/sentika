#!/usr/bin/env python3
"""Verifikasi referensi jar terpatch ke shim id.sentika.httpcompat.

Latar: Sentika v1.1.0 crash di HP user saat Hubungkan dengan
IncompatibleClassChangeError: HttpRequest$Builder di JDK asli adalah
INTERFACE, shim dibuat sebagai class, bytecode library memanggilnya
dengan invokeinterface dan ART menolak. Compile hijau tidak menangkap
ini karena jar library tidak pernah di-compile melawan shim.

Script ini memindai constant pool + bytecode jar terpatch dan
memastikan setiap referensi ke id/sentika/httpcompat/* cocok dengan
deklarasi shim (dibaca dari source .java shim):
- invokeinterface hanya ke interface, invokevirtual/invokespecial
  hanya ke class, invokestatic hanya ke method static, dst.
- method/field yang dirujuk benar-benar ada (nama + descriptor erasure)
  di tipe shim atau supertype-nya.
- class library yang extends/implements tipe shim cocok jenisnya.
- setiap Class reference ke shim menunjuk tipe yang ada.

Jalankan: verify_shim_refs.py <dir source shim> <jar terpatch>...
Exit 1 bila ada mismatch.
"""
import re
import struct
import sys
import zipfile
from pathlib import Path

SHIM_PREFIX = "id/sentika/httpcompat/"
CP_SIZES = {3: 4, 4: 4, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
            15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
PRIMITIVES = {"void": "V", "boolean": "Z", "byte": "B", "char": "C",
              "short": "S", "int": "I", "long": "J", "float": "F",
              "double": "D"}
JAVA_LANG = {"String", "Object", "Throwable", "Exception",
             "RuntimeException", "Class", "Enum", "Number", "Boolean",
             "Integer", "Long", "Double", "Float", "Character", "Byte",
             "Short", "StringBuilder", "Iterable", "Comparable"}
# Method warisan JDK yang boleh dipanggil lewat tipe shim.
JDK_INHERITED = {
    ("toString", "()Ljava/lang/String;"), ("hashCode", "()I"),
    ("equals", "(Ljava/lang/Object;)Z"), ("getClass", "()Ljava/lang/Class;"),
    ("notify", "()V"), ("notifyAll", "()V"), ("wait", "()V"),
    ("wait", "(J)V"), ("wait", "(JI)V"),
    ("name", "()Ljava/lang/String;"), ("ordinal", "()I"),
    ("compareTo", "(Ljava/lang/Object;)I"),
    ("getMessage", "()Ljava/lang/String;"),
    ("getCause", "()Ljava/lang/Throwable;"),
    ("printStackTrace", "()V"), ("getStackTrace", "()[Ljava/lang/StackTraceElement;"),
    ("values", None), ("valueOf", None),  # enum, descriptor beda per tipe
}


# ---------------------------------------------------------------- shim parse
class ShimType:
    def __init__(self, internal, kind):
        self.internal = internal          # id/sentika/httpcompat/HttpRequest$Builder
        self.kind = kind                  # class | interface | enum
        self.supers = []                  # internal names (shim atau JDK)
        self.methods = {}                 # (name, desc) -> is_static
        self.fields = {}                  # (name, desc) -> is_static


def strip_generics(s):
    out, depth = [], 0
    for ch in s:
        if ch == "<":
            depth += 1
        elif ch == ">":
            depth -= 1
        elif depth == 0:
            out.append(ch)
    return "".join(out)


class ShimParser:
    def __init__(self, src_dir):
        self.types = {}
        self.files = sorted(Path(src_dir).glob("*.java"))
        # Pass 1: kumpulkan nama tipe + jenis + nesting.
        self.file_info = {}
        for f in self.files:
            self._scan_types(f)
        # Pass 2: method/field per tipe.
        for f in self.files:
            self._scan_members(f)

    def _clean(self, text):
        text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
        text = re.sub(r"//[^\n]*", "", text)
        text = re.sub(r'"(?:\\.|[^"\\])*"', '""', text)
        return text

    def _scan_types(self, path):
        text = self._clean(path.read_text())
        pkg = re.search(r"package\s+([\w.]+);", text).group(1).replace(".", "/")
        imports = {}
        for m in re.finditer(r"import\s+([\w.]+);", text):
            fqn = m.group(1)
            imports[fqn.rsplit(".", 1)[1]] = fqn.replace(".", "/")
        # Lacak nesting dengan posisi kurung kurawal.
        decls = []
        for m in re.finditer(
                r"\b(class|interface|enum)\s+(\w+)\s*(?:<[^>{]*>)?\s*"
                r"(?:extends\s+([\w.<>,\s]+?))?\s*(?:implements\s+([\w.<>,\s]+?))?\s*\{",
                text):
            decls.append((m.start(), m.end() - 1, m.group(1), m.group(2),
                          m.group(3), m.group(4)))
        # Tentukan parent tiap deklarasi dari rentang kurung.
        spans = []
        for start, brace, kind, name, ext, impl in decls:
            depth, i = 0, brace
            while i < len(text):
                if text[i] == "{":
                    depth += 1
                elif text[i] == "}":
                    depth -= 1
                    if depth == 0:
                        break
                i += 1
            spans.append([start, brace, i, kind, name, ext, impl, None])
        for s in spans:
            parents = [p for p in spans if p is not s and p[1] < s[0] < p[2]]
            if parents:
                s[7] = max(parents, key=lambda p: p[0])
        for s in spans:
            chain, cur = [], s
            while cur is not None:
                chain.append(cur[4])
                cur = cur[7]
            chain.reverse()
            internal = pkg + "/" + "$".join(chain)
            s.append(internal)
            t = ShimType(internal, s[3])
            self.types[internal] = t
        self.file_info[path] = (text, pkg, imports, spans)
        # Supertype sesudah semua tipe file ini dikenal (resolve butuh registry
        # global; ditunda ke akhir pass 1 semua file).
        for s in spans:
            t = self.types[s[8]]
            t._pending_supers = (s[5], s[6], path)

    def resolve(self, type_name, path, enclosing_internal=None):
        """Nama tipe source -> descriptor."""
        t = strip_generics(type_name).strip()
        t = re.sub(r"@\w+\s*", "", t).strip()
        dims = 0
        while t.endswith("[]") or t.endswith("..."):
            dims += 1
            t = t[:-2].strip() if t.endswith("[]") else t[:-3].strip()
        if t in PRIMITIVES:
            return "[" * dims + PRIMITIVES[t]
        if len(t) == 1 and t.isupper():        # type variable -> erasure
            return "[" * dims + "Ljava/lang/Object;"
        _, pkg, imports, _ = self.file_info[path]
        internal = None
        candidates = []
        if enclosing_internal:
            # Nama bersarang di dalam tipe yang sedang dideklarasikan.
            candidates.append(enclosing_internal + "$" + t.replace(".", "$"))
            parent = enclosing_internal.rsplit("$", 1)[0]
            candidates.append(parent + "$" + t.replace(".", "$"))
        candidates.append(pkg + "/" + t.replace(".", "$"))
        first = t.split(".")[0]
        if first in imports:
            rest = t[len(first):].replace(".", "$")
            candidates.append(imports[first] + rest)
        if "." not in t and t in JAVA_LANG:
            candidates.append("java/lang/" + t)
        if "." in t and t[0].islower():        # sudah FQN
            candidates.append(t.replace(".", "/"))
        for c in candidates:
            if c in self.types:
                internal = c
                break
        if internal is None:
            for c in candidates:
                if not c.startswith(pkg + "/"):
                    internal = c
                    break
        if internal is None:
            internal = pkg + "/" + t.replace(".", "$")
        return "[" * dims + "L" + internal + ";"

    def _finish_supers(self):
        for t in self.types.values():
            ext, impl, path = t._pending_supers
            names = []
            if ext:
                names += [x.strip() for x in strip_generics(ext).split(",")]
            if impl:
                names += [x.strip() for x in strip_generics(impl).split(",")]
            for n in names:
                if not n:
                    continue
                desc = self.resolve(n, path, t.internal)
                if desc.startswith("L"):
                    t.supers.append(desc[1:-1])

    def _scan_members(self, path):
        text, pkg, imports, spans = self.file_info[path]
        for s in spans:
            t = self.types[s[8]]
            body_start, body_end = s[1] + 1, s[2]
            # Buang isi tipe bersarang + isi method (kurung bersarang >0
            # relatif terhadap badan tipe) supaya hanya deklarasi level
            # tipe yang tersisa; deklarasi method berakhir di '{' atau ';'.
            chars = list(text[body_start:body_end])
            depth = 0
            for i, ch in enumerate(chars):
                if ch == "{":
                    depth += 1
                    if depth > 1:
                        chars[i] = " "
                elif ch == "}":
                    if depth > 1:
                        chars[i] = " "
                    depth -= 1
                elif depth >= 1:
                    chars[i] = " " if ch != "\n" else "\n"
            body = "".join(chars)
            # Enum constants: daftar sebelum ';' pertama.
            if t.kind == "enum":
                head = body.split(";", 1)[0]
                for name in re.findall(r"\b([A-Z][A-Z0-9_]*)\b", head):
                    t.fields[(name, "L" + t.internal + ";")] = True
            # Method: [modifier] ReturnType name(params) [throws ...] ({|;)
            for m in re.finditer(
                    r"(?:(?<=[;{}])|^)\s*"
                    r"((?:public|private|protected|static|final|abstract|"
                    r"default|synchronized|native|\s)+)?"
                    r"(?:<[^>]+>\s*)?"
                    r"([\w.]+(?:<[^;{}()]*>)?(?:\[\])*(?:\.\.\.)?)\s+(\w+)\s*\(([^)]*)\)"
                    r"\s*(?:throws\s+[\w.,\s]+)?[{;]",
                    body):
                mods, ret, name, params = m.groups()
                if name in ("if", "while", "for", "switch", "catch",
                            "return", "new"):
                    continue
                desc = self._method_desc(ret, params, path, t.internal)
                t.methods[(name, desc)] = bool(mods and "static" in mods)
            # Constructor: [modifier] TypeName(params) {
            simple = t.internal.rsplit("/", 1)[1].rsplit("$", 1)[-1]
            for m in re.finditer(
                    r"(?:(?<=[;{}])|^)\s*(?:public|private|protected|\s)*"
                    + re.escape(simple) + r"\s*\(([^)]*)\)\s*(?:throws\s+[\w.,\s]+)?\{",
                    body):
                desc = self._method_desc("void", m.group(1), path, t.internal)
                t.methods[("<init>", desc)] = False
            if not any(n == "<init>" for n, _ in t.methods) and t.kind == "class":
                t.methods[("<init>", "()V")] = False
            # Field: [modifier] Type name [= ...];
            for m in re.finditer(
                    r"(?:(?<=[;{}])|^)\s*"
                    r"((?:public|private|protected|static|final|volatile|"
                    r"transient|\s)+)"
                    r"([\w.]+(?:<[^;{}()]*>)?(?:\[\])*(?:\.\.\.)?)\s+(\w+)\s*(?:=[^;]*)?;",
                    body):
                mods, ftype, name = m.groups()
                if "(" in ftype:
                    continue
                desc = self.resolve(ftype, path, t.internal)
                t.fields[(name, desc)] = bool("static" in mods)

    def _method_desc(self, ret, params, path, enclosing):
        parts = []
        params = params.strip()
        if params:
            # Pisah koma di luar generics.
            depth, cur = 0, ""
            for ch in params:
                if ch == "<":
                    depth += 1
                elif ch == ">":
                    depth -= 1
                if ch == "," and depth == 0:
                    parts.append(cur)
                    cur = ""
                else:
                    cur += ch
            parts.append(cur)
        descs = []
        for p in parts:
            p = re.sub(r"\bfinal\b", "", p).strip()
            p = re.sub(r"@\w+\s*", "", p)
            # Buang nama parameter (token terakhir) kecuali varargs/array
            # menempel di nama: "String... headers" / "byte[] b".
            tokens = p.rsplit(None, 1)
            type_name = tokens[0] if len(tokens) == 2 else p
            descs.append(self.resolve(type_name, path, enclosing))
        return "(" + "".join(descs) + ")" + self.resolve(ret, path, enclosing)

    def lookup(self, internal, name, desc, table):
        """Cari method/field di tipe shim + supertype shim. None bila tidak
        ada; 'jdk' bila rantai supertype keluar shim (warisan JDK)."""
        seen, stack, exits = set(), [internal], False
        while stack:
            cur = stack.pop()
            if cur in seen:
                continue
            seen.add(cur)
            t = self.types.get(cur)
            if t is None:
                exits = True
                continue
            members = t.methods if table == "methods" else t.fields
            if (name, desc) in members:
                return members[(name, desc)]
            stack.extend(t.supers)
            if t.kind == "enum":
                exits = True
        return "jdk" if exits else None


# ------------------------------------------------------------------ jar parse
# Panjang operand per opcode (selain tableswitch/lookupswitch/wide).
OPERAND_LEN = [0] * 256
for _op, _ln in {
    0x10: 1, 0x11: 2, 0x12: 1, 0x13: 2, 0x14: 2,
    0x15: 1, 0x16: 1, 0x17: 1, 0x18: 1, 0x19: 1,
    0x36: 1, 0x37: 1, 0x38: 1, 0x39: 1, 0x3a: 1,
    0x84: 2, 0x99: 2, 0x9a: 2, 0x9b: 2, 0x9c: 2, 0x9d: 2, 0x9e: 2,
    0x9f: 2, 0xa0: 2, 0xa1: 2, 0xa2: 2, 0xa3: 2, 0xa4: 2, 0xa5: 2,
    0xa6: 2, 0xa7: 2, 0xa8: 2, 0xb2: 2, 0xb3: 2, 0xb4: 2, 0xb5: 2,
    0xb6: 2, 0xb7: 2, 0xb8: 2, 0xb9: 4, 0xba: 4, 0xbb: 2, 0xbc: 1,
    0xbd: 2, 0xc0: 2, 0xc1: 2, 0xc6: 2, 0xc7: 2, 0xc8: 4, 0xc9: 4,
}.items():
    OPERAND_LEN[_op] = _ln
INVOKE_OPS = {0xb6: "invokevirtual", 0xb7: "invokespecial",
              0xb8: "invokestatic", 0xb9: "invokeinterface"}
FIELD_OPS = {0xb2: "getstatic", 0xb3: "putstatic",
             0xb4: "getfield", 0xb5: "putfield"}


def parse_class(data):
    if data[:4] != b"\xca\xfe\xba\xbe":
        return None
    cp_count = struct.unpack(">H", data[8:10])[0]
    pos, cp, i = 10, [None] * cp_count, 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            ln = struct.unpack(">H", data[pos:pos + 2])[0]
            cp[i] = (1, data[pos + 2:pos + 2 + ln].decode("utf-8", "replace"))
            pos += 2 + ln
        elif tag in (5, 6):
            cp[i] = (tag, data[pos:pos + 8])
            pos += 8
            i += 1
        elif tag in CP_SIZES:
            sz = CP_SIZES[tag]
            cp[i] = (tag, data[pos:pos + sz])
            pos += sz
        else:
            raise ValueError(f"tag constant pool tidak dikenal: {tag}")
        i += 1

    def utf(idx):
        return cp[idx][1]

    def cls_name(idx):
        if idx == 0:
            return None
        return utf(struct.unpack(">H", cp[idx][1])[0])

    access = struct.unpack(">H", data[pos:pos + 2])[0]
    this = cls_name(struct.unpack(">H", data[pos + 2:pos + 4])[0])
    sup = cls_name(struct.unpack(">H", data[pos + 4:pos + 6])[0])
    icount = struct.unpack(">H", data[pos + 6:pos + 8])[0]
    pos += 8
    ifaces = []
    for _ in range(icount):
        ifaces.append(cls_name(struct.unpack(">H", data[pos:pos + 2])[0]))
        pos += 2

    def skip_members(pos):
        count = struct.unpack(">H", data[pos:pos + 2])[0]
        pos += 2
        codes = []
        for _ in range(count):
            pos += 6  # access, name, descriptor
            acount = struct.unpack(">H", data[pos:pos + 2])[0]
            pos += 2
            for _ in range(acount):
                aname = utf(struct.unpack(">H", data[pos:pos + 2])[0])
                alen = struct.unpack(">I", data[pos + 2:pos + 6])[0]
                if aname == "Code":
                    code_len = struct.unpack(
                        ">I", data[pos + 10:pos + 14])[0]
                    codes.append(data[pos + 14:pos + 14 + code_len])
                pos += 6 + alen
        return pos, codes

    pos, _ = skip_members(pos)          # fields
    pos, codes = skip_members(pos)      # methods
    return {"cp": cp, "access": access, "this": this, "super": sup,
            "ifaces": ifaces, "codes": codes}


def ref_parts(cp, idx):
    tag, val = cp[idx]
    ci, ni = struct.unpack(">HH", val)
    owner = cp[struct.unpack(">H", cp[ci][1])[0]][1]
    nt = cp[ni][1]
    name = cp[struct.unpack(">H", nt[:2])[0]][1]
    desc = cp[struct.unpack(">H", nt[2:])[0]][1]
    return tag, owner, name, desc


def scan_code(code):
    """Hasilkan (opcode, cp_index) untuk invoke/field instruction."""
    i = 0
    while i < len(code):
        op = code[i]
        if op in INVOKE_OPS or op in FIELD_OPS:
            yield op, struct.unpack(">H", code[i + 1:i + 3])[0]
        if op == 0xaa:  # tableswitch
            pad = (4 - ((i + 1) % 4)) % 4
            base = i + 1 + pad
            low, high = struct.unpack(">ii", code[base + 4:base + 12])
            i = base + 12 + max(high - low + 1, 0) * 4
            continue
        if op == 0xab:  # lookupswitch
            pad = (4 - ((i + 1) % 4)) % 4
            base = i + 1 + pad
            npairs = struct.unpack(">i", code[base + 4:base + 8])[0]
            i = base + 8 + npairs * 8
            continue
        if op == 0xc4:  # wide
            i += 6 if code[i + 1] == 0x84 else 4
            continue
        if op == 0xc5:  # multianewarray
            i += 4
            continue
        i += 1 + OPERAND_LEN[op]


# --------------------------------------------------------------------- checks
def main():
    src_dir, jars = sys.argv[1], sys.argv[2:]
    shim = ShimParser(src_dir)
    shim._finish_supers()
    errors, checked = [], 0

    def err(where, msg):
        errors.append(f"{where}: {msg}")

    for jar in jars:
        with zipfile.ZipFile(jar) as z:
            for entry in z.namelist():
                if not entry.endswith(".class"):
                    continue
                info = parse_class(z.read(entry))
                if info is None:
                    continue
                cp, this = info["cp"], info["this"]
                # extends / implements ke shim
                if info["super"] and info["super"].startswith(SHIM_PREFIX):
                    checked += 1
                    t = shim.types.get(info["super"])
                    if t is None:
                        err(this, f"extends shim tidak ada {info['super']}")
                    elif t.kind == "interface":
                        err(this, f"extends interface shim {info['super']}")
                for iface in info["ifaces"]:
                    if iface and iface.startswith(SHIM_PREFIX):
                        checked += 1
                        t = shim.types.get(iface)
                        if t is None:
                            err(this, f"implements shim tidak ada {iface}")
                        elif t.kind != "interface":
                            err(this, f"implements {t.kind} shim {iface}, "
                                      "harus interface")
                # Class reference + method handle di constant pool
                for idx, e in enumerate(cp):
                    if e is None:
                        continue
                    if e[0] == 7:  # Class
                        name = cp[struct.unpack(">H", e[1])[0]][1]
                        if name.startswith(SHIM_PREFIX):
                            checked += 1
                            if name not in shim.types:
                                err(this, f"referensi class shim tidak ada {name}")
                    elif e[0] == 15:  # MethodHandle
                        kind = e[1][0]
                        refi = struct.unpack(">H", e[1][1:3])[0]
                        if cp[refi] and cp[refi][0] in (9, 10, 11):
                            _, owner, name, desc = ref_parts(cp, refi)
                            if owner.startswith(SHIM_PREFIX):
                                checked += 1
                                t = shim.types.get(owner)
                                if t is None:
                                    err(this, f"methodhandle ke shim tidak ada {owner}")
                                elif kind == 9 and t.kind != "interface":
                                    err(this, f"methodhandle invokeInterface ke "
                                              f"{t.kind} {owner}.{name}{desc}")
                                elif kind in (5, 7, 8) and t.kind == "interface":
                                    err(this, f"methodhandle kind {kind} ke "
                                              f"interface {owner}.{name}{desc}")
                # Invoke/field instruction di bytecode
                for code in info["codes"]:
                    for op, cp_idx in scan_code(code):
                        if cp_idx >= len(cp) or cp[cp_idx] is None:
                            continue
                        if cp[cp_idx][0] not in (9, 10, 11):
                            continue
                        tag, owner, name, desc = ref_parts(cp, cp_idx)
                        if not owner.startswith(SHIM_PREFIX):
                            continue
                        checked += 1
                        t = shim.types.get(owner)
                        opname = INVOKE_OPS.get(op) or FIELD_OPS.get(op)
                        where = f"{this} {opname} {owner}.{name}{desc}"
                        if t is None:
                            err(where, "tipe shim tidak ada")
                            continue
                        if op in INVOKE_OPS:
                            if tag == 11 and t.kind != "interface":
                                err(where, f"InterfaceMethodref ke {t.kind}")
                            if tag == 10 and t.kind == "interface" and name != "<init>":
                                err(where, "Methodref ke interface")
                            if opname == "invokeinterface" and t.kind != "interface":
                                err(where, f"invokeinterface ke {t.kind}")
                            if opname in ("invokevirtual", "invokespecial") \
                                    and t.kind == "interface":
                                err(where, f"{opname} ke interface")
                            found = shim.lookup(owner, name, desc, "methods")
                            if found is None:
                                err(where, "method tidak ada di shim")
                            elif found == "jdk":
                                if (name, desc) not in JDK_INHERITED and \
                                        (name, None) not in JDK_INHERITED:
                                    err(where, "method tidak ada di shim "
                                               "(bukan warisan JDK dikenal)")
                            elif opname == "invokestatic" and not found:
                                err(where, "invokestatic ke method instance")
                            elif opname != "invokestatic" and found:
                                err(where, f"{opname} ke method static")
                        else:
                            found = shim.lookup(owner, name, desc, "fields")
                            if found is None or found == "jdk":
                                err(where, "field tidak ada di shim")
                            elif opname in ("getstatic", "putstatic") and not found:
                                err(where, f"{opname} ke field instance")
                            elif opname in ("getfield", "putfield") and found:
                                err(where, f"{opname} ke field static")
    print(f"diperiksa {checked} referensi shim dari {len(jars)} jar, "
          f"{len(shim.types)} tipe shim")
    if errors:
        print(f"GAGAL: {len(errors)} mismatch shim (kelas crash "
              "IncompatibleClassChangeError/NoSuchMethodError):")
        for e in sorted(set(errors)):
            print(" -", e)
        return 1
    print("OK: semua referensi cocok dengan deklarasi shim")
    return 0


if __name__ == "__main__":
    sys.exit(main())
