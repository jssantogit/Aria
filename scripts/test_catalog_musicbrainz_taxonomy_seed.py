import unittest
from uuid import UUID
from catalog_musicbrainz_taxonomy_seed import acquire,parse_seed

def record(i):
    return {"name":f"genre {i}","id":str(UUID(int=i+1))}

class TaxonomySeedTest(unittest.TestCase):
    def test_complete_pagination(self):
        records=[record(i) for i in range(205)]
        offsets=[]
        sleeps=[]
        def page(offset):
            offsets.append(offset)
            return {"genre-count":205,"genre-offset":offset,"genres":records[offset:offset+100]}
        self.assertEqual(records,acquire(page,sleeps.append))
        self.assertEqual([0,100,200],offsets)
        self.assertEqual([2.2,2.2],sleeps)

    def test_reject_partial_and_drift(self):
        for count,offset,rows in [(2,0,[record(0)]),(1,1,[record(0)]),(True,0,[record(0)])]:
            with self.assertRaises(ValueError):
                acquire(lambda _:{"genre-count":count,"genre-offset":offset,"genres":rows},lambda _:None)
        with self.assertRaises(ValueError):
            acquire(lambda offset:{"genre-count":101 if offset==0 else 102,
                "genre-offset":offset,"genres":[record(i) for i in range(offset,min(offset+100,102))]},lambda _:None)

    def test_reject_duplicates_and_invalid_identity(self):
        for rows in ([record(0),record(0)],[record(0),dict(record(1),name="GENRE 0")],
                     [dict(record(0),id=str(UUID(int=0)))],[]):
            with self.assertRaises(ValueError):
                parse_seed(rows)

if __name__=="__main__":
    unittest.main()
