#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# dependencies = ["bumble==0.0.235"]
# ///
"""Virtual Bluetooth air for an emulator's own Bluetooth stack: no dongle, no radio.

    uv run scripts/soft-air/soft-air.py [--port 8877] [--snoop FILE.btsnoop]

A Bumble software controller (EMU) serves the emulator's HAL (scripts/soft-air/java/HciHal.java, H4 over TCP) on
--port. A second controller on the same virtual link carries a Bumble host, the NEIGHBOUR (C0:FF:EE:00:00:01): a
classic RFCOMM server on channel 5 that acks 256 KiB with one byte (an OPP or Unified Remote stand-in) and a
connectable LE advertiser. good-neighbour.sh dials it from the emulator to ask whether an app that is not Knit can
still use Bluetooth (GitHub #70).

The stack above the HAL is the shipped AOSP one, so platform bugs that live in the host stack (Android 10's leaked
LE listener slots) reproduce as on a phone; controller and vendor firmware bugs do not. Bumble's controller needs a
few answers before Android 10's stack will run on it, each kept below with the symptom it cures.
"""

from __future__ import annotations

import argparse
import asyncio
import logging
import signal

log = logging.getLogger("soft-air")

EMU_ADDRESS = "E0:00:00:00:00:29"
NEIGHBOUR_ADDRESS = "C0:FF:EE:00:00:01"
RFCOMM_CHANNEL = 5
ACK_AFTER = 256 * 1024

EVT, EV_CONNECTION_COMPLETE, EV_COMMAND_COMPLETE, EV_COMMAND_STATUS = 0x04, 0x03, 0x0E, 0x0F
EV_READ_REMOTE_VERSION_COMPLETE, EV_READ_CLOCK_OFFSET_COMPLETE = 0x0C, 0x1C
UNKNOWN_HCI_COMMAND, PAGE_TIMEOUT = 0x01, 0x04
OP_CREATE_CONNECTION = 0x0405
OP_READ_REMOTE_VERSION, OP_READ_CLOCK_OFFSET = 0x041D, 0x041F
OP_WRITE_LINK_POLICY, OP_WRITE_LSTO = 0x080D, 0x0C37
OP_READ_ENCRYPTION_KEY_SIZE = 0x1408

# Bumble answers these Unknown HCI Command (or, for vendor commands, not at all), and Android 10 does not go on
# without a success: the return parameters after the status. 0xFD53 is the vendor capabilities read: 16
# advertising sets, as the emulator's own controller would claim, so the stack takes the multi-advertising path a
# phone takes.
SHIM: dict[int, bytes] = {
    0x0C18: b"",  # Write Page Timeout
    0x080F: b"",  # Write Default Link Policy Settings
    0x0C26: b"",  # Write Voice Setting
    0x0C3A: b"",  # Write Current IAC LAP
    0x0C1E: b"",  # Write Inquiry Scan Activity
    0x0C7A: b"",  # Write Secure Connections Host Support
    0xFD53: bytes([16, 0, 0, 0, 0, 0, 0, 0, 0x60, 0, 0, 0, 0, 0]),
}

# Bumble's default feature mask says "BR/EDR not supported" and claims 4 pages; Android 10's controller.cc aborts on
# a maximum page above 2 (Check failed: index < MAX_FEATURES_CLASSIC_PAGE_COUNT).
MAX_FEATURE_PAGE = 2


def command_status(op: int, status: int = 0) -> bytes:
    return bytes([EVT, EV_COMMAND_STATUS, 4, status, 1, op & 0xFF, op >> 8])


def command_complete(op: int, ret: bytes) -> bytes:
    return bytes([EVT, EV_COMMAND_COMPLETE, 3 + len(ret), 1, op & 0xFF, op >> 8]) + ret


def event(code: int, params: bytes) -> bytes:
    return bytes([EVT, code, len(params)]) + params


def link_command(op: int, params: bytes) -> list[bytes]:
    """The answers to the per-link classic commands Android 10 sends after every ACL and Bumble has no handler for.
    Without Read Remote Version Information's completion the stack never reads the peer's features and never opens
    L2CAP, so a classic connect hangs. params start with the connection handle."""
    handle = params[:2]
    if op == OP_READ_REMOTE_VERSION:  # version 5.0, manufacturer 0x05F1 (Linux Foundation), subversion 0
        return [command_status(op), event(EV_READ_REMOTE_VERSION_COMPLETE, b"\0" + handle + bytes([9, 0xF1, 5, 0, 0]))]
    if op == OP_READ_CLOCK_OFFSET:
        return [command_status(op), event(EV_READ_CLOCK_OFFSET_COMPLETE, b"\0" + handle + bytes(2))]
    if op in (OP_WRITE_LINK_POLICY, OP_WRITE_LSTO):
        return [command_complete(op, b"\0" + handle)]
    if op == OP_READ_ENCRYPTION_KEY_SIZE:
        return [command_complete(op, b"\0" + handle + bytes([16]))]
    raise ValueError(f"not a link command: 0x{op:04x}")


LINK_COMMANDS = (OP_READ_REMOTE_VERSION, OP_READ_CLOCK_OFFSET, OP_WRITE_LINK_POLICY, OP_WRITE_LSTO,
                 OP_READ_ENCRYPTION_KEY_SIZE)


def page_timeout(address: bytes) -> bytes:
    """Connection Complete for a page nobody answered (address little-endian, as on the wire)."""
    return event(EV_CONNECTION_COMPLETE, bytes([PAGE_TIMEOUT, 0, 0]) + address + bytes([1, 0]))


def unknown(op: int) -> bytes:
    return command_complete(op, bytes([UNKNOWN_HCI_COMMAND]))


class HostPort:
    """Where the emulator's HAL connects, H4 both ways: the newest connection is the host, and only its own end cuts
    the host off. Bumble's tcp-server shares one sink among every connection and drops it when any of them ends, so a
    socket left over from an earlier start of the stack silenced the live one when it closed (CI, 2026-12-22)."""

    def __init__(self, new_parser):
        self.new_parser = new_parser  # () -> an object with feed_data(bytes), fresh for each connection
        self.host: asyncio.Transport | None = None

    def protocol(self) -> asyncio.Protocol:
        return HostConnection(self)

    def on_packet(self, packet: bytes) -> None:
        if self.host:
            self.host.write(packet)


class HostConnection(asyncio.Protocol):
    def __init__(self, port: HostPort):
        self.port = port
        self.parser = port.new_parser()
        self.transport: asyncio.Transport | None = None

    def connection_made(self, transport) -> None:
        self.transport = transport
        if self.port.host:
            log.info("EMU: a new host connection replaces the last")
            self.port.host.close()
        self.port.host = transport

    def data_received(self, data: bytes) -> None:
        if self.port.host is self.transport:
            self.parser.feed_data(data)

    def connection_lost(self, exc) -> None:
        if self.port.host is self.transport:
            log.info("EMU: the host connection ended")
            self.port.host = None


async def run(args, snoop_file) -> None:
    from bumble import hci, rfcomm
    from bumble.controller import Controller
    from bumble.core import AdvertisingData
    from bumble.device import Device
    from bumble.link import LocalLink
    from bumble.snoop import BtSnooper, Snooper
    from bumble.transport.common import PacketParser

    m = hci.LmpFeatureMask
    dual_mode = (m.LMP_3_SLOT_PACKETS | m.LMP_5_SLOT_PACKETS | m.ENCRYPTION | m.ROLE_SWITCH | m.SNIFF_MODE
                 | m.LE_SUPPORTED_CONTROLLER | m.SIMULTANEOUS_LE_AND_BR_EDR_TO_SAME_DEVICE_CAPABLE_CONTROLLER
                 | m.SECURE_SIMPLE_PAIRING_CONTROLLER_SUPPORT | m.EXTENDED_INQUIRY_RESPONSE
                 | m.NON_FLUSHABLE_PACKET_BOUNDARY_FLAG | m.EXTENDED_FEATURES
                 | m.SECURE_SIMPLE_PAIRING_HOST_SUPPORT | m.LE_SUPPORTED_HOST)

    def as_dual_mode(c):
        c.lmp_features = dual_mode
        c.lmp_features_max_page_number = MAX_FEATURE_PAGE
        # Android 10 aborts at start-up unless the controller lists Read Encryption Key Size (controller.cc(275)).
        c.supported_commands = set(c.supported_commands) | {OP_READ_ENCRYPTION_KEY_SIZE}
        return c

    snooper = BtSnooper(snoop_file) if snoop_file else None

    class HostSink:
        """Everything the controller says to the emulator, snooped on the way."""

        def __init__(self, sink):
            self.sink = sink

        def on_packet(self, packet: bytes) -> None:
            if snooper:
                snooper.snoop(packet, Snooper.Direction.CONTROLLER_TO_HOST)
            self.sink.on_packet(packet)

    class EmuController(Controller):
        def on_packet(self, packet: bytes) -> None:
            if snooper:
                snooper.snoop(packet, Snooper.Direction.HOST_TO_CONTROLLER)
            super().on_packet(packet)

        def say(self, *packets: bytes, delay: float = 0.0) -> None:
            for p in packets:
                if delay:
                    asyncio.get_running_loop().call_later(delay, self.host.on_packet, p)
                else:
                    self.host.on_packet(p)

        def on_hci_command_packet(self, command) -> None:
            op = command.op_code
            params = bytes(command)[4:]  # after the packet type, the opcode and the length
            if op in SHIM:
                self.say(command_complete(op, b"\0" + SHIM[op]))
            elif op in LINK_COMMANDS:
                first, *rest = link_command(op, params)
                self.say(first)
                self.say(*rest, delay=0.01)
            elif not hasattr(self, f"on_{command.name.lower()}") and not isinstance(command, hci.HCI_SyncCommand):
                # Bumble answers nothing at all here, and the host's 2 s command timer restarts the stack in a loop.
                log.info(f"EMU: no handler for 0x{op:04x}; answering Unknown HCI Command")
                self.say(unknown(op))
            else:
                super().on_hci_command_packet(command)

        def on_hci_create_connection_command(self, command):
            # Bumble raises on a page to an address nobody on the link holds, and the host never hears back.
            if self.link.find_classic_controller(command.bd_addr) is None:
                self.say(command_status(command.op_code))
                self.say(page_timeout(bytes(command.bd_addr)), delay=1.0)
                return None
            return super().on_hci_create_connection_command(command)

        def on_hci_reset_command(self, command):
            # Bumble's Reset changes nothing; a Bluetooth toggle on the emulator ends in one, and a real controller
            # drops its adverts, scan and links.
            self.le_connections.clear()
            self.classic_connections.clear()
            self.advertising_sets.clear()
            self.le_scan_enable = False
            self.classic_scan_enable = 0
            log.info("EMU: reset")
            return super().on_hci_reset_command(command)

    link = LocalLink()
    emu = as_dual_mode(EmuController("EMU", link=link, public_address=EMU_ADDRESS))
    port = HostPort(lambda: PacketParser(emu))
    emu.host = HostSink(port)
    # Loopback only: the emulator's 10.0.2.2 is the host's loopback, and the newest connection is the host, so another
    # machine on the LAN could otherwise take the controller over mid-run.
    _server = await asyncio.get_running_loop().create_server(port.protocol, "127.0.0.1", args.port)
    log.info(f"EMU controller {EMU_ADDRESS} on 127.0.0.1:{args.port}")

    nb = as_dual_mode(Controller("NB", link=link, public_address=NEIGHBOUR_ADDRESS))
    dev = Device.with_hci("neighbour", hci.Address(NEIGHBOUR_ADDRESS), nb, nb)
    dev.classic_enabled = True
    await dev.power_on()
    await dev.set_discoverable(True)
    await dev.set_connectable(True)

    def on_dlc(dlc) -> None:
        log.info(f"NEIGHBOUR: RFCOMM channel {RFCOMM_CHANNEL} open")
        received = 0

        def on_data(data: bytes) -> None:
            nonlocal received
            before, received = received, received + len(data)
            if before < ACK_AFTER <= received:
                log.info(f"NEIGHBOUR: {received} bytes in, acking")
                dlc.write(b"\x01")

        dlc.sink = on_data

    rfcomm.Server(dev).listen(on_dlc, channel=RFCOMM_CHANNEL)
    dev.on("connection", lambda c: log.info(f"NEIGHBOUR: connection from {c.peer_address}"))
    dev.advertising_data = bytes(AdvertisingData([(AdvertisingData.COMPLETE_LOCAL_NAME, b"neighbour")]))
    await dev.start_advertising(auto_restart=True)
    log.info(f"NEIGHBOUR {NEIGHBOUR_ADDRESS}: RFCOMM on channel {RFCOMM_CHANNEL}, LE advertising; ready")
    # Not serve_forever(): cancelled, it waits for the HAL to hang up (Python 3.12), and the snoop is never flushed.
    await asyncio.get_running_loop().create_future()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port", type=int, default=8877, help="TCP port the emulator's HAL dials (as 10.0.2.2:PORT)")
    ap.add_argument("--snoop", help="btsnoop file of the emulator's HCI (Wireshark, btmon -r)")
    ap.add_argument("-v", "--verbose", action="store_true")
    args = ap.parse_args()
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.INFO,
                        format="%(asctime)s %(name)s %(message)s")
    logging.getLogger("bumble").setLevel(logging.DEBUG if args.verbose else logging.ERROR)
    snoop_file = open(args.snoop, "wb") if args.snoop else None  # noqa: SIM115 - lives as long as the air

    def stop(*_):  # good-neighbour.sh stops the air with SIGTERM: end as on ^C, so the snoop is flushed
        raise KeyboardInterrupt

    signal.signal(signal.SIGTERM, stop)
    try:
        asyncio.run(run(args, snoop_file))
    except KeyboardInterrupt:
        pass
    finally:
        if snoop_file:
            snoop_file.close()


if __name__ == "__main__":
    main()
