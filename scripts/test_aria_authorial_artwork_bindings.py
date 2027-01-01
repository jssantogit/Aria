import unittest
from uuid import uuid5
from aria_authorial_artwork_bindings import NAMESPACE, recipe_for, bind, exact_keys, EXACT, enc

def row(recipe,scope,title="Anything",ns="aria_editorial_playlist"):
    return dict(identity=dict(namespace=ns,id=str(uuid5(NAMESPACE,enc([ns,recipe,scope]).decode()))),
                recipe=recipe,scope=scope,title=title,ownership="aria")

class BindingTest(unittest.TestCase):
    def test_seed_not_title_or_generation(self):
        a=row("genre_panorama","genre/amF6eg/tracks","Jazz")
        b=dict(a,title="Other",generation="test")
        self.assertEqual(recipe_for(a),recipe_for(b))

    def test_exact_role_scope_period(self):
        keys={("amF6eg","genre_year",1959):{"concept":"jazz-1959"}}
        self.assertIsNotNone(bind(row("genre_year","genre/amF6eg/tracks:year:1959"),keys)["asset"])
        self.assertIsNone(bind(row("genre_year","genre/amF6eg/tracks:year:1960"),keys)["asset"])
        self.assertIsNone(bind(row("genre_year","genre/bWV0YWw/tracks:year:1959"),keys)["asset"])
        self.assertIsNone(bind(row("genre_panorama","genre/amF6eg/tracks","Jazz em 1959"),keys)["asset"])

    def test_scope_type_and_owner(self):
        for invalid in (row("genre_year","genre/amF6eg/tracks"),row("genre_decade","genre/amF6eg/tracks:decade:1959"),dict(row("genre_panorama","genre/amF6eg/tracks"),ownership="provider")):
            with self.assertRaises((ValueError,RuntimeError,AssertionError,SystemExit)):
                recipe_for(invalid)

    def test_ambiguous_taxonomy_rejected(self):
        masters={(family,concept):concept for _,_,_,family,concept in EXACT}
        self.assertFalse(exact_keys({"jazz":"amF6eg"},{"jazz"},masters))
        self.assertEqual(len(exact_keys({"jazz":"amF6eg"},set(),masters)),2)

if __name__=="__main__":
    unittest.main()
