import {test} from "node:test";
import assert from "node:assert/strict";
import {createHmac,generateKeyPairSync,sign,randomBytes} from "node:crypto";
import {createHandler} from "./worker.mjs";

test("owner login, signed channel, scoped ranges, redirects strip credentials, expiration",async()=>{
  let now=1800000000, upstreamMode="normal";
  const {privateKey,publicKey}=generateKeyPairSync("ec",{namedCurve:"prime256v1"});
  const key=randomBytes(32).toString("hex"),username="test-owner",password="test-independent-password-9851";
  const env={ARIA_INDEX_SESSION_KEY:key,
    ARIA_INDEX_LOGIN_VERIFIER:createHmac("sha256",Buffer.from(key,"hex")).update("aria-index/login/v1\0"+username+"\0"+password).digest("hex"),
    ARIA_MB_INDEX_PUBLIC_KEY_BASE64:publicKey.export({type:"spki",format:"der"}).toString("base64"),
    ARIA_INDEX_GATEWAY_READ_TOKEN:"github_pat_example_token_for_fixture_only_1234567890",
    LOGIN_RATE:{limit:async()=>({success:true})},READ_RATE:{limit:async()=>({success:true})}};
  const families={};let id=100;
  for(const f of ["catalog","entities","genre","lookup"]){
    families[f]={root:{id:id++,size:3},signature:{id:id++,size:10},root_sha256:"b".repeat(64),
      packs:{"catalog-pack-00000.bin":{id:id++,size:100}}};
  }
  const data=Buffer.from(JSON.stringify({schema:2,scope:"aria_static_channel_v2",sequence:2,generation:"a".repeat(64),families,genre_routes:{}}));
  const envelope=Buffer.from(JSON.stringify({payload:data.toString("base64"),signature:sign("sha256",data,privateKey).toString("base64")}));
  let calls=[];
  const fetcher=async(url,opts)=>{
    calls.push({url,headers:opts.headers});
    if(url.endsWith("/contents/channels/catalog-v2.json"))return new Response(envelope);
    if(url.endsWith("/releases/assets/102"))return new Response(null,{status:302,headers:{Location:upstreamMode==="bad_host"?"https://evil.invalid/steal":"https://release-assets.githubusercontent.com/asset"}});
    if(url==="https://release-assets.githubusercontent.com/asset"){
      assert.equal(opts.headers.Authorization,undefined);
      assert.equal(opts.headers.Range,"bytes=0-9");
      return new Response(new Uint8Array(10),{status:upstreamMode==="bad_status"?200:206,headers:{"Content-Range":"bytes 0-9/100","Content-Length":"10"}});
    }
    if(url.endsWith("/releases/assets/100"))return new Response(new Uint8Array([1,2,3]),{headers:{"Content-Length":"3"}});
    throw Error("unexpected upstream");
  };
  const h=createHandler(fetcher,()=>now);
  const req=(path,method="GET",headers={},body)=>h(new Request("https://gateway.invalid"+path,{method,headers,...(body?{body:JSON.stringify(body)}:{})}),env);
  assert.equal((await req("/v1/channel")).status,401);
  assert.equal(calls.length,0);
  assert.equal((await req("/v1/login","POST",{"Content-Type":"application/json"},{username,password:"wrong"})).status,401);
  assert.equal(calls.length,0);
  const login=await req("/v1/login","POST",{"Content-Type":"application/json"},{username,password});
  assert.equal(login.status,200);
  const session=await login.json();assert.match(session.token,/^aria_s1\./);assert.match(session.refresh_token,/^aria_r1\./);assert.equal(Object.keys(session).sort().join(","),"expires_at,refresh_expires_at,refresh_token,token");
  const auth={Authorization:"Bearer "+session.token};
  assert.equal((await req("/v1/channel","GET",auth)).status,200);
  assert.equal((await req("/v1/assets/100","GET",auth)).status,200);
  assert.equal((await req("/v1/assets/999","GET",auth)).status,410);
  assert.equal((await req("/v1/assets/102","GET",auth)).status,416);
  const block=await req("/v1/assets/102","GET",{...auth,Range:"bytes=0-9"});
  assert.equal(block.status,206);assert.equal(block.headers.get("Content-Range"),"bytes 0-9/100");
  assert.equal((await block.arrayBuffer()).byteLength,10);
  const frame=await req("/v1/frame/102/0/10","GET",auth);
  assert.equal(frame.status,200);assert.deepEqual(await frame.json(),{schema:1,id:102,offset:0,length:10,total:100,data:Buffer.alloc(10).toString("base64")});
  const rootFrame=await req("/v1/frame/100/0/3","GET",auth);
  assert.equal(rootFrame.status,200);assert.deepEqual(await rootFrame.json(),{schema:1,id:100,offset:0,length:3,total:3,data:"AQID"});
  assert.equal((await req("/v1/frame/100/1/2","GET",auth)).status,416);
  assert.equal((await req("/v1/frame/102/0/101","GET",auth)).status,416);
  assert.equal((await req("/v1/frame/102/0/10")).status,401);
  assert.equal((await req("/v1/frame/999/0/10","GET",auth)).status,410);
  assert.equal((await req("/v1/frame/102/0/10","GET",{...auth,Range:"bytes=0-9"})).status,416);
  assert.equal(calls[0].headers.Authorization,"Bearer "+env.ARIA_INDEX_GATEWAY_READ_TOKEN);
  assert.equal((await req("/v1/assets/102?url=https://evil.invalid","GET",auth)).status,404);
  upstreamMode="bad_host";assert.equal((await req("/v1/assets/102","GET",{...auth,Range:"bytes=0-9"})).status,502);
  upstreamMode="bad_status";assert.equal((await req("/v1/assets/102","GET",{...auth,Range:"bytes=0-9"})).status,502);
  assert.equal((await req("/v1/frame/102/0/10","GET",auth)).status,502);
  const refreshAuth={Authorization:"Bearer "+session.refresh_token};
  assert.equal((await req("/v1/refresh","POST",auth)).status,401);
  assert.equal((await req("/v1/channel","GET",refreshAuth)).status,401);
  now=session.expires_at;assert.equal((await req("/v1/channel","GET",auth)).status,401);
  const refresh=await req("/v1/refresh","POST",refreshAuth);assert.equal(refresh.status,200);
  const renewed=await refresh.json();assert.match(renewed.token,/^aria_s1\./);assert.ok(renewed.refresh_expires_at>session.refresh_expires_at);
  now=session.refresh_expires_at;assert.equal((await req("/v1/refresh","POST",refreshAuth)).status,401);
  env.LOGIN_RATE.limit=async()=>({success:false});
  assert.equal((await req("/v1/login","POST",{"Content-Type":"application/json"},{username,password})).status,429);
});
