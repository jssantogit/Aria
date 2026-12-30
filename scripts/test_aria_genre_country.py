import unittest
from uuid import UUID
from aria_genre_country import exact, recording_artist, country

class CountryEvidence(unittest.TestCase):
    def test_only_exact_unique_solo_credit(self):
        rid,aid,other=(str(UUID(int=n)) for n in (1,2,3))
        credit={"artist":{"id":aid}}
        row={"id":rid,"artist-credit":[credit]}
        self.assertEqual({rid:aid},exact([row],{rid},recording_artist))
        for rows in ([row,row],[dict(row,id=other)],[dict(row,video=True)],
                     [dict(row,**{"artist-credit":[credit,credit]})],
                     [dict(row,**{"artist-credit":[{"artist":{"id":"bad"}}]})]):
            self.assertFalse(exact(rows,{rid},recording_artist))
        for code in ("XW","XE","ZZ","kr","KOR",None):
            self.assertIsNone(country({"country":code}))
        self.assertEqual({aid:"KR"},exact([{"id":aid,"country":"KR"}],{aid},country))
