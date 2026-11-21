# Cloudflare Staging Worker Rollback Runbook

**Service:** `vox-diagnostics-staging`  
**Target:** Instant rollback or complete teardown of the staging Cloudflare Worker.  
**Safety Scope:** Affects ONLY `vox-diagnostics-staging`. Production `vox-diagnostics` remains 100% untouched.

---

## 1. Quick Reversion (Rollback to Previous Version)

If an issue is detected during ChatGPT testing, rollback instantly to the previous deployment revision:

```bash
cd c:\Dev\SmartTube\services\vox-diagnostics
npx wrangler rollback --config wrangler.staging.jsonc
```

## 2. Complete Staging Teardown (Delete Worker)

To immediately remove the staging worker from Cloudflare edge network:

```bash
cd c:\Dev\SmartTube\services\vox-diagnostics
npx wrangler delete --config wrangler.staging.jsonc
```

## 3. Post-Rollback Health Verification

Verify that the staging endpoint is no longer responding or has reverted:

```bash
curl -I https://vox-diagnostics-staging.<your-subdomain>.workers.dev/health
# Expected: 404 Not Found (if deleted) or 200 OK (if rolled back to healthy revision)
```
