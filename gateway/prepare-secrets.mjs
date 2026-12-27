import {createHmac} from "node:crypto";
import {writeFileSync} from "node:fs";
const required=["ARIA_INDEX_GATEWAY_READ_TOKEN","ARIA_INDEX_LOGIN_USERNAME","ARIA_INDEX_LOGIN_PASSWORD","ARIA_INDEX_SESSION_KEY","ARIA_MB_INDEX_PUBLIC_KEY_BASE64"];
for(const name of required)if(!process.env[name])throw Error("missing "+name);
const {ARIA_INDEX_GATEWAY_READ_TOKEN,ARIA_INDEX_LOGIN_USERNAME,ARIA_INDEX_LOGIN_PASSWORD,ARIA_MB_INDEX_PUBLIC_KEY_BASE64}=process.env;
const ARIA_INDEX_SESSION_KEY=process.env.ARIA_INDEX_SESSION_KEY.trim();
if(!/^github_pat_[A-Za-z0-9_]{19,245}$/.test(ARIA_INDEX_GATEWAY_READ_TOKEN))throw Error("read-only fine-grained GitHub token required");
if(!/^[a-fA-F0-9]{64}$/.test(ARIA_INDEX_SESSION_KEY))throw Error("session key must be 64 hex characters");
if(ARIA_INDEX_LOGIN_USERNAME.length<1||ARIA_INDEX_LOGIN_USERNAME.length>128||ARIA_INDEX_LOGIN_USERNAME.includes("\0")||
   ARIA_INDEX_LOGIN_PASSWORD.length<16||ARIA_INDEX_LOGIN_PASSWORD.length>512||ARIA_INDEX_LOGIN_PASSWORD.includes("\0"))throw Error("login password must be unique and at least 16 characters");
const verifier=createHmac("sha256",Buffer.from(ARIA_INDEX_SESSION_KEY,"hex")).update("aria-index/login/v1\0"+ARIA_INDEX_LOGIN_USERNAME+"\0"+ARIA_INDEX_LOGIN_PASSWORD).digest("hex");
writeFileSync(process.argv[2],JSON.stringify({ARIA_INDEX_GATEWAY_READ_TOKEN,ARIA_INDEX_SESSION_KEY,ARIA_INDEX_LOGIN_VERIFIER:verifier,ARIA_MB_INDEX_PUBLIC_KEY_BASE64}),{mode:0o600});
