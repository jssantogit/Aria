"""Update only track hints in the authenticated private catalog-v2 channel."""
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

from aria_index_static_channel_publish import (CHANNEL, REPO, FAMILIES, MAX_ROOT, RangeTransport,
    api, asset_bytes, configure_key, decode_envelope, enc, gh, private, read, require, sha, sign, verify_sig)


def next_payload(current, hints, generation, now):
    require(current["schema"] == 2 and current["scope"] == "aria_static_channel_v2"
            and set(current["families"]) == set(FAMILIES) and generation == current["generation"],
            "different catalog generation")
    previous = current.get("track_hints", {})
    observed = hints["observed"]
    require(type(observed) is int and now-14*86400 <= observed <= now+300
            and observed >= previous.get("observed",0), "stale or future observation")
    require(set(hints)=={"schema","observed","rows"} and hints["schema"]==1
            and 0 < len(hints["rows"]) <= 4096, "empty/oversized projection")
    section = dict(hints,generation=generation)
    if observed == previous.get("observed"):
        require(section == previous, "conflicting snapshot at same observation")
        return current
    payload = dict(current,sequence=current["sequence"]+1,track_hints=section)
    require(len(enc(payload))<=2*1024*1024,"payload limit")
    return payload


def active(out, public):
    private()
    blob = api(f"repos/{REPO}/contents/{CHANNEL}?ref=main")
    require(blob["type"]=="file" and 0<blob["size"]<=MAX_ROOT and blob["encoding"]=="base64","channel blob")
    path = out/"active.json"
    path.write_bytes(base64.b64decode(blob["content"]))
    return blob["sha"],decode_envelope(path,public)


def envelope(payload, key, public):
    data=enc(payload)
    b64=lambda b:base64.b64encode(b).decode("ascii")
    raw=enc(dict(payload=b64(data),signature=b64(sign(data,key,public))))
    require(len(raw)<1_000_000,"channel exceeds GitHub contents API inline limit")
    return raw


def check_roots(payload,public):
    reader=RangeTransport(os.environ["GH_TOKEN"])
    for family in FAMILIES:
        pin=payload["families"][family]
        raw=asset_bytes(pin["root"]["id"],MAX_ROOT)
        require(sha(raw)==pin["root_sha256"] and len(raw)==pin["root"]["size"],"wrong root")
        verify_sig(raw,asset_bytes(pin["signature"]["id"],80),public)
        reader.read(next(iter(pin["packs"].values())),0,1)
    require(reader.calls==len(FAMILIES),"range probes incomplete")


def main(mode):
    root=Path(os.environ["RUNNER_TEMP"])
    out=root/"remote-track-channel"
    out.mkdir(exist_ok=True)
    state=read(root/"previous-catalog.json" if mode=="preview" else root/"catalog-checkpoint/catalog-state.json")
    hints=read(Path("app/src/devDebug/assets/aria-track-hints.json"))
    if mode=="preview" and not state["batches"]:
        print("No prior batch; waiting for first collection")
        return
    require(state["publish"] is False and hints["observed"]==max(b["time"] for b in state["batches"].values()),"batch lineage")
    require(all(r["code"] in state["recordings"] and r["code"] not in state["conflicts"] for r in hints["rows"]),"quarantined recording")
    if mode!="preview":
        require(os.environ.get("GITHUB_REF")=="refs/heads/main" and os.environ.get("GITHUB_EVENT_NAME")=="schedule","scheduled main only")
    with tempfile.TemporaryDirectory() as td:
        public,key=configure_key(Path(td),mode=="stage")
        prior,current=active(out,public)
        updated=next_payload(current,hints,state["generation"],int(time.time()))
        if mode=="preview":
            # No release key or write credential in branch validation.
            testkey=Path(td)/"temporary.pem"
            pub=Path(td)/"temporary.pub"
            subprocess.run(["openssl","ecparam","-name","prime256v1","-genkey","-noout","-out",str(testkey)],check=True)
            subprocess.run(["openssl","pkey","-in",str(testkey),"-pubout","-out",str(pub)],check=True)
            (out/"preview.der").write_bytes(subprocess.check_output(["openssl","pkey","-pubin","-in",str(pub),"-outform","DER"]))
            (out/"preview.json").write_bytes(envelope(updated,testkey,pub))
            require(decode_envelope(out/"preview.json",pub)==updated,"preview mismatch")
            print("REMOTE_PREVIEW",current["sequence"],updated["sequence"],len(hints["rows"]))
            return
        if updated==current:
            print("Channel already current")
            return
        candidate=out/"candidate.json"
        if mode=="stage":
            candidate.write_bytes(envelope(updated,key,public))
            (out/"prior").write_text(prior)
            return
        require(prior==(out/"prior").read_text() and decode_envelope(candidate,public)==updated,"stale channel or changed candidate")
        raw=candidate.read_bytes()
        if mode=="probe":
            check_roots(updated,public)
            (out/"proof").write_text(sha(raw))
            return
        require(mode=="activate" and (out/"proof").read_text()==sha(raw),"independent probe required")
        body=dict(message="Refresh verified Aria recording hints",sha=prior,branch="main",
                  content=base64.b64encode(raw).decode())
        gh("api","-X","PUT",f"repos/{REPO}/contents/{CHANNEL}","--input","-",body=enc(body))
        require(active(out,public)[1]==updated,"channel readback")
        print("REMOTE_ACTIVE",updated["sequence"],len(hints["rows"]))


if __name__=="__main__":
    main(sys.argv[1])
