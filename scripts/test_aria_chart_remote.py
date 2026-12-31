import unittest
from aria_chart_remote import next_payload, FAMILIES


class RemoteContract(unittest.TestCase):
    def test_only_hints_and_sequence_change(self):
        base=dict(schema=2,scope="aria_static_channel_v2",families=dict.fromkeys(FAMILIES,{}),
                  generation="a"*64,sequence=3,genre_routes={"k":"v"})
        hints=dict(observed=2000000,schema=1,rows=[{"code":"USABC2600001"}])
        new=next_payload(base,hints,base["generation"],2000000)
        self.assertEqual(new["sequence"],4)
        self.assertEqual({k:new[k] for k in base if k!="sequence"},
                         {k:base[k] for k in base if k!="sequence"})
        self.assertEqual(next_payload(new,hints,base["generation"],2000000),new)
        for changes in [dict(rows=[]),dict(observed=1999999),dict(observed=2000301),dict(rows=[{}])]:
            with self.assertRaises(ValueError):
                next_payload(new,dict(hints,**changes),base["generation"],2000000)
        with self.assertRaises(ValueError):
            next_payload(base,hints,"b"*64,2000000)


if __name__=="__main__":
    unittest.main()
