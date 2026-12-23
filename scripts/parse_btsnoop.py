#!/usr/bin/env python3
"""Zero-dependency RFC 1761 btsnoop_hci.log parser for AirPods Connect Phase 2 calibration.

Extracts:
  - L2CAP BR/EDR signaling for PSM 0x1001 (AACP) and PSM 0x001F (ATT), noting Host vs Remote initiator
  - AACP frames on PSM 0x1001 (with ERTM offset handling)
  - ATT PDUs on BR/EDR PSM 0x001F
  - Apple Continuity (0x004C / type 0x07) BLE advertising reports (legacy 0x02 & extended 0x0D)

Supports --sanitize to redact Bluetooth MAC addresses (last 3 octets), serial numbers,
custom AirPods names (0x001A / 0x001D), and Magic Cloud Keys (0x0031 IRK/ENC bytes).
"""

from __future__ import annotations

import argparse
import datetime
import json
import pathlib
import re
import struct
import sys
from typing import Any

BTSNOOP_MAGIC = b"btsnoop\x00"
BTSNOOP_EPOCH_DELTA_US = 0x00DCDDB30F2F8000

PSM_AACP = 0x1001
PSM_ATT = 0x001F

AACP_OPCODES = {
    0x0001: "Handshake",
    0x0004: "BatteryReport",
    0x0006: "EarDetection",
    0x0009: "Control",
    0x000D: "AudioSourceReq",
    0x000E: "AudioSourceResp",
    0x000F: "EnableNotifications",
    0x001A: "Rename",
    0x001D: "DeviceInfo",
    0x002D: "ConnectedDevicesReq",
    0x002E: "ConnectedDevicesResp",
    0x0030: "MagicKeysReq",
    0x0031: "MagicKeysResp",
    0x0033: "AudioRouting33",
    0x0034: "AudioRouting34",
    0x004B: "ConversationalSpeech",
    0x004D: "SetFeatureFlags",
    0x0053: "HearingAidOrEq",
}

CONTROL_CMDS = {
    0x01: "MIC_MODE",
    0x04: "AUDIO_ROUTING_04",
    0x06: "OWNS_CONNECTION",
    0x0A: "EAR_DETECTION",
    0x0D: "LISTENING_MODE",
    0x14: "AUDIO_ROUTING_14",
    0x16: "CLICK_HOLD_MODE",
    0x17: "PRESS_SPEED",
    0x18: "HOLD_DURATION",
    0x1A: "CYCLE_MASK",
    0x1B: "ONE_BUD_ANC",
    0x1F: "CHIME_VOLUME",
    0x20: "CONNECT_AUTO",
    0x23: "VOLUME_SWIPE_SPEED",
    0x24: "CALL_CONTROLS",
    0x25: "VOLUME_SWIPE",
    0x26: "ADAPTIVE_VOLUME",
    0x28: "CONVERSATION_DETECT",
    0x2E: "AUTO_ANC_STRENGTH",
    0x31: "CASE_SOUNDS",
    0x34: "ALLOW_OFF_OPTION",
    0x35: "SLEEP_DETECTION",
}

ATT_OPCODES = {
    0x01: "ERROR_RSP",
    0x02: "EXCHANGE_MTU_REQ",
    0x03: "EXCHANGE_MTU_RSP",
    0x04: "FIND_INFORMATION_REQ",
    0x05: "FIND_INFORMATION_RSP",
    0x06: "FIND_BY_TYPE_VALUE_REQ",
    0x07: "FIND_BY_TYPE_VALUE_RSP",
    0x08: "READ_BY_TYPE_REQ",
    0x09: "READ_BY_TYPE_RSP",
    0x0A: "READ_REQ",
    0x0B: "READ_RSP",
    0x0C: "READ_BLOB_REQ",
    0x0D: "READ_BLOB_RSP",
    0x0E: "READ_MULTIPLE_REQ",
    0x0F: "READ_MULTIPLE_RSP",
    0x10: "READ_BY_GROUP_TYPE_REQ",
    0x11: "READ_BY_GROUP_TYPE_RSP",
    0x12: "WRITE_REQ",
    0x13: "WRITE_RSP",
    0x16: "PREPARE_WRITE_REQ",
    0x17: "PREPARE_WRITE_RSP",
    0x18: "EXECUTE_WRITE_REQ",
    0x19: "EXECUTE_WRITE_RSP",
    0x1B: "HANDLE_VALUE_NTF",
    0x1D: "HANDLE_VALUE_IND",
    0x1E: "HANDLE_VALUE_CFM",
    0x52: "WRITE_CMD",
}

ATT_HANDLE_OPCODES = {0x04, 0x06, 0x08, 0x0A, 0x0C, 0x10, 0x12, 0x16, 0x1B, 0x1D, 0x52}

MAC_RE = re.compile(r"\b([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}\b")
MODEL_RE = re.compile(r"^A\d{4}$")
FIRMWARE_RE = re.compile(r"^[0-9][A-Z][0-9A-Z]{2,5}$")


def ts_to_iso(timestamp_us: int) -> str:
    unix_us = timestamp_us - BTSNOOP_EPOCH_DELTA_US
    if unix_us < 0:
        return f"{timestamp_us}us"
    sec, rem_us = divmod(unix_us, 1_000_000)
    try:
        dt = datetime.datetime.fromtimestamp(sec, tz=datetime.timezone.utc)
        return f"{dt.strftime('%H:%M:%S')}.{rem_us:06d}"
    except (OverflowError, OSError, ValueError):
        return f"{timestamp_us}us"


def fmt_hex(data: bytes, masked_indices: set[int] | None = None) -> str:
    if not masked_indices:
        return " ".join(f"{b:02X}" for b in data)
    return " ".join("**" if i in masked_indices else f"{b:02X}" for i, b in enumerate(data))


def redact_mac_str(text: str) -> str:
    return MAC_RE.sub(lambda m: f"{m.group(1)}:**:**:**", text)


def fmt_mac(raw6: bytes, sanitize: bool, reverse: bool = False) -> str:
    b = raw6[::-1] if reverse else raw6
    if sanitize:
        return f"{b[0]:02X}:{b[1]:02X}:{b[2]:02X}:**:**:**"
    return ":".join(f"{x:02X}" for x in b)


def find_aacp_start(payload: bytes, ertm: bool) -> int | None:
    headers = (b"\x04\x00\x04\x00", b"\x00\x00\x04\x00")
    for off in (0, 2, 4):
        if len(payload) >= off + 6 and payload[off : off + 4] in headers:
            return off
    if ertm and len(payload) >= 8:
        return 2
    return None


def _parse_magic_key_tlvs(aacp: bytes, start: int) -> list[tuple[int, int, int]] | None:
    """Returns list of (type, val_start, val_len) if framing matches cleanly."""
    i = start
    entries: list[tuple[int, int, int]] = []
    while i + 4 <= len(aacp):
        t, length = struct.unpack_from("<HH", aacp, i)
        if length <= 0 or i + 4 + length > len(aacp):
            return None
        entries.append((t, i + 4, length))
        i += 4 + length
    if not entries:
        return None
    if i != len(aacp):
        return None
    return entries


def decode_aacp(payload: bytes, ertm: bool, sanitize: bool) -> tuple[str, str, str]:
    """Returns (opcode_label, decoded_summary, hex_str)."""
    start = find_aacp_start(payload, ertm)
    if start is None or start + 6 > len(payload):
        return ("RAW", "unframed_or_control", fmt_hex(payload))

    # Strip 2B FCS at end if ERTM frame started at offset 2 and length leaves 2B FCS
    aacp = payload[start:]
    if start == 2 and ertm and len(aacp) >= 8:
        # Leave intact unless opcode parsing needs it; display full trimmed body for calibration
        pass

    opcode = struct.unpack_from("<H", aacp, 4)[0]
    op_name = AACP_OPCODES.get(opcode, f"0x{opcode:04X}")
    masked: set[int] = set()
    summary = ""

    if opcode == 0x0001 and len(aacp) >= 7:
        summary = f"version={aacp[6]}"
    elif opcode == 0x0004 and len(aacp) >= 7:
        count = aacp[6]
        parts = []
        off = 7
        for _ in range(count):
            if off + 5 > len(aacp):
                break
            comp, _, lvl, status, _ = aacp[off : off + 5]
            cname = {0x02: "R", 0x04: "L", 0x08: "Case"}.get(comp, f"0x{comp:02X}")
            chg = " chg" if status == 0x01 else ""
            parts.append(f"{cname}={lvl}%{chg}")
            off += 5
        summary = ", ".join(parts) if parts else f"count={count}"
    elif opcode == 0x0006 and len(aacp) >= 8:
        emap = {0: "IN_EAR", 1: "OUT", 2: "IN_CASE", 3: "OFF"}
        summary = f"primary={emap.get(aacp[6], aacp[6])}, secondary={emap.get(aacp[7], aacp[7])}"
    elif opcode == 0x0009 and len(aacp) >= 9:
        cmd = aacp[6]
        cname = CONTROL_CMDS.get(cmd, f"0x{cmd:02X}")
        summary = f"cmd={cname}(0x{cmd:02X}) d1=0x{aacp[7]:02X} d2=0x{aacp[8]:02X}"
    elif opcode == 0x000E and len(aacp) >= 13:
        # 0x000E transmits the 6-byte host MAC in reversed byte order; redact last 3 octets (indices 6,7,8 on wire)
        mac = fmt_mac(aacp[6:12], sanitize, reverse=True)
        if sanitize:
            masked.update((6, 7, 8))
        summary = f"activeMac={mac} sourceType=0x{aacp[12]:02X}"
    elif opcode == 0x000F and len(aacp) >= 10:
        summary = f"mask={fmt_hex(aacp[6:10])}"
    elif opcode == 0x001A and len(aacp) >= 9:
        name_len = struct.unpack_from("<H", aacp, 7)[0]
        raw_name = aacp[9 : 9 + name_len]
        if sanitize:
            masked.update(range(9, min(len(aacp), 9 + name_len)))
            summary = f"len={name_len} name=<REDACTED_NAME>"
        else:
            summary = f"len={name_len} name={raw_name.decode('utf-8', errors='replace')!r}"
    elif opcode == 0x001D and len(aacp) >= 6:
        body = aacp[6:]
        toks_out: list[str] = []
        pos = 0
        while pos < len(body):
            end = body.find(b"\x00", pos)
            if end == -1:
                end = len(body)
            tok_bytes = body[pos:end]
            if tok_bytes:
                tok = tok_bytes.decode("latin-1")
                is_printable = all(0x20 <= b <= 0x7E for b in tok_bytes)
                keep = is_printable and (
                    bool(MODEL_RE.match(tok))
                    or bool(FIRMWARE_RE.match(tok))
                    or tok.lower() == "apple inc."
                )
                if sanitize and not keep:
                    masked.update(range(6 + pos, 6 + end))
                    toks_out.append("<REDACTED>")
                elif is_printable:
                    toks_out.append(tok)
            pos = end + 1
        summary = f"tokens={toks_out}"
    elif opcode == 0x002E and len(aacp) >= 7:
        count_off = None
        if len(aacp) >= 9 and aacp[8] <= 8 and len(aacp) == 9 + aacp[8] * 8:
            count_off = 8
        elif len(aacp) >= 8 and aacp[7] <= 8 and len(aacp) == 8 + aacp[7] * 8:
            count_off = 7
        elif aacp[6] <= 8 and len(aacp) == 7 + aacp[6] * 8:
            count_off = 6
        if count_off is not None:
            cnt = aacp[count_off]
            devs = []
            off = count_off + 1
            for _ in range(cnt):
                mac = fmt_mac(aacp[off : off + 6], sanitize)
                if sanitize:
                    masked.update((off + 3, off + 4, off + 5))
                devs.append(f"{mac}(s0=0x{aacp[off+6]:02X},s1=0x{aacp[off+7]:02X})")
                off += 8
            summary = f"count={cnt} [{', '.join(devs)}]"
        else:
            summary = f"len={len(aacp)}"
    elif opcode == 0x0031 and len(aacp) >= 6:
        entries = _parse_magic_key_tlvs(aacp, 7) or _parse_magic_key_tlvs(aacp, 6)
        if entries:
            parts = []
            for t, vstart, vlen in entries:
                kname = {0x0001: "IRK", 0x0004: "ENC"}.get(t, f"0x{t:04X}")
                if sanitize:
                    masked.update(range(vstart, vstart + vlen))
                    parts.append(f"{kname}=<REDACTED_{vlen}B>")
                else:
                    parts.append(f"{kname}={fmt_hex(aacp[vstart:vstart+vlen])}")
            summary = ", ".join(parts)
        else:
            if sanitize:
                masked.update(range(6, len(aacp)))
                summary = "<REDACTED_MAGIC_KEYS>"
            else:
                summary = f"unparsed_len={len(aacp)-6}"
    elif opcode in (0x0033, 0x0034) and len(aacp) >= 7:
        summary = f"flag=0x{aacp[6]:02X}"
    elif opcode == 0x004B and len(aacp) >= 10:
        state_b = aacp[9]
        speaking = 0x01 <= state_b <= 0x04
        summary = f"state=0x{state_b:02X} speaking={speaking}"
    elif opcode == 0x004D and len(aacp) >= 7:
        summary = f"flags={fmt_hex(aacp[6:])}"
    else:
        summary = f"len={len(aacp)}"

    if sanitize:
        summary = redact_mac_str(summary)

    # Shift masked indices if ERTM header bytes were skipped
    hex_str = fmt_hex(aacp, masked)
    if start > 0:
        prefix = fmt_hex(payload[:start])
        hex_str = f"[{prefix}] {hex_str}"
    return (f"0x{opcode:04X}({op_name})", summary, hex_str)


def decode_att(payload: bytes) -> tuple[str, str, str]:
    if not payload:
        return ("EMPTY", "", "")
    op = payload[0]
    name = ATT_OPCODES.get(op, f"0x{op:02X}")
    if op in ATT_HANDLE_OPCODES and len(payload) >= 3:
        handle = struct.unpack_from("<H", payload, 1)[0]
        return (f"0x{op:02X}({name})", f"handle=0x{handle:04X} len={len(payload)}", fmt_hex(payload))
    if op == 0x01 and len(payload) >= 5:
        req_op = payload[1]
        handle = struct.unpack_from("<H", payload, 2)[0]
        err = payload[4]
        return (f"0x{op:02X}({name})", f"reqOp=0x{req_op:02X} handle=0x{handle:04X} err=0x{err:02X}", fmt_hex(payload))
    return (f"0x{op:02X}({name})", f"len={len(payload)}", fmt_hex(payload))


def extract_apple_continuity_07(ad_data: bytes) -> list[dict[str, Any]]:
    hits: list[dict[str, Any]] = []
    i = 0
    while i < len(ad_data):
        ad_len = ad_data[i]
        if ad_len == 0 or i + 1 + ad_len > len(ad_data):
            break
        ad_type = ad_data[i + 1]
        body = ad_data[i + 2 : i + 1 + ad_len]
        if ad_type == 0xFF and len(body) >= 4:
            company = struct.unpack_from("<H", body, 0)[0]
            if company == 0x004C:
                j = 2
                while j + 2 <= len(body):
                    c_type = body[j]
                    c_len = body[j + 1]
                    c_val = body[j + 2 : j + 2 + c_len]
                    if len(c_val) < c_len:
                        break
                    if c_type == 0x07 and len(c_val) >= 7:
                        model_id = (c_val[1] << 8) | c_val[2] if c_val[0] == 0x01 else None
                        hits.append({
                            "model_id": f"0x{model_id:04X}" if model_id is not None else "unknown",
                            "status": f"0x{c_val[3]:02X}",
                            "pods": f"0x{c_val[4]:02X}",
                            "case": f"0x{c_val[5]:02X}",
                            "lid": f"0x{c_val[6]:02X}",
                            "has_enc_tail": len(c_val) >= 25,
                            "raw_len": len(c_val),
                        })
                    j += 2 + c_len
        i += 1 + ad_len
    return hits


def parse_le_meta(payload: bytes, sanitize: bool) -> list[dict[str, Any]]:
    # payload is HCI Event body: [event_code, param_len, subevent, ...]
    if len(payload) < 4 or payload[0] != 0x3E:
        return []
    subevent = payload[2]
    num_reports = payload[3]
    out: list[dict[str, Any]] = []
    pos = 4

    if subevent == 0x02:  # LE Advertising Report
        for _ in range(num_reports):
            if pos + 9 > len(payload):
                break
            addr_raw = payload[pos + 2 : pos + 8]
            data_len = payload[pos + 8]
            pos += 9
            if pos + data_len + 1 > len(payload):
                break
            ad_data = payload[pos : pos + data_len]
            rssi = struct.unpack_from("<b", payload, pos + data_len)[0]
            pos += data_len + 1
            for hit in extract_apple_continuity_07(ad_data):
                out.append({
                    "kind": "LE_ADV",
                    "addr": fmt_mac(addr_raw, sanitize, reverse=True),
                    "rssi": rssi,
                    **hit,
                })
    elif subevent == 0x0D:  # LE Extended Advertising Report
        for _ in range(num_reports):
            if pos + 24 > len(payload):
                break
            addr_raw = payload[pos + 3 : pos + 9]
            rssi = struct.unpack_from("<b", payload, pos + 13)[0]
            data_len = payload[pos + 23]
            pos += 24
            if pos + data_len > len(payload):
                break
            ad_data = payload[pos : pos + data_len]
            pos += data_len
            for hit in extract_apple_continuity_07(ad_data):
                out.append({
                    "kind": "LE_EXT_ADV",
                    "addr": fmt_mac(addr_raw, sanitize, reverse=True),
                    "rssi": rssi,
                    **hit,
                })
    return out


def parse_btsnoop(path: pathlib.Path, sanitize: bool, max_ble: int) -> dict[str, Any]:
    data = path.read_bytes()
    if len(data) < 16 or data[:8] != BTSNOOP_MAGIC:
        raise ValueError(f"Not a valid btsnoop file (bad magic): {path}")

    version, datalink = struct.unpack_from(">II", data, 8)
    if datalink not in (1001, 1002):
        raise ValueError(f"Unsupported btsnoop datalink type {datalink} (expected 1001 or 1002)")

    pos = 16
    total_records = 0
    reassembly: dict[tuple[int, str], dict[str, Any]] = {}
    pending_conn: dict[tuple[int, int], dict[str, Any]] = {}
    cid_map: dict[tuple[int, str, int], dict[str, Any]] = {}
    signaling_events: list[dict[str, Any]] = []
    aacp_events: list[dict[str, Any]] = []
    att_events: list[dict[str, Any]] = []
    ble_events: list[dict[str, Any]] = []
    ble_total = 0

    while pos + 24 <= len(data):
        orig_len, incl_len, flags, _drops, ts_us = struct.unpack_from(">IIIIQ", data, pos)
        pos += 24
        if pos + incl_len > len(data):
            break
        rec = data[pos : pos + incl_len]
        pos += incl_len
        total_records += 1

        is_rx = bool(flags & 0x01)
        is_cmd_evt = bool(flags & 0x02)
        direction = "RX" if is_rx else "TX"
        ts_str = ts_to_iso(ts_us)

        if datalink == 1002:
            if not rec:
                continue
            pkt_type = rec[0]
            body = rec[1:]
        else:  # 1001 unencapsulated HCI
            pkt_type = (0x04 if is_rx else 0x01) if is_cmd_evt else 0x02
            body = rec

        if pkt_type == 0x04:  # HCI Event
            for hit in parse_le_meta(body, sanitize):
                ble_total += 1
                if max_ble == 0 or len(ble_events) < max_ble:
                    ble_events.append({"ts": ts_str, **hit})
            continue

        if pkt_type != 0x02 or len(body) < 4:  # HCI ACL only
            continue

        handle_flags, acl_len = struct.unpack_from("<HH", body, 0)
        conn_handle = handle_flags & 0x0FFF
        pb_flag = (handle_flags >> 12) & 0x03
        acl_payload = body[4 : 4 + acl_len]
        if not acl_payload:
            continue

        key = (conn_handle, direction)
        pdu: tuple[int, bytes] | None = None

        if pb_flag in (0x00, 0x02):
            if len(acl_payload) >= 4:
                l2_len, cid = struct.unpack_from("<HH", acl_payload, 0)
                buf = bytearray(acl_payload[4:])
                if len(buf) >= l2_len:
                    pdu = (cid, bytes(buf[:l2_len]))
                    reassembly.pop(key, None)
                else:
                    reassembly[key] = {"cid": cid, "len": l2_len, "buf": buf, "hdr": bytearray()}
            else:
                reassembly[key] = {"cid": None, "len": None, "buf": bytearray(), "hdr": bytearray(acl_payload)}
        elif pb_flag == 0x01:
            cur = reassembly.get(key)
            if cur is None:
                continue
            if cur["cid"] is None:
                cur["hdr"].extend(acl_payload)
                if len(cur["hdr"]) >= 4:
                    l2_len, cid = struct.unpack_from("<HH", cur["hdr"], 0)
                    cur["cid"] = cid
                    cur["len"] = l2_len
                    cur["buf"].extend(cur["hdr"][4:])
                    cur["hdr"].clear()
            else:
                cur["buf"].extend(acl_payload)
            if cur["cid"] is not None and len(cur["buf"]) >= cur["len"]:
                pdu = (cur["cid"], bytes(cur["buf"][: cur["len"]]))
                reassembly.pop(key, None)

        if pdu is None:
            continue

        cid, l2_payload = pdu

        if cid == 0x0001:  # BR/EDR L2CAP Signaling
            spos = 0
            while spos + 4 <= len(l2_payload):
                code, ident, slen = struct.unpack_from("<BBH", l2_payload, spos)
                spos += 4
                sdata = l2_payload[spos : spos + slen]
                spos += slen
                if len(sdata) < slen:
                    break

                if code == 0x02 and len(sdata) >= 4:  # CONN_REQ
                    psm, scid = struct.unpack_from("<HH", sdata, 0)
                    initiator = "Host" if direction == "TX" else "Remote"
                    pending_conn[(conn_handle, ident)] = {
                        "psm": psm,
                        "scid": scid,
                        "req_dir": direction,
                        "initiator": initiator,
                        "ertm": False,
                    }
                    if psm in (PSM_AACP, PSM_ATT):
                        signaling_events.append({
                            "ts": ts_str, "handle": f"0x{conn_handle:03X}", "dir": direction,
                            "event": "CONN_REQ", "psm": f"0x{psm:04X}",
                            "initiator": initiator, "scid": f"0x{scid:04X}",
                        })
                elif code == 0x03 and len(sdata) >= 8:  # CONN_RSP
                    dcid, scid, result, status = struct.unpack_from("<HHHH", sdata, 0)
                    pend = pending_conn.get((conn_handle, ident))
                    if pend is not None:
                        psm = pend["psm"]
                        if result == 0x0000:
                            info = {**pend, "dcid": dcid, "rsp_dir": direction}
                            cid_map[(conn_handle, pend["req_dir"], dcid)] = info
                            cid_map[(conn_handle, direction, scid)] = info
                            pending_conn.pop((conn_handle, ident), None)
                        elif result != 0x0001:  # non-pending failure
                            pending_conn.pop((conn_handle, ident), None)
                        if psm in (PSM_AACP, PSM_ATT):
                            signaling_events.append({
                                "ts": ts_str, "handle": f"0x{conn_handle:03X}", "dir": direction,
                                "event": "CONN_RSP", "psm": f"0x{psm:04X}",
                                "initiator": pend["initiator"], "scid": f"0x{scid:04X}",
                                "dcid": f"0x{dcid:04X}", "result": f"0x{result:04X}",
                                "status": f"0x{status:04X}",
                            })
                elif code == 0x04 and len(sdata) >= 4:  # CONF_REQ
                    dcid, _cflags = struct.unpack_from("<HH", sdata, 0)
                    opos = 4
                    is_ertm = False
                    while opos + 2 <= len(sdata):
                        otype, olen = struct.unpack_from("<BB", sdata, opos)
                        opos += 2
                        odata = sdata[opos : opos + olen]
                        opos += olen
                        if (otype & 0x7F) == 0x04 and len(odata) >= 1 and odata[0] == 0x03:
                            is_ertm = True
                    if is_ertm:
                        for (h, d, mapped_cid), info in cid_map.items():
                            if h == conn_handle and (info["scid"] == dcid or info["dcid"] == dcid):
                                info["ertm"] = True
                elif code in (0x06, 0x07) and len(sdata) >= 4:  # DISCONN_REQ/RSP
                    dcid, scid = struct.unpack_from("<HH", sdata, 0)
                    ev_name = "DISCONN_REQ" if code == 0x06 else "DISCONN_RSP"
                    removed_psms = set()
                    for k in list(cid_map.keys()):
                        h, _, mapped_cid = k
                        info = cid_map[k]
                        if h == conn_handle and (info["dcid"] == dcid and info["scid"] == scid):
                            if info["psm"] in (PSM_AACP, PSM_ATT):
                                removed_psms.add((info["psm"], info["initiator"]))
                            if code == 0x07:
                                cid_map.pop(k, None)
                    for psm, initiator in removed_psms:
                        signaling_events.append({
                            "ts": ts_str, "handle": f"0x{conn_handle:03X}", "dir": direction,
                            "event": ev_name, "psm": f"0x{psm:04X}",
                            "initiator": initiator, "scid": f"0x{scid:04X}", "dcid": f"0x{dcid:04X}",
                        })
                elif code == 0x14 and len(sdata) >= 4:  # LE/Enhanced Credit-Based CONN_REQ
                    spsm, _mtu, _mps, _credits = struct.unpack_from("<HHHH", sdata, 0) if len(sdata) >= 8 else (struct.unpack_from("<H", sdata, 0)[0], 0, 0, 0)
                    scid = struct.unpack_from("<H", sdata, 8)[0] if len(sdata) >= 10 else 0
                    initiator = "Host" if direction == "TX" else "Remote"
                    pending_conn[(conn_handle, ident)] = {
                        "psm": spsm,
                        "scid": scid,
                        "req_dir": direction,
                        "initiator": initiator,
                        "ertm": False,
                    }
                    if spsm in (PSM_AACP, PSM_ATT):
                        signaling_events.append({
                            "ts": ts_str, "handle": f"0x{conn_handle:03X}", "dir": direction,
                            "event": "CREDIT_CONN_REQ", "psm": f"0x{spsm:04X}",
                            "initiator": initiator, "scid": f"0x{scid:04X}",
                        })
                elif code == 0x15 and len(sdata) >= 10:  # Credit-Based CONN_RSP
                    _mtu, _mps, _credits, result, dcid = struct.unpack_from("<HHHHH", sdata, 0)
                    pend = pending_conn.pop((conn_handle, ident), None)
                    if pend is not None:
                        psm = pend["psm"]
                        if result == 0x0000:
                            info = {**pend, "dcid": dcid, "rsp_dir": direction}
                            cid_map[(conn_handle, pend["req_dir"], dcid)] = info
                            cid_map[(conn_handle, direction, pend["scid"])] = info
                        if psm in (PSM_AACP, PSM_ATT):
                            signaling_events.append({
                                "ts": ts_str, "handle": f"0x{conn_handle:03X}", "dir": direction,
                                "event": "CREDIT_CONN_RSP", "psm": f"0x{psm:04X}",
                                "initiator": pend["initiator"], "dcid": f"0x{dcid:04X}",
                                "result": f"0x{result:04X}",
                            })
            continue

        info = cid_map.get((conn_handle, direction, cid))
        if info is None:
            continue

        if info["psm"] == PSM_AACP:
            op_label, summary, hex_str = decode_aacp(l2_payload, info["ertm"], sanitize)
            aacp_events.append({
                "ts": ts_str, "dir": direction, "initiator": info["initiator"],
                "ertm": info["ertm"], "opcode": op_label, "summary": summary, "hex": hex_str,
            })
        elif info["psm"] == PSM_ATT:
            op_label, summary, hex_str = decode_att(l2_payload)
            att_events.append({
                "ts": ts_str, "dir": direction, "initiator": info["initiator"],
                "opcode": op_label, "summary": summary, "hex": hex_str,
            })

    return {
        "file": str(path),
        "version": version,
        "datalink": datalink,
        "sanitized": sanitize,
        "total_records": total_records,
        "signaling": signaling_events,
        "aacp": aacp_events,
        "att": att_events,
        "ble_total": ble_total,
        "ble_continuity_07": ble_events,
    }


def print_report(report: dict[str, Any]) -> None:
    print(f"=== btsnoop Parse Report ({'SANITIZED' if report['sanitized'] else 'RAW'}) ===")
    print(f"File: {report['file']} (v{report['version']}, datalink={report['datalink']}, records={report['total_records']})")

    print(f"\n--- L2CAP Signaling (PSM 0x1001 / 0x001F): {len(report['signaling'])} ---")
    for ev in report["signaling"]:
        extra = f" result={ev['result']}" if "result" in ev else ""
        print(f"  [{ev['ts']}] {ev['dir']} h={ev['handle']} {ev['event']} psm={ev['psm']} initiator={ev['initiator']} scid={ev.get('scid','-')} dcid={ev.get('dcid','-')}{extra}")

    print(f"\n--- AACP (PSM 0x1001): {len(report['aacp'])} ---")
    for ev in report["aacp"]:
        ertm_tag = " [ERTM]" if ev["ertm"] else ""
        print(f"  [{ev['ts']}] {ev['dir']} init={ev['initiator']}{ertm_tag} {ev['opcode']} {ev['summary']} | {ev['hex']}")

    print(f"\n--- BR/EDR ATT (PSM 0x001F): {len(report['att'])} ---")
    for ev in report["att"]:
        print(f"  [{ev['ts']}] {ev['dir']} init={ev['initiator']} {ev['opcode']} {ev['summary']} | {ev['hex']}")

    shown_ble = len(report["ble_continuity_07"])
    print(f"\n--- Apple BLE Continuity 0x004C/0x07: {shown_ble}/{report['ble_total']} ---")
    for ev in report["ble_continuity_07"]:
        print(
            f"  [{ev['ts']}] {ev['kind']} addr={ev['addr']} rssi={ev['rssi']} "
            f"model={ev['model_id']} status={ev['status']} pods={ev['pods']} case={ev['case']} "
            f"lid={ev['lid']} enc={ev['has_enc_tail']} len={ev['raw_len']}"
        )

    print("\n--- Summary ---")
    print(
        f"Signaling={len(report['signaling'])}, AACP={len(report['aacp'])}, "
        f"ATT={len(report['att'])}, BLE_0x07={report['ble_total']} (shown {shown_ble})"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Parse btsnoop_hci.log for AirPods AACP/ATT/BLE Continuity packets.")
    parser.add_argument("capture", type=pathlib.Path, help="Path to btsnoop_hci.log")
    parser.add_argument("--sanitize", action="store_true", help="Redact MACs, serials, custom names, and IRK/ENC key bytes")
    parser.add_argument("--max-ble", type=int, default=50, help="Max BLE 0x07 reports to print/emit (0 = unlimited)")
    parser.add_argument("--json", type=pathlib.Path, default=None, help="Optional JSON output path")
    args = parser.parse_args()

    if not args.capture.is_file():
        print(f"ERROR: Capture file not found: {args.capture}", file=sys.stderr)
        return 1

    report = parse_btsnoop(args.capture, sanitize=args.sanitize, max_ble=max(0, args.max_ble))
    print_report(report)
    if args.json is not None:
        args.json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(f"Wrote JSON: {args.json}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
