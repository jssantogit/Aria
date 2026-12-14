#!/usr/bin/env python3
"""Experimental reusable MusicBrainz projection; no signing/publication.

A scratch projection populated by the pinned loader is required. Eligibility
is evaluated once per distinct recording, not once per genre. Independently
computed full vote tiers are checked before encoding. No partial tie is emitted.
"""
from collections import Counter
from uuid import UUID

from catalog_musicbrainz_compact_shard import (
    Build, Candidate, DEFAULT_ROWS, MAX_ROWS, MAX_INT32, MAX_CREDIT_ARTISTS, TARGETS,
    valid_id, encode_selection,
)
from catalog_musicbrainz_shard_projection import exact_uuid


def materialize(db, base_query):
    """Atomic construction inside the caller's transaction; new tables only."""
    start = "CASE WHEN r.id IS NULL"
    end = "END AS eligibility,"
    if base_query.count(start) != 1 or base_query.count(end) != 1:
        raise ValueError("unexpected eligibility predicate")
    predicate = start + base_query.split(start, 1)[1].split(end, 1)[0] + "END"
    db.execute("SAVEPOINT fast_projection")
    try:
        db.execute("""CREATE TABLE fast_eligible(
            recording INTEGER PRIMARY KEY, artist_credit INTEGER NOT NULL
        ) WITHOUT ROWID""")
        db.execute("""INSERT INTO fast_eligible
            SELECT r.id,r.artist_credit FROM
            (SELECT DISTINCT recording FROM recording_tag WHERE count>0) c
            JOIN recording r ON r.id=c.recording
            WHERE (""" + predicate + """)='eligible_official_nonvideo'""")
        db.execute("""CREATE TABLE fast_association(
            tag INTEGER NOT NULL, votes INTEGER NOT NULL,
            recording INTEGER NOT NULL, artist_credit INTEGER NOT NULL,
            PRIMARY KEY(tag,votes,recording)
        ) WITHOUT ROWID""")
        db.execute("""INSERT INTO fast_association
            SELECT rt.tag,rt.count,e.recording,e.artist_credit
            FROM recording_tag rt JOIN fast_eligible e ON e.recording=rt.recording
            WHERE rt.count>0""")
        # The pinned loader validates every projected recording/artist UUID and
        # enforces unique recording_identity.gid. Still fail on incomplete or
        # out-of-contract projections before relying on a bounded selection.
        if db.execute("""SELECT 1 FROM fast_eligible e
            LEFT JOIN recording_identity i ON i.id=e.recording
            JOIN artist_credit ac ON ac.id=e.artist_credit
            WHERE i.gid IS NULL OR ac.artist_count NOT BETWEEN 1 AND ?
            LIMIT 1""",(MAX_CREDIT_ARTISTS,)).fetchone():
            raise ValueError("incomplete recording identity or oversized artist credit")
        if db.execute("""SELECT 1 FROM fast_eligible e JOIN recording_identity i
            ON i.id=e.recording GROUP BY i.gid HAVING COUNT(*)>1 LIMIT 1""").fetchone():
            raise ValueError("duplicate recording identity")
        if db.execute("SELECT 1 FROM fast_association WHERE votes>? LIMIT 1",(MAX_INT32,)).fetchone():
            raise ValueError("invalid vote count")
        db.execute("RELEASE fast_projection")
    except BaseException:
        db.execute("ROLLBACK TO fast_projection")
        db.execute("RELEASE fast_projection")
        raise


def tiers_for(db, tag):
    return dict(db.execute("""SELECT f.votes,COUNT(*) FROM fast_association f
        JOIN tag t ON t.id=f.tag WHERE t.name=? GROUP BY f.votes""",(tag,)))


def plan(tiers, target, cap):
    if type(target) is not int or target not in TARGETS or type(cap) is not int or not target<=cap<=MAX_ROWS:
        raise ValueError("invalid target or cap")
    if any(type(v) is not int or type(n) is not int or not 1<=v<=MAX_INT32 or n<=0
           for v,n in tiers.items()):
        raise ValueError("invalid vote histogram")
    eligible=sum(tiers.values())
    if eligible>MAX_INT32:
        raise ValueError("invalid eligible population")
    if eligible<target:
        return "underfilled",eligible,None,0,0,eligible
    above=0
    for votes,n in sorted(tiers.items(),reverse=True):
        if above+n>=target:
            count=above+n
            return ("fits" if count<=cap else "tie_overflow"),eligible,votes,above,n,count
        above+=n
    raise AssertionError("unreachable tier")


def from_materialized(db,genre,tag,snapshot,target,expected_tiers,cap=DEFAULT_ROWS):
    if not valid_id(genre) or type(snapshot) is not int or not 0<=snapshot<=2**63-1:
        raise ValueError("invalid genre/snapshot")
    if (not isinstance(tag,str) or not tag or tag.strip()!=tag
        or any(ord(c)<32 or 127<=ord(c)<=159 for c in tag)
        or not 1<=len(tag.encode("utf-8"))<=256):
        raise ValueError("invalid exact tag")
    status,eligible,cutoff,above,tied,count=plan(expected_tiers,target,cap)
    actual=tiers_for(db,tag)
    if actual!=expected_tiers:
        raise ValueError("eligible vote histogram mismatch")
    if status=="tie_overflow":
        return Build(status,eligible,cutoff,above,tied,count,None,None)
    rows=[]
    credits={}
    seen=set()
    for recording,credit,votes,gid in db.execute("""SELECT f.recording,f.artist_credit,
        f.votes,i.gid FROM fast_association f JOIN tag t ON t.id=f.tag
        JOIN recording_identity i ON i.id=f.recording
        WHERE t.name=? AND f.votes>=? ORDER BY f.votes DESC,f.recording""",
        (tag,cutoff or 1)):
        identity=exact_uuid(gid)
        if identity in seen:
            raise ValueError("duplicate recording identity")
        seen.add(identity)
        if credit not in credits:
            expected=db.execute("SELECT artist_count FROM artist_credit WHERE id=?",(credit,)).fetchone()
            ordered=list(db.execute("""SELECT acn.position,a.gid
                FROM artist_credit_name acn JOIN artist a ON a.id=acn.artist
                WHERE acn.artist_credit=? ORDER BY acn.position""",(credit,)))
            if (expected is None or not 1<=expected[0]<=MAX_CREDIT_ARTISTS
                or [r[0] for r in ordered]!=list(range(expected[0]))):
                raise ValueError("incomplete ordered artist credit")
            credits[credit]=tuple(exact_uuid(r[1]) for r in ordered)
        rows.append(Candidate(identity,votes,credits[credit]))
    selected_tiers={v:n for v,n in actual.items() if v>=(cutoff or 1)}
    if len(rows)!=count or dict(Counter(r.votes for r in rows))!=selected_tiers:
        raise ValueError("incomplete selected vote tier")
    rows.sort(key=lambda r:(-r.votes,r.recording.bytes))
    return encode_selection(genre,tag,snapshot,target,status,eligible,cutoff,above,tied,rows)
