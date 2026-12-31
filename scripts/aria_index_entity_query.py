#!/usr/bin/env python3
"""Typed, read-only identity and discography queries for Aria Index.

All IDs and evidence are metadata only. Edition-native integer IDs are scoped to
their own signed snapshot; cross-snapshot linkage is solely by exact UUID.
"""
import json
from uuid import UUID
from aria_source_index import require

SECTIONS = {
    "artist_recordings": ("musicbrainz_artist", "base", (int,), (0,), """
      SELECT DISTINCT r.id AS _k1,r.mbid,r.title,c.name AS credit,r.duration_ms
      FROM base.disc_artist a JOIN base.disc_credit_artist ca ON ca.artist=a.id
      JOIN base.disc_recording r ON r.credit_id=ca.credit
      JOIN base.disc_credit c ON c.id=r.credit_id
      WHERE a.mbid=? AND r.id>? AND r.is_video=0 ORDER BY r.id LIMIT ?"""),
    "artist_release_groups": ("musicbrainz_artist", "base", (int,), (0,), """
      SELECT DISTINCT g.id AS _k1,g.mbid,g.title,c.name AS credit,t.name AS primary_type,
        g.first_year,g.first_month,g.first_day,
        EXISTS(SELECT 1 FROM base.disc_group_recording gr WHERE gr.release_group=g.id) AS has_official_recordings
      FROM base.disc_artist a JOIN base.disc_credit_artist ca ON ca.artist=a.id
      JOIN base.disc_group g ON g.credit_id=ca.credit
      JOIN base.disc_credit c ON c.id=g.credit_id
      LEFT JOIN base.disc_group_type t ON t.id=g.primary_type
      WHERE a.mbid=? AND g.id>? ORDER BY g.id LIMIT ?"""),
    "group_editions": ("musicbrainz_release_group", "editions", (int,), (0,), """
      SELECT e.id AS _k1,e.mbid,e.title,c.name AS credit,e.gtin,
        COALESCE(n.n,0) AS track_count,r.method AS representative_method
      FROM editions.edition_group_identity g JOIN editions.edition e ON e.release_group=g.id
      JOIN editions.edition_credit c ON c.id=e.credit_id
      LEFT JOIN editions.edition_track_count n ON n.edition=e.id
      LEFT JOIN editions.representative_edition r ON r.release_group=g.id AND r.edition=e.id
      WHERE g.mbid=? AND e.id>? ORDER BY e.id LIMIT ?"""),
    "edition_tracks": ("musicbrainz_release", "editions",(int,int,int),(-2147483648,-2147483648,0), """
      SELECT t.disc_position AS _k1,t.track_position AS _k2,t.track_id AS _k3,
        t.disc_position,t.track_position,t.printed_number,t.title,c.name AS credit,
        t.duration_ms,r.mbid AS recording_mbid,b.mbid AS base_recording_mbid
      FROM editions.edition e JOIN editions.edition_track t ON t.edition=e.id
      JOIN editions.edition_recording_identity r ON r.id=t.recording
      JOIN editions.edition_credit c ON c.id=t.credit_id
      LEFT JOIN base.disc_recording b ON b.mbid=r.mbid
      WHERE e.mbid=? AND (t.disc_position,t.track_position,t.track_id)>(?,?,?)
      ORDER BY t.disc_position,t.track_position,t.track_id LIMIT ?"""),
    "recording_aliases": ("musicbrainz_recording", "aliases",(int,), (0,), """
      SELECT a.alias_id AS _k1,a.name AS title,a.locale,a.ended,a.primary_locale,
        typ.name AS alias_type,a.title_key
      FROM base.disc_recording r JOIN aliases.mb_explicit_alias a ON a.entity_id=r.id AND a.kind='recording'
      LEFT JOIN aliases.mb_alias_type typ ON typ.kind=a.kind AND typ.id=a.alias_type
      WHERE r.mbid=? AND a.alias_id>? ORDER BY a.alias_id LIMIT ?"""),
    "recording_edition_titles": ("musicbrainz_recording","aliases",(str,int),("",0), """
      SELECT a.title AS _k1,a.track_credit AS _k2,a.title,a.title_key,
        c.name AS credit,a.occurrences,a.representative_release,a.representative_track
      FROM base.disc_recording r JOIN aliases.mb_recording_edition_title a ON a.recording=r.id
      JOIN base.disc_credit c ON c.id=a.track_credit
      WHERE r.mbid=? AND (a.title,a.track_credit)>(?,?) ORDER BY a.title,a.track_credit LIMIT ?"""),
    "recording_isrcs": ("musicbrainz_recording","plan",(str,),("",), """
      SELECT i.isrc AS _k1,i.isrc,CASE WHEN u.recording=r.id THEN 1 ELSE 0 END AS globally_unique_in_snapshot
      FROM base.disc_recording r JOIN base.disc_isrc i ON i.recording=r.id
      LEFT JOIN plan.ams_source_unique_isrc u ON u.isrc=i.isrc
      WHERE r.mbid=? AND i.isrc>? ORDER BY i.isrc LIMIT ?"""),
}
EVIDENCE={
    "artist_recordings":"direct_recording_credit_nonvideo",
    "artist_release_groups":"direct_release_group_credit",
    "group_editions":"official_release_edition",
    "edition_tracks":"official_edition_track_occurrence",
    "recording_aliases":"source_explicit_alias_not_recording_merge",
    "recording_edition_titles":"source_official_track_title_variant_not_recording_merge",
    "recording_isrcs":"source_isrc_assertion_not_provider_availability",
}
SUBJECT_TABLES={
    "musicbrainz_artist":("base.disc_artist",),
    "musicbrainz_release_group":("base.disc_group","editions.edition_group_identity"),
    "musicbrainz_release":("editions.edition",),
    "musicbrainz_recording":("base.disc_recording",),
}

def parse_uuid(value):
    require(type(value)==str and len(value)==36,"invalid UUID")
    try: u=UUID(value)
    except ValueError: raise ValueError("invalid UUID") from None
    require(u.int!=0 and str(u)==value.lower(),"invalid UUID")
    return str(u),u.bytes

def subject_exists(db,m,kind,raw):
    for table in SUBJECT_TABLES[kind]:
        if table.split(".")[0] in m["components"] and db.execute("SELECT 1 FROM "+table+" WHERE mbid=?",(raw,)).fetchone() is not None:
            return True
    return False

def edition_snapshot(m):
    # The independently authenticated edition source receipt is part of the generation.
    s=m["components"]["editions"].get("edition_snapshot")
    require(isinstance(s,str) and bool(s),"missing edition snapshot provenance")
    return s

def encode_entity_row(m,uid,section,r):
    types=SECTIONS[section][2]
    x=dict(r);k=[x.pop("_k"+str(i)) for i in range(1,len(types)+1)]
    if "mbid" in x:
        ns={"artist_recordings":"musicbrainz_recording","artist_release_groups":"musicbrainz_release_group","group_editions":"musicbrainz_release"}[section]
        identity={"namespace":ns,"id":str(UUID(bytes=x.pop("mbid")))}
    elif section=="edition_tracks":
        identity={"namespace":"musicbrainz_edition_track_occurrence","edition_id":uid,"source_snapshot":edition_snapshot(m),"track_id":str(k[-1])}
        x["recording_mbid"]=str(UUID(bytes=x["recording_mbid"]))
        x["base_recording_mbid"]=str(UUID(bytes=x["base_recording_mbid"])) if x["base_recording_mbid"] else None
    elif section=="recording_aliases":
        identity={"namespace":"musicbrainz_recording_explicit_alias","recording_id":uid,"alias_id":str(k[0])}
    elif section=="recording_edition_titles":
        identity={"namespace":"musicbrainz_recording_edition_title","recording_id":uid,"title":k[0],"track_credit_id":str(k[1])}
    else:
        identity={"namespace":"musicbrainz_recording_isrc_assertion","recording_id":uid,"isrc":k[0]}
    x.update(identity=identity,evidence=EVIDENCE[section]);return x

def page_entity(db,m,subject,section,limit=50,cursor=None):
    require(section in SECTIONS,"unknown entity section")
    kind,component,types,initial,sql=SECTIONS[section]
    require(component in m["components"],"component not attached")
    require(isinstance(subject,dict) and subject.get("namespace")==kind,"wrong subject namespace")
    uid,raw=parse_uuid(subject.get("id"))
    require(subject_exists(db,m,kind,raw),"unknown subject")
    require(type(limit)==int and 1<=limit<=100,"page size")
    if section=="edition_tracks":edition_snapshot(m)
    bound={"generation":m["generation"],"namespace":kind,"subject":uid,"section":section}
    key=initial
    if cursor is not None:
        require(isinstance(cursor,dict) and all(cursor.get(k)==v for k,v in bound.items()),"stale or foreign cursor")
        key=cursor.get("key")
        require(isinstance(key,list) and len(key)==len(types) and all(type(v)==t for v,t in zip(key,types)),"invalid cursor key")
        require(tuple(key)>=initial,"invalid cursor range")
    fetched=db.execute(sql,(raw,*key,limit+1)).fetchall()
    rows=[encode_entity_row(m,uid,section,r) for r in fetched[:limit]]
    nxt=None
    if len(fetched)>limit:
        last=fetched[limit-1];nxt=dict(bound,key=[last["_k"+str(i)] for i in range(1,len(types)+1)])
    return dict(bound,rows=rows,next=nxt)

def representative_edition(db,m,group_mbid):
    require("editions" in m["components"],"edition component not attached")
    uid,raw=parse_uuid(group_mbid)
    require(subject_exists(db,m,"musicbrainz_release_group",raw),"unknown release group")
    r=db.execute("""
      SELECT e.mbid,e.title,c.name AS credit,n.n AS track_count,r.method
      FROM editions.edition_group_identity g JOIN editions.representative_edition r ON r.release_group=g.id
      JOIN editions.edition e ON e.id=r.edition AND e.release_group=g.id
      JOIN editions.edition_credit c ON c.id=e.credit_id
      JOIN editions.edition_track_count n ON n.edition=e.id
      WHERE g.mbid=?""",(raw,)).fetchone()
    if r is None:return None
    item=dict(r);item.update(identity={"namespace":"musicbrainz_release","id":str(UUID(bytes=item.pop("mbid")))},
       group_id=uid,edition_snapshot=edition_snapshot(m),evidence="representative_official_edition_display_hint")
    return item

def acoustic_evidence(db,m,recording_mbid):
    require("acoustic" in m["components"],"acoustic component not attached")
    uid,raw=parse_uuid(recording_mbid)
    require(subject_exists(db,m,"musicbrainz_recording",raw),"unknown recording")
    # Exact source UUID only; reject crosspart conflicts from scores.
    quarantine=db.execute("SELECT 1 FROM acoustic.ab_crosspart_quarantine WHERE mbid=? LIMIT 1",(raw,)).fetchone()
    r=db.execute("SELECT usable,missing_version,ordinals,models,versions FROM acoustic.ab_model_rollup WHERE mbid=?",(raw,)).fetchone()
    if quarantine:return dict(recording_id=uid,state="quarantined_crosspart",models=None)
    if r is None:return dict(recording_id=uid,state="not_present",models=None)
    item=dict(r)
    for field in ("ordinals","models","versions"):item[field]=json.loads(item[field])
    return dict(item,recording_id=uid,state="model_evidence" if item["usable"] else "no_usable_model",
      evidence="acousticbrainz_model_outputs_not_genre_membership_or_provider_availability")
