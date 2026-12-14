#!/usr/bin/env python3
"""Synthetic/research-only reference encoder for MusicBrainz compact shard v1.

No dump import, distribution workflow, or production data source is implemented.
A digest describes bytes; it does not sign or authenticate a publication.
"""
import base64
import hashlib
import struct
from dataclasses import dataclass
from uuid import UUID

TARGETS = {12,24,48,96}
DEFAULT_ROWS = 1024
# Bounded expanded wire reader/export ceiling; ordinary exports remain at 1024.
MAX_ROWS = 2304
MAX_BYTES = 1_200_000
MAX_CREDIT_ARTISTS = 64
MAX_INT32 = 2**31-1

@dataclass(frozen=True)
class Candidate:
    recording: UUID
    votes: int
    artists: tuple

@dataclass(frozen=True)
class Build:
    status: str
    eligible: int
    cutoff: int | None
    above: int
    tied: int
    complete_rows: int
    payload: bytes | None
    sha256: str | None

def valid_id(value):
    return isinstance(value,UUID) and value.int!=0

def build(genre,tag,snapshot,target,candidates,cap=DEFAULT_ROWS):
    if not valid_id(genre) or type(snapshot) is not int or not 0<=snapshot<=2**63-1:
        raise ValueError("invalid genre/snapshot")
    if type(target) is not int or target not in TARGETS or type(cap) is not int or not target<=cap<=MAX_ROWS:
        raise ValueError("invalid target or cap")
    if not isinstance(tag,str) or not tag or tag.strip()!=tag or any(ord(c)<32 or 127<=ord(c)<=159 for c in tag):
        raise ValueError("invalid exact tag")
    tag_bytes=tag.encode("utf-8")
    if not 1<=len(tag_bytes)<=256:
        raise ValueError("invalid exact tag length")
    rows=list(candidates)
    if len(rows)>MAX_INT32:
        raise ValueError("invalid eligible population")
    seen=set()
    for r in rows:
        if (not isinstance(r,Candidate) or not valid_id(r.recording) or
                type(r.votes) is not int or not 1<=r.votes<=MAX_INT32 or
                not isinstance(r.artists,tuple) or not 1<=len(r.artists)<=MAX_CREDIT_ARTISTS or
                not all(valid_id(a) for a in r.artists)):
            raise ValueError("invalid candidate evidence")
        if r.recording in seen:
            raise ValueError("duplicate recording in eligible population")
        seen.add(r.recording)
    rows.sort(key=lambda r:(-r.votes,r.recording.bytes))
    eligible=len(rows)
    if eligible<target:
        status,cutoff,above,tied="underfilled",None,0,0
        selected=rows
    else:
        cutoff=rows[target-1].votes
        above=sum(r.votes>cutoff for r in rows)
        tied=sum(r.votes==cutoff for r in rows)
        if above+tied>cap:
            return Build("tie_overflow",eligible,cutoff,above,tied,above+tied,None,None)
        selected=rows[:above+tied]
        status="fits"
    return encode_selection(genre,tag,snapshot,target,status,eligible,cutoff,above,tied,selected)

def encode_selection(genre,tag,snapshot,target,status,eligible,cutoff,above,tied,selected):
    """Internal shared wire encoder. Callers must validate complete selection."""
    if len(selected)>MAX_ROWS:
        raise ValueError("shard exceeds row contract")
    tag_bytes=tag.encode('utf-8')
    header=struct.pack(">8sHq16sH",b"ARIAMBTG",1,snapshot,genre.bytes,len(tag_bytes))+tag_bytes
    payload=bytearray(header+struct.pack(">HiiHHH",target,eligible,cutoff or 0,above,tied,len(selected)))
    for r in selected:
        payload.extend(struct.pack(">16siH",r.recording.bytes,r.votes,len(r.artists)))
        for artist in r.artists:
            payload.extend(artist.bytes)
    if len(payload)>MAX_BYTES:
        raise ValueError("shard exceeds byte contract")
    data=bytes(payload)
    return Build(status,eligible,cutoff,above,tied,len(selected),data,hashlib.sha256(data).hexdigest())

def synthetic_id(n):
    return UUID(f"00000000-0000-4000-8000-{n:012x}")

def synthetic_fixture():
    genre=synthetic_id(900)
    tag="synthetic genre"
    snapshot=1_800_000_000
    rows=[Candidate(synthetic_id(n),4 if n<=5 else (3 if n<=15 else 1),
                   (synthetic_id(100+n),synthetic_id(201))) for n in range(1,121)]
    result=build(genre,tag,snapshot,12,rows)
    return genre,tag,snapshot,rows,result

def synthetic_properties():
    genre,tag,snapshot,_,result=synthetic_fixture()
    return (
        "genre_mbid="+str(genre)+"\n"
        "exact_tag="+tag+"\n"
        "snapshot="+str(snapshot)+"\n"
        "target=12\n"
        "sha256="+result.sha256+"\n"
        "payload_base64="+base64.b64encode(result.payload).decode("ascii")+"\n"
    )
