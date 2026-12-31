from pathlib import Path
import tempfile
from unittest import TestCase
from unittest.mock import patch
from io import BytesIO
from uuid import UUID
from aria_genre_country import project

class CountryEvidence(TestCase):
    def test_only_nonvideo_unique_solo_artist_area(self):
        ids=[str(UUID(int=i)) for i in range(1,8)]
        aid=str(UUID(int=80))
        def rows(*items):
            return BytesIO("".join("\t".join(map(str,item))+"\n" for item in items).encode())
        tables=[
            ("artist",rows(*[[i,aid]+[""]*9+[i]+[""]*7 for i in range(1,8)])),
            ("artist_credit_name",rows(*[[i,0,i,"",""] for i in range(1,8)],[5,1,2,"",""])),
            ("artist_credit",rows(*[[i,"",2 if i==3 else 1,"","","",""] for i in range(1,8)])),
            ("recording",rows(*[[i,rid,"",i,"","","","","t" if i==2 else "f"] for i,rid in enumerate(ids,1)])),
            ("iso_3166_1",rows([1,"KR"],[2,"BR"],[3,"VN"],[4,"XW"],[5,"BR"],[6,"AU"],[6,"GB"],[7,"GB"]))]
        with tempfile.TemporaryDirectory() as tmp,patch("aria_genre_country.tables",return_value=tables):
            self.assertEqual(project(Path(tmp)/"core",ids[:-1]),{ids[0]:dict(artist=aid,country="KR")})
