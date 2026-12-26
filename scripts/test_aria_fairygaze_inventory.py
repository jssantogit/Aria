import unittest
from aria_fairygaze_inventory import inventory_entry

class InventoryTest(unittest.TestCase):
    def test_manifest_accounting(self):
        m={"source":"applemusic","schema_version":1,"rows":123,"parts":2}
        r=inventory_entry("applemusic",m,{"a":10,"b":20},"hash")
        self.assertEqual((r["declared_rows"],r["parts"],r["compressed_bytes"]),(123,2,30))
    def test_mismatch(self):
        m={"source":"applemusic","schema_version":1,"rows":123,"parts":2}
        for invalid in (dict(m,source="other"),dict(m,rows=0),dict(m,parts=1),dict(m,schema_version=2)):
            with self.assertRaises(ValueError):
                inventory_entry("applemusic",invalid,{"a":10,"b":20},"hash")
        with self.assertRaises(ValueError):
            inventory_entry("applemusic",m,{"a":0,"b":20},"hash")
