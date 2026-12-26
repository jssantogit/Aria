#!/usr/bin/env python3
"""Validate one pinned read-only logical source package; no server deployment."""
import argparse,json
from pathlib import Path
from aria_index_query_bank import start,verify_pages,COMPONENTS
from aria_source_index import read,require

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--root",type=Path,required=True)
    p.add_argument("--pins",type=Path,required=True)
    p.add_argument("--report",type=Path,required=True)
    a=p.parse_args()
    db,m=start(a.root)
    try:
        pins=read(a.pins)
        require(set(m["components"])==set(pins)==set(COMPONENTS),"missing package component")
        require(m["components"]["base"]["scope"]=="unified_musicbrainz_discogs_metadata_candidate_not_production","unified base required")
        checks=[verify_pages(db,m,r,s,100,full) for r,s,full in (
          ("v-pop","tracks",True),("djent","tracks",True),
          ("djent","related_releases",True),("djent","related_artists",True),
          ("progressive metal","discogs_releases",False),("progressive metal","discogs_titles",False),
          ("arabic pop","discogs_titles",False),("technical death metal","albums",False))]
        q={
          "musicbrainz_recordings":"SELECT COUNT(*) FROM base.disc_recording",
          "direct_route_recordings":"SELECT COUNT(DISTINCT recording) FROM bank.route_recording",
          "context_recordings":"SELECT COUNT(DISTINCT recording) FROM mbctx.route_recording_context",
          "discogs_native_context_keys":"SELECT COUNT(*) FROM (SELECT artist_id,title_key FROM dcctx.dc_route_candidate_context GROUP BY artist_id,title_key)",
          "acoustic_source_mbids":"SELECT COUNT(*) FROM acoustic.ab_model_rollup",
          "acoustic_exact_current_mbids":"SELECT COUNT(*) FROM acoustic.ab_model_rollup a JOIN base.disc_recording r ON r.mbid=a.mbid",
          "acoustic_usable_exact_current_mbids":"SELECT COUNT(*) FROM acoustic.ab_model_rollup a JOIN base.disc_recording r ON r.mbid=a.mbid WHERE a.usable>0 AND NOT EXISTS (SELECT 1 FROM acoustic.ab_crosspart_quarantine q WHERE q.mbid=a.mbid)",
          "exact_edition_alias_recordings":"SELECT COUNT(DISTINCT a.recording) FROM aliases.mb_recording_edition_title a JOIN base.disc_recording r ON r.id=a.recording",
          "global_unique_isrc_recordings":"SELECT COUNT(*) FROM plan.ams_source_unique_isrc_preferred p JOIN base.disc_recording r ON r.id=p.recording",
          "taxonomy_nodes":"SELECT COUNT(*) FROM graph.tax_node",
          "artist_inference_route_members":"SELECT COUNT(*) FROM bank.route_artist WHERE inference_class IS NOT NULL"
        }
        counts={}
        for k,sql in q.items():
            counts[k]=db.execute(sql).fetchone()[0]
            print("ARIA_PACKAGE_CHECK",k,counts[k],flush=True)
        require(counts["musicbrainz_recordings"]==41427998 and counts["direct_route_recordings"]==1922019 and counts["context_recordings"]==22775299 and counts["discogs_native_context_keys"]==39936080,"component count mismatch")
        require(counts["acoustic_source_mbids"]==7564215 and 0<counts["acoustic_usable_exact_current_mbids"]<=counts["acoustic_exact_current_mbids"]<=counts["acoustic_source_mbids"],"acoustic exact UUID accounting")
        require(counts["exact_edition_alias_recordings"]==1999331 and counts["global_unique_isrc_recordings"]==6232928,"identity sidecar count mismatch")
        for c in checks:
            require(c["rows_checked"]>0,"empty actual page control")
        doc=dict(m,scope="nine_component_logical_source_package_proof_not_deployed",artifact_pins=pins,counts=counts,checks=checks,pending=["Independent official edition/tracklist snapshot and final package proof","Production server and Android consumer not yet deployed"])
        a.report.write_text(json.dumps(doc,sort_keys=True,ensure_ascii=False)+"\n")
        print("ARIA_SOURCE_PACKAGE_PROOF",json.dumps(dict(counts=counts,checks=checks,generation=m["generation"]),sort_keys=True),flush=True)
    finally:db.close()
if __name__=="__main__":main()
