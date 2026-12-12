# Publishing MyFlix (myflixt.com) with Cloudflare Tunnel

Dec 2, 2026 · @Thirumaal

## Overview

www.myflixt.com is live: a Cloudflare Tunnel running inside the Kubernetes cluster now serves the MyFlix frontend to the public internet. No router port forwarding, public IP or certificate management is needed.

- **Domain:** myflixt.com, registered and managed in Cloudflare
- **Origin:** `frontend-ui` service in the `myflix` namespace (NodePort service, port 80:31911)
- **Cost:** Cloudflare Tunnel, DNS and HTTPS are free; the only recurring cost is the yearly domain renewal

## Architecture

&#91;embedded content: request flow · 4 hops, cloudflared inside the cluster\]

A visitor's request goes to Cloudflare, which passes it down the tunnel opened by the cloudflared pods to the frontend-ui service.

## Setup steps

The domain is registered with Cloudflare, so DNS is already in place and no nameserver change is needed.

1. In the Cloudflare dashboard, confirm `myflixt.com` shows as Active.
2. Go to **Zero Trust > Networks > Tunnels > Create a tunnel**, choose Cloudflared, name it `myflix`, and copy the tunnel token.
3. Store the token as a Kubernetes secret:

```bash
kubectl create namespace cloudflared
kubectl -n cloudflared create secret generic tunnel-token --from-literal=token=<YOUR_TOKEN>
```

4. Deploy cloudflared with two replicas:

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: cloudflared
  namespace: cloudflared
spec:
  replicas: 2
  selector:
    matchLabels: {app: cloudflared}
  template:
    metadata:
      labels: {app: cloudflared}
    spec:
      containers:
      - name: cloudflared
        image: cloudflare/cloudflared:latest
        args: ["tunnel", "--no-autoupdate", "run"]
        env:
        - name: TUNNEL_TOKEN
          valueFrom:
            secretKeyRef: {name: tunnel-token, key: token}
```

5. Check the pods registered with Cloudflare: `kubectl -n cloudflared logs deploy/cloudflared` should show "Registered tunnel connection", and the tunnel shows Healthy in the dashboard.
6. Add public hostnames in the tunnel's **Public Hostname** tab (next section).

## Hostname mapping

Use the service port (80), not the NodePort (31911): the in-cluster DNS name only answers on the service port, and a `:31911` origin returns a 502.

| Public hostname | Origin service | Status |
| --- | --- | --- |
| www.myflixt.com | `http://frontend-ui.myflix.svc.cluster.local:80` | Live |
| myflixt.com | `http://frontend-ui.myflix.svc.cluster.local:80` | To add |
| api.myflixt.com | gateway or API service (name and port to confirm with `kubectl get svc -n myflix`) | To add |

If cloudflared runs outside the cluster (directly on the Ubuntu server), cluster DNS names do not resolve; use `http://localhost:31911` or the server IP with the NodePort instead.

## Verification and troubleshooting

The site works when `https://www.myflixt.com` loads and the cloudflared logs show registered connections.

```bash
kubectl -n cloudflared logs deploy/cloudflared
curl -I https://www.myflixt.com
```

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| 502 Bad Gateway | Origin uses the NodePort (31911) instead of service port 80, or the service name or namespace is wrong | Set the origin to `http://frontend-ui.myflix.svc.cluster.local:80` |
| Hostname will not save | A DNS record for that name already exists | Delete the old record, then save the hostname |
| Tunnel shows Down | Bad token or cloudflared pods not running | Check the secret and `kubectl -n cloudflared get pods` |
| `stream N canceled by remote with error code 0` on `/api/media/stream` | The browser closed a video request, usually when seeking or pausing | Harmless; ignore unless playback actually fails |

If playback fails or seeking is slow, check that the stream handler supports `Range` requests and returns `206 Partial Content`, and look at ingress or proxy timeouts.

## Cost, limits and video

The tunnel setup costs nothing on Cloudflare's side; the main caveat is video, not price.

- **Free:** Cloudflare Tunnel (no bandwidth metering), DNS, proxy and HTTPS certificates on the Free plan. Zero Trust is free for up to 50 users.
- **Paid:** the yearly renewal of myflixt.com at Cloudflare's at-cost .com price (roughly $10-11; check the dashboard for the exact figure).
- **Terms risk:** Cloudflare's terms restrict serving large video through the proxy on the free plan. Cloudflare does not bill extra for it, but may throttle or warn if heavy streaming continues. Fine for testing and a few users.
- **Plan for growth:** keep the web app and API on the tunnel, and serve video files from S3 + CloudFront (signed URLs) or Cloudflare R2, which has no egress fees.

Plans and prices change; confirm current terms at cloudflare.com/plans.

## Security notes

The main exposure is the stream token in the URL, so move it out of the query string and keep admin tools off the public hostnames.

- **Token in the URL:** `/api/media/stream` takes a JWT as `?token=...`. It ends up in cloudflared logs, browser history and any proxy logs. Use short-lived stream tokens (minutes, not a day), prefer a cookie or `Authorization` header where the player allows it, and rotate the JWT signing secret if a token was shared.
- **Expose only the app:** publish the frontend and API hostnames only. Keep Grafana, dashboards, databases and the Kubernetes API off the tunnel.
- **Protect anything private:** put admin pages behind Cloudflare Access (free for up to 50 users).
- **Secrets:** keep the tunnel token only in the Kubernetes secret; if it leaks, delete the tunnel in Cloudflare and create a new one.
- **Availability:** run at least 2 cloudflared replicas, and set resource limits on the app pods.

## Next steps

- [ ] Add `myflixt.com` (bare domain) as a public hostname pointing to `frontend-ui`
- [ ] Run `kubectl get svc -n myflix` and map `api.myflixt.com` to the gateway or API service
- [ ] Update frontend and API base URLs and CORS settings from internal addresses to `https://api.myflixt.com`
- [ ] Switch stream tokens to short-lived tokens
- [ ] Move video delivery to S3 + CloudFront or R2 before traffic grows
- [ ] Put admin pages behind Cloudflare Access
