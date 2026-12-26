#!/usr/bin/env python3
"""Real backup restore and localhost API proof. No external listener."""
import argparse,concurrent.futures,json,secrets,time
from pathlib import Path
from urllib.request import Request,urlopen
from urllib.error import HTTPError
from aria_source_index import read,require
from aria_index_http_api import Worker,Server,load_engine
from aria_index_generation_backup import restore_backup
import threading

def check(root,output):
    here=Path(__file__).parent
    request=read(here/"aria_index_http_real_proof_request.json")
    start=time.monotonic()
    restored=restore_backup(root,read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"),expected_manifest_sha256=request["backup_manifest_sha256"])
    require(restored["generation"]==request["generation"],"restore generation mismatch")
    restore_seconds=time.monotonic()-start
    token=secrets.token_urlsafe(32);key=secrets.token_bytes(32)
    start=time.monotonic();worker=Worker(lambda:load_engine(Path(restored["directory"]),key))
    startup_seconds=time.monotonic()-start
    with Server(0,worker,token) as srv:
        thread=threading.Thread(target=srv.serve_forever);thread.start()
        timings={}
        def query(op,**args):
            req=Request(f"http://127.0.0.1:{srv.server_port}/v1/query",data=json.dumps(dict(op=op,**args)).encode(),headers={"Content-Type":"application/json","Authorization":"Bearer "+token})
            begin=time.monotonic()
            with urlopen(req,timeout=45) as r:p=json.load(r)
            require(p["generation"]==restored["generation"],"HTTP generation mismatch")
            timings.setdefault(op,[]).append(round((time.monotonic()-begin)*1000,2));return p
        try:
            health=query("health");rs=query("routes")["rows"];require(len(rs)==365,"route inventory mismatch")
            by_title={v["title"].casefold():v["id"] for v in rs}
            results={}
            for section in ("recordings","artists","release_groups","discogs_titles","discogs_releases","official_editions"):
                first=query("catalog",section=section,limit=10);require(len(first["rows"])==10 and first["next"],"catalog first row")
                cursor=first["next"];seen={json.dumps(x["identity"],sort_keys=True) for x in first["rows"]}
                for _ in range(5):
                    page=query("catalog",section=section,limit=50,cursor=cursor);require(len(page["rows"])==50 and page["next"],"catalog continuation")
                    ids={json.dumps(x["identity"],sort_keys=True) for x in page["rows"]};require(len(ids)==50 and not ids&seen,"duplicate identity")
                    seen.update(ids);cursor=page["next"]
                require(query("entity",identity=first["rows"][0]["identity"])["item"]==first["rows"][0],"exact entity identity")
                results[section]=len(seen)
            genre={}
            for title in ("progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop"):
                route=by_title[title];first=query("genre",route=route,section="tracks",limit=10)
                require(len(first["rows"])>0,"no direct genre rows")
                second=query("genre",route=route,section="tracks",limit=20,cursor=first["next"]) if first["next"] else {"rows":[]}
                ids=[x["identity"]["id"] for x in first["rows"]+second["rows"]];require(len(ids)==len(set(ids)),"genre duplicate")
                genre[title]=dict(direct_rows=len(ids),context_rows=len(query("genre",route=route,section="related_releases",limit=10)["rows"]))
            aid="49204a7a-ed85-407a-828f-6fd46f1d8126"
            titles=[query("artist_title",artist_mbid=aid,title=t)["rows"] for t in ("Get Up","NewJeans NewJeans Get Up")]
            require({x["identity"]["id"] for x in titles[0]}=={x["identity"]["id"] for x in titles[1]} and len(titles[0])==2,"title lookup mismatch")
            artist_page=query("entity_page",subject={"namespace":"musicbrainz_artist","id":aid},section="artist_recordings",limit=10)
            require(len(artist_page["rows"])>0,"empty artist discography")
            sources=query("sources")["rows"];require(len(sources)==92,"source registry")
            facet=query("facet",facet="symphony",limit=10);require(len(facet["rows"])==10,"facet query")
            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
                futures=[ex.submit(query,"catalog",section="recordings",limit=10) for _ in range(4)]
                require(all(len(f.result()["rows"])==10 for f in futures),"concurrent clients")
            proof=dict(scope="real_private_backup_restore_localhost_http_proof_not_deployed",generation=restored["generation"],
                restored_bytes=restored["staged_bytes"],restore_seconds=round(restore_seconds,2),startup_seconds=round(startup_seconds,2),
                sections=results,genres=genre,title_matches=len(titles[0]),sources=len(sources),
                queried_operations=health["operations"],latency_ms={k:dict(samples=len(v),minimum=min(v),maximum=max(v),mean=round(sum(v)/len(v),2)) for k,v in timings.items()})
            output.write_text(json.dumps(proof,sort_keys=True)+"\n");print("ARIA_HTTP_REAL_PROOF "+json.dumps(proof,sort_keys=True),flush=True)
        finally:srv.shutdown();thread.join();worker.close()

if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("--root",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args();check(a.root,a.output)
