#!/usr/bin/env python3
"""Ephemeral projection-to-shard research contract.

No CLI, dump identifier extraction, upload or real publication. The caller
must provide the recording_identity projection and a separate same-snapshot
aggregate control. Tests use synthetic identities only.
"""
from collections import Counter
from uuid import UUID
from catalog_musicbrainz_compact_shard import Candidate, build

def candidate_query(base):
    start="WITH corpus(tag_name) AS ("
    end="), tag_matches AS ("
    boundary="), histogram AS ("
    selection="SELECT tm.tag_name, rt.count AS net_votes, r.artist_credit,"
    for marker in (start,end,boundary,selection):
        if base.count(marker)!=1:
            raise ValueError("unexpected eligibility query shape")
    _,tail=base.split(start,1)
    _,tail=tail.split(end,1)
    candidates,_=tail.split(boundary,1)
    candidates=candidates.replace(selection,selection+" r.id AS recording_id,")
    return start+"SELECT ?"+end+candidates+""")
SELECT recording_id,artist_credit,net_votes
FROM candidates
WHERE eligibility='eligible_official_nonvideo' AND net_votes>0
ORDER BY net_votes DESC,recording_id
"""

def exact_uuid(value):
    if not isinstance(value,str):
        raise ValueError("missing canonical UUID")
    result=UUID(value)
    if result.int==0 or str(result)!=value:
        raise ValueError("invalid canonical UUID")
    return result

def from_projection(db,base_query,genre,tag,snapshot,target,expected_tiers,cap=1024):
    """Caller owns a read-only, transaction-consistent ephemeral projection.
    expected_tiers must come from the independent aggregate of this snapshot.
    """
    actual=Counter()
    rows=[]
    credits={}
    for recording,credit,votes in db.execute(candidate_query(base_query),(tag,)):
        identity=db.execute("SELECT gid FROM recording_identity WHERE id=?",(recording,)).fetchone()
        if identity is None:
            raise ValueError("missing recording identity projection")
        recording_id=exact_uuid(identity[0])
        if credit not in credits:
            expected=db.execute("SELECT artist_count FROM artist_credit WHERE id=?",(credit,)).fetchone()
            if expected is None or expected[0]<1:
                raise ValueError("missing artist credit")
            ordered=list(db.execute("""SELECT acn.position,a.gid
                FROM artist_credit_name acn JOIN artist a ON a.id=acn.artist
                WHERE acn.artist_credit=? ORDER BY acn.position""",(credit,)))
            if [r[0] for r in ordered]!=list(range(expected[0])):
                raise ValueError("incomplete ordered artist credit")
            credits[credit]=tuple(exact_uuid(r[1]) for r in ordered)
        rows.append(Candidate(recording_id,votes,credits[credit]))
        actual[votes]+=1
    if dict(actual)!=dict(expected_tiers):
        raise ValueError("eligible vote histogram mismatch")
    return build(genre,tag,snapshot,target,rows,cap)
