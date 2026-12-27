import assert from "node:assert/strict";
import {verify,createPublicKey,createHash} from "node:crypto";
import {gunzipSync} from "node:zlib";
import {readFileSync} from "node:fs";
const expected=process.argv[3]?JSON.parse(readFileSync(process.argv[3],"utf8")):null;
const origin=new URL(process.argv[2]);
assert.equal(origin.protocol,"https:");
assert.match(origin.hostname,/^aria-index-gateway\.[a-z0-9-]+\.workers\.dev$/);
async function call(path,opts={}) {
  for(let i=0;i<4;i++){
    const r=await fetch(new URL(path,origin),{redirect:"error",...opts});
    if(![404,502,503,504].includes(r.status)||opts.method==="POST")return r;
    let known=null;
    if(r.headers.get("Content-Type")?.includes("application/json")){
      try{const e=(await r.clone().json()).error;if(["not_found","unavailable","channel_changed","range_required"].includes(e))known=e;}catch{}
    }
    console.log("ARIA_GATEWAY_HTTP status="+r.status+" path="+path+" reply="+(known??"edge_or_unknown"));
    if(known==="not_found"||i===3)return r;
    await r.body?.cancel();
    await new Promise(resolve=>setTimeout(resolve,2000*(i+1)));
  }
}
const noAuth=await call("/v1/channel");assert.equal(noAuth.status,401);
const login=await call("/v1/login",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({username:process.env.ARIA_INDEX_LOGIN_USERNAME,password:process.env.ARIA_INDEX_LOGIN_PASSWORD})});
assert.equal(login.status,200,"gateway login");
const {token,refresh_token,refresh_expires_at}=await login.json();assert.match(token,/^aria_s1\./);assert.match(refresh_token,/^aria_r1\./);assert.ok(refresh_expires_at>Math.floor(Date.now()/1000)+300*86400);
const auth={Authorization:"Bearer "+token};
const envelopeResponse=await call("/v1/channel",{headers:auth});assert.equal(envelopeResponse.status,200);
const envelope=await envelopeResponse.json();const data=Buffer.from(envelope.payload,"base64");
assert.ok(verify("sha256",data,createPublicKey({key:Buffer.from(process.env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64,"base64"),format:"der",type:"spki"}),Buffer.from(envelope.signature,"base64")));
const channel=JSON.parse(data);assert.equal(channel.scope,"aria_static_channel_v2");
const fam=channel.families.genre;
if(expected?.sequence!==undefined){assert.equal(channel.sequence,expected.sequence);assert.equal(fam.root_sha256,expected.genre_root_sha256);}
async function framed(pin,offset,length){
  const r=await call("/v1/frame/"+pin.id+"/"+offset+"/"+length,{headers:{...auth,"Accept-Encoding":"identity"}});
  assert.equal(r.status,200,"framed metadata");
  const v=await r.json();
  assert.deepEqual({schema:v.schema,id:v.id,offset:v.offset,length:v.length,total:v.total},{schema:1,id:pin.id,offset,length,total:pin.size});
  const b=Buffer.from(v.data,"base64");assert.equal(b.length,length);assert.equal(b.toString("base64"),v.data);return b;
}
const pub=createPublicKey({key:Buffer.from(process.env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64,"base64"),format:"der",type:"spki"});
const sha=bytes=>createHash("sha256").update(bytes).digest("hex");
async function small(pin){const r=await call("/v1/assets/"+pin.id,{headers:auth});assert.equal(r.status,200);const b=Buffer.from(await r.arrayBuffer());assert.equal(b.length,pin.size);return b;}
const rootRaw=await small(fam.root),signature=await small(fam.signature);
assert.equal(sha(rootRaw),fam.root_sha256);assert.ok(verify("sha256",rootRaw,pub,signature));
for(const [family,p] of Object.entries(channel.families)){
  const raw=await framed(p.root,0,p.root.size),sig=await framed(p.signature,0,p.signature.size);
  assert.equal(sha(raw),p.root_sha256);assert.ok(verify("sha256",raw,pub,sig));
  const node=JSON.parse(raw);assert.equal(node.provenance.family,family);assert.equal(node.generation,channel.generation);
  const ref=node.directory.ref,packed=p.packs[ref.asset];
  const bytes=await framed(packed,ref.offset,ref.length);
  assert.equal(sha(bytes),ref.sha256);assert.equal(gunzipSync(bytes,{maxOutputLength:ref.raw_length+1}).length,ref.raw_length);
}
console.log("ARIA_GATEWAY_FRAMED_VERIFIED families=4");
const root=JSON.parse(rootRaw);assert.equal(root.schema,2);assert.equal(root.generation,channel.generation);assert.equal(root.page_size,50);
const cache=new Map();
async function block(ref,useFrame=false){
  const key=(useFrame?"frame:":"raw:")+ref.asset+":"+ref.offset+":"+ref.length+":"+ref.sha256;
  if(cache.has(key))return cache.get(key);
  const pin=fam.packs[ref.asset];assert.ok(pin);assert.equal(pin.size,root.assets[ref.asset].size);
  assert.ok(Number.isSafeInteger(ref.offset)&&ref.offset>=0&&Number.isSafeInteger(ref.length)&&ref.length>0&&ref.length<=1048576&&ref.offset+ref.length<=pin.size);
  assert.ok(Number.isSafeInteger(ref.raw_length)&&ref.raw_length>0&&ref.raw_length<=524288);
  const last=ref.offset+ref.length-1;
  let bytes;
  if(useFrame){bytes=await framed(pin,ref.offset,ref.length);}
  else{const response=await call("/v1/assets/"+pin.id,{headers:{...auth,Range:"bytes="+ref.offset+"-"+last}});
    assert.equal(response.status,206);assert.equal(response.headers.get("Content-Range"),"bytes "+ref.offset+"-"+last+"/"+pin.size);
    bytes=Buffer.from(await response.arrayBuffer());}
  assert.equal(bytes.length,ref.length);assert.equal(sha(bytes),ref.sha256);
  const raw=gunzipSync(bytes,{maxOutputLength:ref.raw_length+1});assert.equal(raw.length,ref.raw_length);
  const node=JSON.parse(raw);assert.equal(node.generation,root.generation);cache.set(key,node);return node;
}
async function find(span,key,tree,useFrame=false){
  for(let depth=0;span&&depth<16;depth++){
    if(span.first>key||span.last<key)return null;
    const node=await block(span.ref,useFrame);
    if(node.kind!=="index"){assert.equal(span.first,key);assert.equal(span.last,key);return node;}
    assert.equal(node.tree,tree);assert.ok(node.children.length>0&&node.children.length<=64);
    assert.equal(node.children[0].first,span.first);assert.equal(node.children.at(-1).last,span.last);
    span=node.children.find(s=>s.first<=key&&key<=s.last);
  }
  return null;
}
const segment=channel.genre_routes["k-pop"];assert.ok(segment,"K-pop route");
const counts={};
for(const section of ["artists","albums","singles_eps","tracks"]){
  const route="genre/"+segment+"/"+section;
  const h=await find(root.directory,route,"routes");
  assert.ok(h&&h.kind==="route"&&h.route===route&&h.rows>20,"K-pop "+section+" must be populated");
  assert.equal(h.page_count,Math.ceil(h.rows/50));
  const first=await find(h.pages,0,"pages");assert.equal(first.route,route);assert.equal(first.page,0);
  assert.equal(first.rows.length,Math.min(50,h.rows));assert.ok(first.rows.every(r=>r.identity?.id));
  if(h.page_count>1){const second=await find(h.pages,1,"pages");assert.equal(second.page,1);assert.equal(second.route,route);assert.ok(second.rows.length>0);}
  counts[section]=h.rows;
}
console.log("ARIA_GATEWAY_KPOP_COUNTS "+JSON.stringify(counts));
if(expected?.tracks){
  const actual={};
  for(const [label,want] of Object.entries(expected.tracks)){
    const seg=channel.genre_routes[label];assert.ok(seg,label+" route");
    const route="genre/"+seg+"/tracks", h=await find(root.directory,route,"routes",true);
    assert.ok(h&&h.kind==="route"&&h.route===route);
    assert.equal(h.rows,want);assert.equal(h.page_count,Math.ceil(want/50));
    const p0=await find(h.pages,0,"pages",true),p1=await find(h.pages,1,"pages",true);
    for(const [page,n] of [[p0,0],[p1,1]]){assert.equal(page.route,route);assert.equal(page.page,n);assert.equal(page.rows.length,50);assert.ok(page.rows.every(r=>r.identity?.id));}
    if(expected.metal_evidence?.includes(label)){
      const kinds=new Set(p0.rows.map(r=>r.evidence));
      assert.ok(kinds.has("musicbrainz_signed_community_tag")&&kinds.has("inferred_from_signed_artist_tag"),label+" distinct direct and inferred evidence");
    }
    actual[label]=h.rows;
  }
  console.log("ARIA_GATEWAY_REVISION_TRACKS "+JSON.stringify(actual));
}
const pack=Object.values(fam.packs)[0];const end=Math.min(pack.size-1,49);
const response=await call("/v1/assets/"+pack.id,{headers:{...auth,Range:"bytes=0-"+end}});assert.equal(response.status,206);assert.equal(response.headers.get("Content-Range"),"bytes 0-"+end+"/"+pack.size);assert.equal((await response.arrayBuffer()).byteLength,end+1);
const forbidden=await call("/v1/assets/"+pack.id,{headers:auth});assert.equal(forbidden.status,416);
const refreshAuth={Authorization:"Bearer "+refresh_token};
assert.equal((await call("/v1/channel",{headers:refreshAuth})).status,401);
const refreshed=await call("/v1/refresh",{method:"POST",headers:refreshAuth});assert.equal(refreshed.status,200);
const renewed=await refreshed.json();assert.match(renewed.token,/^aria_s1\./);assert.match(renewed.refresh_token,/^aria_r1\./);
console.log("ARIA_GATEWAY_PERSISTENT_LOGIN_VERIFIED refresh_days=365");
console.log("ARIA_GATEWAY_LIVE_VERIFIED sequence="+channel.sequence+" strict_range="+(end+1)+" origin="+origin.origin);
