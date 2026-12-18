"""Unit tests for scripts/soft-air/soft-air.py's answers to Android 10's stack. Run: python3 -m unittest scripts/test_soft_air.py

Pure byte work: the answers Bumble's controller lacks are built by module-level functions, so no Bumble is needed.
Each pins a shape Android 10 checks, which an emulator run would only show as a stack restart loop or a hang.
"""

from __future__ import annotations

import importlib.util
import sys
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("soft_air", Path(__file__).parent / "soft-air" / "soft-air.py")
air = importlib.util.module_from_spec(_SPEC)
sys.modules["soft_air"] = air
assert _SPEC.loader is not None
_SPEC.loader.exec_module(air)

HANDLE = bytes([0x01, 0x00])


def event_code(packet: bytes) -> int:
    assert packet[0] == 0x04, "an HCI event"
    assert packet[2] == len(packet) - 3, "the length byte covers the parameters"
    return packet[1]


class CommandAnswersTest(unittest.TestCase):
    def test_command_complete_carries_opcode_and_return_parameters(self):
        p = air.command_complete(0xFD53, b"\0" + air.SHIM[0xFD53])
        self.assertEqual(event_code(p), 0x0E)
        self.assertEqual(p[3], 1)  # one more command may be sent
        self.assertEqual(p[4:6], bytes([0x53, 0xFD]))
        self.assertEqual(p[6], 0)  # success

    def test_vendor_capabilities_claim_sixteen_advertising_sets(self):
        self.assertEqual(air.SHIM[0xFD53][0], 16)

    def test_unknown_is_a_complete_with_unknown_command_status(self):
        p = air.unknown(0xFD5B)
        self.assertEqual(event_code(p), 0x0E)
        self.assertEqual(p[6], air.UNKNOWN_HCI_COMMAND)

    def test_command_status_is_pending_success(self):
        p = air.command_status(air.OP_CREATE_CONNECTION)
        self.assertEqual(event_code(p), 0x0F)
        self.assertEqual(p[3], 0)
        self.assertEqual(p[5:7], bytes([0x05, 0x04]))


class LinkCommandsTest(unittest.TestCase):
    def test_remote_version_answers_status_then_completion_for_the_same_handle(self):
        status, done = air.link_command(air.OP_READ_REMOTE_VERSION, HANDLE)
        self.assertEqual(event_code(status), 0x0F)
        self.assertEqual(event_code(done), air.EV_READ_REMOTE_VERSION_COMPLETE)
        self.assertEqual(done[3], 0)
        self.assertEqual(done[4:6], HANDLE)
        self.assertEqual(len(done), 3 + 8)  # status, handle, version, manufacturer, subversion

    def test_clock_offset_completes_for_the_same_handle(self):
        _, done = air.link_command(air.OP_READ_CLOCK_OFFSET, HANDLE)
        self.assertEqual(event_code(done), air.EV_READ_CLOCK_OFFSET_COMPLETE)
        self.assertEqual(done[4:6], HANDLE)

    def test_link_writes_return_status_and_handle(self):
        for op in (air.OP_WRITE_LINK_POLICY, air.OP_WRITE_LSTO):
            (done,) = air.link_command(op, HANDLE + bytes([5, 0]))
            self.assertEqual(done[4:6], bytes([op & 0xFF, op >> 8]))
            self.assertEqual(done[6:], b"\0" + HANDLE)

    def test_encryption_key_size_is_sixteen(self):
        (done,) = air.link_command(air.OP_READ_ENCRYPTION_KEY_SIZE, HANDLE)
        self.assertEqual(done[6:], b"\0" + HANDLE + bytes([16]))

    def test_every_listed_link_command_has_an_answer(self):
        for op in air.LINK_COMMANDS:
            self.assertTrue(air.link_command(op, HANDLE))

    def test_any_other_opcode_is_refused(self):
        with self.assertRaises(ValueError):
            air.link_command(0x0405, HANDLE)


class PageTimeoutTest(unittest.TestCase):
    def test_connection_complete_with_page_timeout_for_the_paged_address(self):
        address = bytes.fromhex("554433221100")
        p = air.page_timeout(address)
        self.assertEqual(event_code(p), air.EV_CONNECTION_COMPLETE)
        self.assertEqual(p[3], air.PAGE_TIMEOUT)
        self.assertEqual(p[6:12], address)
        self.assertEqual(p[12], 1)  # an ACL link


class FeaturesTest(unittest.TestCase):
    def test_at_most_three_feature_pages(self):
        # Android 10's controller.cc aborts on a maximum page number above 2.
        self.assertLessEqual(air.MAX_FEATURE_PAGE, 2)


if __name__ == "__main__":
    unittest.main()
