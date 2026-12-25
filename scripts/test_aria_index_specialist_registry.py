import unittest
from aria_index_specialist_registry import source_id, build_graph, validate_registry
from pathlib import Path
import json

class RegistryTest(unittest.TestCase):
    def test_registry_and_strict_url(self):
        sources=validate_registry(json.loads(Path("docs/research/aria-specialist-source-registry.json").read_text()))
        by_id={s["id"]:s for s in sources}
        self.assertEqual(len(sources),75)
        source=by_id["resident_advisor"]
        self.assertEqual(source_id(source,"https://ra.co/dj/sample-artist"),"sample-artist")
        self.assertIsNone(source_id(source,"https://ra.co.evil.test/dj/sample-artist"))
        self.assertIsNone(source_id(source,"https://user@ra.co/dj/sample-artist"))
        self.assertEqual(source_id(by_id["cravo_albin"],"https://dicionariompb.com.br/artista/example/"),"artista/example")
        self.assertIsNone(source_id(by_id["rism"],"https://rism.online/works/123"))
        self.assertEqual(source_id(by_id["classical_archives"],"https://www.classicalarchives.com/newca/#!/Composer/123"),"123")

    def test_dedup_conflicts_separate_authority_and_availability(self):
        a="00000000-0000-4000-8000-000000000001"; b="00000000-0000-4000-8000-000000000002"
        row={"source":"a","source_id":"1","mbid":a,"qid":"Q1","status":"corroborated","role":"composer_authority_only","origin":"wave1_current"}
        graph,errors=build_graph([row,row])
        self.assertEqual(len(graph),1); self.assertTrue(graph[0]["authority_only"])
        self.assertFalse(graph[0]["recording_genre_admitted"])
        self.assertEqual(graph[0]["storefront_availability"],"not_evaluated")
        graph,errors=build_graph([row,{**row,"mbid":b,"qid":"Q2"}])
        self.assertEqual(graph,[]); self.assertEqual(len(errors),2)
        graph,errors=build_graph([row,{**row,"source":"b","source_id":"2","role":"artist_candidate"}])
        self.assertEqual(len(graph),1); self.assertFalse(graph[0]["authority_only"])
