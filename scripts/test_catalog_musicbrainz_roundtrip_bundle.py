import unittest
from types import SimpleNamespace
from uuid import UUID

from catalog_musicbrainz_roundtrip_bundle import validate_real_results


class RealRoundtripBundleValidationTest(unittest.TestCase):
    def setUp(self):
        self.tags = [f"canonical-tag-{i}" for i in range(12)]
        self.results = [
            (UUID(int=i + 1), tag, 12, SimpleNamespace(status="fits"))
            for i, tag in enumerate(self.tags)
        ]

    def test_requires_all_twelve_unique_tags_and_genres(self):
        self.assertEqual(12, validate_real_results(self.results, self.tags))

    def test_rejects_missing_or_duplicate_tag(self):
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(self.results[:-1], self.tags)
        duplicate = self.results.copy()
        duplicate[-1] = (duplicate[-1][0], duplicate[0][1], 12, duplicate[-1][3])
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(duplicate, self.tags)

    def test_rejects_duplicate_genre_identity(self):
        duplicate = self.results.copy()
        duplicate[-1] = (duplicate[0][0], duplicate[-1][1], 12, duplicate[-1][3])
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(duplicate, self.tags)

    def test_rejects_underfilled_or_tie_overflow_shard(self):
        invalid = self.results.copy()
        invalid[4] = (invalid[4][0], invalid[4][1], 12, SimpleNamespace(status="tie_overflow"))
        with self.assertRaisesRegex(ValueError, "12 unique canonical"):
            validate_real_results(invalid, self.tags)

    def test_uses_four_field_result_records(self):
        malformed = [(genre, tag, result) for genre, tag, _, result in self.results]
        with self.assertRaises(ValueError):
            validate_real_results(malformed, self.tags)


if __name__ == "__main__":
    unittest.main()
