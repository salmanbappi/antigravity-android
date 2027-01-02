#!/usr/bin/env python3
"""
Decode embedded base64 protobuf FileDescriptorProto definitions (Bd("..."))
from web/main.js and emit a structured RPC & message schema inventory.

Zero external dependencies: implements the minimal protobuf wire reader needed
for google.protobuf.{File,Service,Method,Descriptor,Field}DescriptorProto.
"""

import base64
import json
import os
import sys
from pathlib import Path


def _read_varint(buf: bytes, pos: int) -> tuple[int, int]:
    result = 0
    shift = 0
    while True:
        if pos >= len(buf):
            raise ValueError("truncated varint")
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7
        if shift > 70:
            raise ValueError("varint too long")


def _iter_fields(buf: bytes):
    pos = 0
    end = len(buf)
    while pos < end:
        tag, pos = _read_varint(buf, pos)
        field_num = tag >> 3
        wire_type = tag & 0x07
        if wire_type == 0:
            val, pos = _read_varint(buf, pos)
            yield field_num, wire_type, val
        elif wire_type == 1:
            if pos + 8 > end:
                break
            yield field_num, wire_type, buf[pos : pos + 8]
            pos += 8
        elif wire_type == 2:
            length, pos = _read_varint(buf, pos)
            if pos + length > end:
                break
            yield field_num, wire_type, buf[pos : pos + length]
            pos += length
        elif wire_type == 5:
            if pos + 4 > end:
                break
            yield field_num, wire_type, buf[pos : pos + 4]
            pos += 4
        else:
            break


FIELD_TYPE_NAMES = {
    1: "double",
    2: "float",
    3: "int64",
    4: "uint64",
    5: "int32",
    6: "fixed64",
    7: "fixed32",
    8: "bool",
    9: "string",
    10: "group",
    11: "message",
    12: "bytes",
    13: "uint32",
    14: "enum",
    15: "sfixed32",
    16: "sfixed64",
    17: "sint32",
    18: "sint64",
}


def parse_field_descriptor(buf: bytes) -> dict:
    name = ""
    number = 0
    label = 1
    ftype = 0
    type_name = ""
    json_name = ""
    for fnum, wtype, val in _iter_fields(buf):
        if fnum == 1 and wtype == 2:
            name = val.decode("utf-8", errors="replace")
        elif fnum == 3 and wtype == 0:
            number = val
        elif fnum == 4 and wtype == 0:
            label = val
        elif fnum == 5 and wtype == 0:
            ftype = val
        elif fnum == 6 and wtype == 2:
            type_name = val.decode("utf-8", errors="replace")
        elif fnum == 10 and wtype == 2:
            json_name = val.decode("utf-8", errors="replace")
    return {
        "name": name,
        "jsonName": json_name or name,
        "number": number,
        "repeated": label == 3,
        "type": FIELD_TYPE_NAMES.get(ftype, str(ftype)),
        "typeName": type_name.lstrip(".") if type_name else "",
    }


def parse_message_descriptor(buf: bytes, prefix: str = "") -> list[dict]:
    name = ""
    fields = []
    nested_raw = []
    for fnum, wtype, val in _iter_fields(buf):
        if fnum == 1 and wtype == 2:
            name = val.decode("utf-8", errors="replace")
        elif fnum == 2 and wtype == 2:
            fields.append(parse_field_descriptor(val))
        elif fnum == 3 and wtype == 2:
            nested_raw.append(val)
    full_name = f"{prefix}.{name}" if prefix else name
    out = [{"name": full_name, "fields": fields}]
    for nraw in nested_raw:
        out.extend(parse_message_descriptor(nraw, full_name))
    return out


def parse_method_descriptor(buf: bytes) -> dict:
    name = ""
    input_type = ""
    output_type = ""
    client_streaming = False
    server_streaming = False
    for fnum, wtype, val in _iter_fields(buf):
        if fnum == 1 and wtype == 2:
            name = val.decode("utf-8", errors="replace")
        elif fnum == 2 and wtype == 2:
            input_type = val.decode("utf-8", errors="replace").lstrip(".")
        elif fnum == 3 and wtype == 2:
            output_type = val.decode("utf-8", errors="replace").lstrip(".")
        elif fnum == 5 and wtype == 0:
            client_streaming = bool(val)
        elif fnum == 6 and wtype == 0:
            server_streaming = bool(val)
    if client_streaming and server_streaming:
        kind = "bidi_streaming"
    elif server_streaming:
        kind = "server_streaming"
    elif client_streaming:
        kind = "client_streaming"
    else:
        kind = "unary"
    return {
        "name": name,
        "kind": kind,
        "inputType": input_type,
        "outputType": output_type,
    }


def parse_service_descriptor(buf: bytes, pkg: str) -> dict:
    name = ""
    methods = []
    for fnum, wtype, val in _iter_fields(buf):
        if fnum == 1 and wtype == 2:
            name = val.decode("utf-8", errors="replace")
        elif fnum == 2 and wtype == 2:
            methods.append(parse_method_descriptor(val))
    full_name = f"{pkg}.{name}" if pkg else name
    for m in methods:
        m["path"] = f"{full_name}/{m['name']}"
    return {
        "name": name,
        "fullName": full_name,
        "methods": methods,
    }


def parse_file_descriptor(buf: bytes) -> dict:
    file_name = ""
    pkg = ""
    services = []
    messages = []
    for fnum, wtype, val in _iter_fields(buf):
        if fnum == 1 and wtype == 2:
            file_name = val.decode("utf-8", errors="replace")
        elif fnum == 2 and wtype == 2:
            pkg = val.decode("utf-8", errors="replace")
        elif fnum == 4 and wtype == 2:
            messages.extend(parse_message_descriptor(val, pkg))
        elif fnum == 6 and wtype == 2:
            services.append(parse_service_descriptor(val, pkg))
    return {
        "file": file_name,
        "package": pkg,
        "services": services,
        "messages": messages,
    }


def extract_bd_blobs(text: str) -> list[str]:
    blobs = []
    marker = '=Bd("'
    i = text.find(marker)
    while i != -1:
        start = i + len(marker)
        end = text.find('"', start)
        if end != -1:
            blobs.append(text[start:end])
        i = text.find(marker, end if end != -1 else start)
    return blobs


def main() -> int:
    repo_root = Path(__file__).resolve().parents[2]
    main_js = Path(sys.argv[1]) if len(sys.argv) > 1 else repo_root / "web" / "main.js"
    out_dir = Path(sys.argv[2]) if len(sys.argv) > 2 else repo_root / "hybrid" / "docs"

    if not main_js.is_file():
        print(f"error: main.js not found: {main_js}", file=sys.stderr)
        return 1

    text = main_js.read_text(encoding="utf-8", errors="ignore")
    blobs = extract_bd_blobs(text)

    files = []
    services = []
    messages = {}
    decode_errors = 0

    for b64 in blobs:
        padded = b64 + "=" * ((4 - len(b64) % 4) % 4)
        try:
            raw = base64.b64decode(padded)
            fd = parse_file_descriptor(raw)
        except Exception as exc:
            decode_errors += 1
            print(f"warn: failed to decode descriptor: {exc}", file=sys.stderr)
            continue
        files.append(fd["file"])
        for svc in fd["services"]:
            services.append(svc)
        for msg in fd["messages"]:
            messages[msg["name"]] = msg["fields"]

    total_methods = sum(len(s["methods"]) for s in services)
    kind_counts = {"unary": 0, "server_streaming": 0, "client_streaming": 0, "bidi_streaming": 0}
    for s in services:
        for m in s["methods"]:
            kind_counts[m["kind"]] = kind_counts.get(m["kind"], 0) + 1

    out_dir.mkdir(parents=True, exist_ok=True)
    inventory = {
        "source": os.path.relpath(main_js, repo_root),
        "descriptorCount": len(files),
        "decodeErrors": decode_errors,
        "serviceCount": len(services),
        "methodCount": total_methods,
        "methodKinds": kind_counts,
        "messageCount": len(messages),
        "services": services,
    }
    json_path = out_dir / "rpc-inventory.json"
    json_path.write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")

    # Emit compact human-readable summary markdown
    lines = [
        "# Upstream ConnectRPC Surface (Decoded from `web/main.js`)",
        "",
        f"- File descriptors decoded: **{len(files)}** (errors: {decode_errors})",
        f"- Services: **{len(services)}**",
        f"- Methods: **{total_methods}** "
        f"(unary: {kind_counts['unary']}, server_streaming: {kind_counts['server_streaming']}, "
        f"client_streaming: {kind_counts['client_streaming']}, bidi_streaming: {kind_counts['bidi_streaming']})",
        f"- Messages: **{len(messages)}**",
        "",
    ]
    for svc in sorted(services, key=lambda x: x["fullName"]):
        lines.append(f"## `{svc['fullName']}` ({len(svc['methods'])} methods)")
        lines.append("")
        lines.append("| Method | Kind | Request | Response |")
        lines.append("|---|---|---|---|")
        for m in svc["methods"]:
            lines.append(f"| `{m['name']}` | `{m['kind']}` | `{m['inputType']}` | `{m['outputType']}` |")
        lines.append("")
    md_path = out_dir / "RPC_SURFACE.md"
    md_path.write_text("\n".join(lines), encoding="utf-8")

    # Dump key chat/sidebar message schemas for the hybrid vertical slice
    keywords = (
        "Cascade", "Trajectory", "Project", "Workspace", "Model",
        "StreamAgentState", "AgentState", "ChatMessage", "Step",
    )
    print(f"Decoded {len(files)} descriptors ({decode_errors} errors)")
    print(f"Services ({len(services)}):")
    for svc in sorted(services, key=lambda x: x["fullName"]):
        print(f"  {svc['fullName']}: {len(svc['methods'])} methods")
    print(f"Total methods: {total_methods} {kind_counts}")
    print(f"Total messages: {len(messages)}")
    print(f"Wrote {json_path} and {md_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
