# Aria Index private gateway

This Worker authenticates one independent owner account and proxies only the active signed Aria Index channel and its exact release asset IDs. The private GitHub repository remains the source of truth. It does not expose audio, a generic GitHub proxy, repository credentials, unsigned range responses, or a public catalog. The app must continue verifying the public trust anchor, root, block digest and exact range.

## One-time setup on a Windows PC already authenticated to Wrangler

Run `wrangler whoami` first. From this private checkout, run:

    powershell -File .\gateway\setup-deploy.ps1

For a Termux/Linux setup with Wrangler already logged in, run `bash gateway/setup-deploy.sh` instead. It asks for the same inputs without echoing secrets.

Node and npx are required on Windows. If GitHub CLI is available, the script reads the existing **public** `ARIA_MB_INDEX_PUBLIC_KEY_BASE64` Actions variable; otherwise paste that public key value from GitHub settings. For other prompts:
- Create one fine-grained read token for **Aria-Index** with Contents: Read only. Do not use a publish/write token.
- Pick an independent username and a long unique password (prefer a randomly generated password of at least 20 characters).
- The script generates the random 256-bit session key and a keyed password verifier automatically. It sends only the verifier/key and authorized read token to Workers secrets, never commits them, and removes its temporary file. Save your independent login in your password manager.

The script uses the authenticated Wrangler CLI, deploys on the free Workers plan, and verifies a denied anonymous request, a successful owner login, signed channel metadata, exact small asset and HTTP 206 block range. Send only the resulting public gateway URL to the app developer. A public login endpoint does not make the catalog public.

For subsequent code-only deployments, run `npx --yes wrangler@4.157.0 deploy --config gateway/wrangler.jsonc` from the repository root. The code fails closed without the server secrets. Re-running the initial setup rotates the session key and logs out existing sessions. The account must be a free-plan Workers account; don't upgrade the plan just for this project.

## Security boundary

- Owner password is verified by a server-side keyed HMAC with a high-entropy key, rate limiting and TLS; the owner should use a strong random password. Seven-day access sessions are renewed with a dedicated encrypted 365-day refresh credential, including after idle periods where the access token expired. The refresh credential is restricted to renewal, never authorizes catalog reads, and renews on use. No password or GitHub bearer is retained by the app. A clean uninstall, deliberate sign-out, credential revocation or a year without renewal requires login again.
- The Worker verifies the signed channel with the independent P-256 key, only uses its pinned root/signature/pack IDs, rejects full pack requests, bounds blocks at 1 MiB, and strips the Github credential at CDN redirects. No cache shared with unauthenticated users.
- Users cannot register accounts in this single-owner deployment. Reinstalling the app requires only its independent username/password, not a GitHub token.
- Rotate the owner login/session key or read token using the one-time script when necessary. No secret must be added to app build settings.
