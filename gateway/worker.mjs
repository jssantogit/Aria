// Private metadata-only gateway. No GitHub credential is ever returned.
const API="https://api.github.com/repos/jssantogit/Aria-Index";
const CHANNEL=API+"/contents/channels/catalog-v2.json";
const MAX_ENVELOPE=4*1024*1024, MAX_PAYLOAD=2*1024*1024, MAX_ROOT=4*1024*1024;
const MAX_PACK=1_000_000_000, MAX_BLOCK=1024*1024, SESSION_SECONDS=7*86400, REFRESH_SECONDS=365*86400;
const DOMAIN={login:"aria-index/login/v1\0",session:"aria-index/session/v1\0",refresh:"aria-index/refresh/v1\0"};
const enc=new TextEncoder(),dec=new TextDecoder("utf-8",{fatal:true});
const noStore={"Cache-Control":"no-store, private","X-Content-Type-Options":"nosniff"};
const json=(status,data)=>new Response(JSON.stringify(data),{status,headers:{...noStore,"Content-Type":"application/json"}});
const failure=(status,error)=>json(status,{error});
// Framing carries an exact signed byte sequence as bounded JSON, avoiding
// consumer-side HTTP range/encoding quirks. Do not spread multi-MiB arrays.
function encodeBase64(bytes){let raw="";for(let i=0;i<bytes.length;i+=16384)raw+=String.fromCharCode(...bytes.subarray(i,i+16384));return btoa(raw);}
const b64u=bytes=>btoa(String.fromCharCode(...bytes)).replace(/\+/g,"-").replace(/\//g,"_").replace(/=+$/,"");
function unb64u(s){if(typeof s!=="string"||!s||!/^[A-Za-z0-9_-]+$/.test(s))throw Error("encoding");const raw=atob(s.replace(/-/g,"+").replace(/_/g,"/"));return Uint8Array.from(raw,c=>c.charCodeAt(0));}
function b64(s){if(typeof s!=="string"||!s||!/^[A-Za-z0-9+/]+={0,2}$/.test(s))throw Error("encoding");return Uint8Array.from(atob(s),c=>c.charCodeAt(0));}
function hex(s){if(typeof s!=="string"||!(/^[a-fA-F0-9]{64}$/).test(s))throw Error("key");return Uint8Array.from(s.match(/../g),x=>parseInt(x,16));}
const isInt=(x,min,max)=>Number.isSafeInteger(x)&&x>=min&&x<=max;
async function hmacKey(env){return crypto.subtle.importKey("raw",hex(env.ARIA_INDEX_SESSION_KEY),{name:"HMAC",hash:"SHA-256"},false,["sign","verify"]);}
async function sign(key,text){return new Uint8Array(await crypto.subtle.sign("HMAC",key,enc.encode(text)));}
async function verify(key,text,signature){return signature.length===32&&await crypto.subtle.verify("HMAC",key,signature,enc.encode(text));}
function loginText(username,password){return DOMAIN.login+username+"\0"+password;}
async function bodyBytes(response,cap){
    const h=response.headers.get("Content-Length");
    if(h!==null&&(!/^\d+$/.test(h)||Number(h)>cap))throw Error("body size");
    const reader=response.body?.getReader();if(!reader)throw Error("body");
    const chunks=[];let total=0;
    try{for(;;){const {done,value}=await reader.read();if(done)break;total+=value.length;if(total>cap){await reader.cancel();throw Error("body size");}chunks.push(value);}}
    finally{reader.releaseLock();}
    if(!total||(h!==null&&Number(h)!==total))throw Error("body length");
    const out=new Uint8Array(total);let at=0;for(const part of chunks){out.set(part,at);at+=part.length;}return out;
}
function derToRaw(sig){
    // P-256 OpenSSL DER. Strict two positive, minimally encoded ASN.1 integers.
    if(sig.length<8||sig.length>72||sig[0]!==0x30||sig[1]!==sig.length-2)throw Error("signature");
    const raw=new Uint8Array(64);let p=2;
    for(let j=0;j<2;j++){
        if(sig[p++]!==2)throw Error("signature");
        const n=sig[p++];if(n<1||n>33||p+n>sig.length)throw Error("signature");
        let v=sig.subarray(p,p+n);p+=n;
        if((v[0]&128)||(v.length>1&&v[0]===0&&!(v[1]&128)))throw Error("signature");
        if(v[0]===0)v=v.subarray(1);
        if(!v.length||v.length>32)throw Error("signature");
        raw.set(v,j*32+32-v.length);
    }
    if(p!==sig.length)throw Error("signature");return raw;
}
async function parseChannel(bytes,publicKey){
    if(bytes.length>MAX_ENVELOPE)throw Error("channel");
    const env=JSON.parse(dec.decode(bytes));
    if(Object.keys(env).sort().join(",")!=="payload,signature")throw Error("channel");
    const data=b64(env.payload),signature=derToRaw(b64(env.signature));
    if(data.length<1||data.length>MAX_PAYLOAD)throw Error("channel");
    const key=await crypto.subtle.importKey("spki",b64(publicKey),{name:"ECDSA",namedCurve:"P-256"},false,["verify"]);
    if(!await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"},key,signature,data))throw Error("channel signature");
    const p=JSON.parse(dec.decode(data));
    if(p.schema!==2||p.scope!=="aria_static_channel_v2"||!isInt(p.sequence,1,Number.MAX_SAFE_INTEGER)||
        !/^[a-f0-9]{64}$/.test(p.generation)||Object.keys(p.families??{}).sort().join(",")!=="catalog,entities,genre,lookup")throw Error("channel fields");
    const assets=new Map();
    const pin=(value,limit,kind)=>{
        if(!value||!isInt(value.id,1,Number.MAX_SAFE_INTEGER)||!isInt(value.size,1,limit)||assets.has(value.id))throw Error("pin");
        assets.set(value.id,{size:value.size,kind});
    };
    for(const f of Object.values(p.families)){
        if(!/^[a-f0-9]{64}$/.test(f.root_sha256))throw Error("root");
        pin(f.root,MAX_ROOT,"small");pin(f.signature,80,"small");
        const packs=Object.entries(f.packs??{});if(!isInt(packs.length,1,995))throw Error("packs");
        for(const [name,v] of packs){if(!/^catalog-pack-[0-9]{5}\.bin$/.test(name))throw Error("pack");pin(v,MAX_PACK,"pack");}
    }
    return {bytes,sequence:p.sequence,assets};
}
const ghHeaders=(env,accept)=>({Authorization:"Bearer "+env.ARIA_INDEX_GATEWAY_READ_TOKEN,Accept:accept,"Accept-Encoding":"identity","X-GitHub-Api-Version":"2022-11-28","User-Agent":"Aria-Index-Gateway"});
function validRepoToken(env){return /^github_pat_[A-Za-z0-9_]{19,245}$/.test(env.ARIA_INDEX_GATEWAY_READ_TOKEN??"");}
let active=null,previous=null,channelInFlight=null;
async function getChannel(env,fetcher,now,force=false){
    if(!validRepoToken(env))throw Error("repository access");
    if(!force&&active&&active.publicKey===env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64&&now-active.checked<60)return active;
    if(channelInFlight)return channelInFlight;
    channelInFlight=(async()=>{
        const r=await fetcher(CHANNEL,{headers:ghHeaders(env,"application/vnd.github.raw+json"),redirect:"manual"});
        if(r.status!==200){await r.body?.cancel();throw Error("channel upstream");}
        const parsed=await parseChannel(await bodyBytes(r,MAX_ENVELOPE),env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64);
        if(active?.publicKey===env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64&&parsed.sequence<active.sequence)throw Error("downgrade");
        if(active?.publicKey===env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64&&parsed.sequence>active.sequence)previous={...active,expires:now+86400};
        active={...parsed,publicKey:env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64,checked:now};return active;
    })();
    try{return await channelInFlight;}finally{channelInFlight=null;}
}
function rangeOf(header,size){
    const m=/^bytes=([0-9]{1,10})-([0-9]{1,10})$/.exec(header??"");if(!m)return null;
    const start=Number(m[1]),end=Number(m[2]);
    return isInt(start,0,size-1)&&isInt(end,start,size-1)&&end-start+1<=MAX_BLOCK?{start,end,length:end-start+1}:null;
}
function allowedRedirect(url){
    try{const u=new URL(url);return u.protocol==="https:"&&!u.username&&!u.password&&!u.hash&&!u.port&&
        ["release-assets.githubusercontent.com","objects.githubusercontent.com"].includes(u.hostname);}catch{return false;}
}
async function fetchAsset(id,pin,range,env,fetcher){
    let url=API+"/releases/assets/"+id;
    for(let hop=0;hop<=3;hop++){
        const headers=hop===0?ghHeaders(env,"application/octet-stream"):{Accept:"application/octet-stream","Accept-Encoding":"identity","User-Agent":"Aria-Index-Gateway"};
        if(range)headers.Range="bytes="+range.start+"-"+range.end;
        const r=await fetcher(url,{headers,redirect:"manual"});
        if([301,302,303,307,308].includes(r.status)){
            const next=r.headers.get("Location");await r.body?.cancel();
            if(!allowedRedirect(next))return failure(502,"unavailable");
            url=next;continue;
        }
        const expected=range?range.length:pin.size;
        const encoding=r.headers.get("Content-Encoding");
        const contentRange=range?"bytes "+range.start+"-"+range.end+"/"+pin.size:null;
        if(r.status!==(range?206:200)||(encoding&&encoding.toLowerCase()!=="identity")||
            (range&&r.headers.get("Content-Range")!==contentRange)){
            await r.body?.cancel();return failure(502,"unavailable");
        }
        const data=await bodyBytes(r,expected);
        if(data.length!==expected)return failure(502,"unavailable");
        return new Response(data,{status:range?206:200,headers:{...noStore,"Content-Type":"application/octet-stream","Content-Length":String(expected),...(range?{"Content-Range":contentRange,"Accept-Ranges":"bytes"}:{})}});
    }
    return failure(502,"unavailable");
}
async function mintToken(key,now,refresh){
    const lifetime=refresh?REFRESH_SECONDS:SESSION_SECONDS,domain=refresh?DOMAIN.refresh:DOMAIN.session;
    const payload=b64u(enc.encode(JSON.stringify({sub:"owner",iat:now,exp:now+lifetime,nonce:b64u(crypto.getRandomValues(new Uint8Array(16)))})));
    const sig=b64u(await sign(key,domain+payload));
    return {token:(refresh?"aria_r1.":"aria_s1.")+payload+"."+sig,expires_at:now+lifetime};
}
async function mint(key,now){
    const access=await mintToken(key,now,false),refresh=await mintToken(key,now,true);
    return {...access,refresh_token:refresh.token,refresh_expires_at:refresh.expires_at};
}
async function authorized(request,key,now,refresh=false){
    const auth=request.headers.get("Authorization")??"";
    const pattern=refresh?/^Bearer aria_r1\.([A-Za-z0-9_-]{1,300})\.([A-Za-z0-9_-]{43})$/:/^Bearer aria_s1\.([A-Za-z0-9_-]{1,300})\.([A-Za-z0-9_-]{43})$/;
    const m=pattern.exec(auth);if(!m)return false;
    const domain=refresh?DOMAIN.refresh:DOMAIN.session,lifetime=refresh?REFRESH_SECONDS:SESSION_SECONDS;
    try{
        if(!await verify(key,domain+m[1],unb64u(m[2])))return false;
        const p=JSON.parse(dec.decode(unb64u(m[1])));
        return p.sub==="owner"&&isInt(p.iat,0,now+30)&&isInt(p.exp,now+1,p.iat+lifetime)&&typeof p.nonce==="string"&&p.nonce.length===22;
    }catch{return false;}
}
export function createHandler(fetcher=fetch,clock=()=>Math.floor(Date.now()/1000)){
    return async(request,env)=>{
        try{
            const u=new URL(request.url),p=u.pathname,now=clock();
            if(u.search||u.hash)return failure(404,"not_found");
            if(p==="/healthz"&&request.method==="GET")return json(200,{status:"ok",framed_metadata:1});
            if(!env.LOGIN_RATE||!env.READ_RATE)return failure(503,"unavailable");
            const key=await hmacKey(env);
            if(p==="/v1/login"&&request.method==="POST"){
                const ip=request.headers.get("CF-Connecting-IP")??"unknown";
                if(!(await env.LOGIN_RATE.limit({key:"ip:"+ip})).success||!(await env.LOGIN_RATE.limit({key:"owner"})).success)return failure(429,"retry_later");
                if(request.headers.get("Content-Type")?.split(";")[0]!=="application/json")return failure(415,"invalid_request");
                let input;try{input=JSON.parse(dec.decode(await bodyBytes(request,4096)));}catch{return failure(400,"invalid_request");}
                if(typeof input?.username!=="string"||typeof input.password!=="string"||
                   input.username.length<1||input.username.length>128||input.password.length<1||input.password.length>512||
                   input.username.includes("\0")||input.password.includes("\0"))return failure(401,"invalid_login");
                if(!await verify(key,loginText(input.username,input.password),hex(env.ARIA_INDEX_LOGIN_VERIFIER)))return failure(401,"invalid_login");
                // Authentication succeeds only when the private signed catalog is actually reachable.
                await getChannel(env,fetcher,now);
                return json(200,await mint(key,now));
            }
            if(p==="/v1/refresh"&&request.method==="POST"){
                if(!await authorized(request,key,now,true))return failure(401,"login_required");
                if(!(await env.READ_RATE.limit({key:"owner"})).success)return failure(429,"retry_later");
                return json(200,await mint(key,now));
            }
            if(!await authorized(request,key,now))return failure(401,"login_required");
            if(!(await env.READ_RATE.limit({key:"owner"})).success)return failure(429,"retry_later");
            if(request.method!=="GET")return failure(405,"method_not_allowed");
            if(p==="/v1/channel"){
                const ch=await getChannel(env,fetcher,now);
                return new Response(ch.bytes,{headers:{...noStore,"Content-Type":"application/json","Content-Length":String(ch.bytes.length)}});
            }
            const frame=/^\/v1\/frame\/([1-9][0-9]{0,15})\/([0-9]{1,10})\/([1-9][0-9]{0,7})$/.exec(p);
            const match=frame??/^\/v1\/assets\/([1-9][0-9]{0,15})$/.exec(p);if(!match)return failure(404,"not_found");
            const id=Number(match[1]);if(!isInt(id,1,Number.MAX_SAFE_INTEGER))return failure(404,"not_found");
            const ch=await getChannel(env,fetcher,now);
            let pin=ch.assets.get(id);
            if(!pin&&previous?.publicKey===env.ARIA_MB_INDEX_PUBLIC_KEY_BASE64&&previous.expires>now)pin=previous.assets.get(id);
            if(!pin)return failure(410,"channel_changed");
            const header=request.headers.get("Range");
            if(frame){
                const offset=Number(frame[2]),length=Number(frame[3]);
                if(header||!isInt(offset,0,pin.size-1)||!isInt(length,1,pin.kind==="pack"?MAX_BLOCK:MAX_ROOT)||offset>pin.size-length)return failure(416,"range_required");
                if(pin.kind==="small"&&(offset!==0||length!==pin.size))return failure(416,"range_required");
                const strict=pin.kind==="pack"?{start:offset,end:offset+length-1,length}:null;
                // The upstream still requires HTTP 206 and exact Content-Range for pack blocks.
                const upstream=await fetchAsset(id,pin,strict,env,fetcher);
                if(upstream.status!==(strict?206:200))return upstream;
                const raw=await bodyBytes(upstream,length);
                if(raw.length!==length)return failure(502,"unavailable");
                return json(200,{schema:1,id,offset,length,total:pin.size,data:encodeBase64(raw)});
            }
            const range=pin.kind==="pack"?rangeOf(header,pin.size):null;
            if((pin.kind==="pack"&&!range)||(pin.kind==="small"&&header))return failure(416,"range_required");
            return await fetchAsset(id,pin,range,env,fetcher);
        }catch{return failure(503,"unavailable");}
    };
}
export default {fetch:createHandler()};
