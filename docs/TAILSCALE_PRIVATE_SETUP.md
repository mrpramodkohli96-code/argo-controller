# Private Network Setup with Tailscale (No Public URL, No Credit Card)

Use **Tailscale** to connect your **Argo PC app** and **Android Agent / Admin apps** over both **Wi-Fi and 4G/5G** with:
- **Zero public URL** (no `*.trycloudflare.com` or open router ports)
- **No credit card required** (free personal plan up to 100 devices)
- **End-to-end encrypted WireGuard** directly between your own devices

---

## 1. Install Tailscale on Your Windows PC
1. Open PowerShell and run:
   ```powershell
   winget install --id Tailscale.Tailscale --exact
   ```
   *(Or download from [tailscale.com/download](https://tailscale.com/download).)*
2. Open **Tailscale** from the system tray and sign in (Google, GitHub, Microsoft, etc.).
3. Get your PC's private Tailscale IP (`100.x.y.z`):
   ```powershell
   & "C:\Program Files\Tailscale\tailscale.exe" ip -4
   ```
   Example: `100.87.129.52`

---

## 2. Configure Argo PC App for Private Mode
1. Open **Argo** on Windows → **Settings**.
2. Turn **OFF** **Auto Cloudflare Tunnel** (`auto_tunnel = false`).
3. Set **Server / Public URL** to:
   ```text
   http://<YOUR-TAILSCALE-IP>:8765
   ```
   Example: `http://100.87.129.52:8765`
4. Click **Save**.
   - The top bar pill will show **`● Tailscale Private`**.
   - Settings will show **`Tunnel Status: Active (Tailscale Private)`** and **`Private Mesh URL: http://<YOUR-TAILSCALE-IP>:8765`**.

*(Tip: Argo stores all persistent settings, `fleet.db`, and `secret.key` in `%LOCALAPPDATA%\Argo\` when running as the installed `Argo.exe`.)*

---

## 3. Install Tailscale on Your Android Phone(s)
1. Install **Tailscale** from the Google Play Store.
2. Sign in with the **exact same account** you used on Windows.
3. Toggle Tailscale **ON**.
4. **Important (especially Xiaomi / HyperOS / Samsung):**
   - Go to **Settings → Apps → Tailscale → Battery → Unrestricted** so Android does not kill the private VPN tunnel when locked.

---

## 4. Pair Argo Agent & Argo Admin Privately
1. On PC, open **Argo → + Pair** (or **Settings → Link Android Admin App**).
2. Scan the QR code (or enter `http://<YOUR-TAILSCALE-IP>:8765` and the 6-digit code).
3. Both **Wi-Fi** and **4G/5G** now connect privately straight to your PC.

---

## Privacy Summary
- **Who can reach port `8765`?** Only devices signed into your Tailscale account (and devices on your local home Wi-Fi).
- **Can Tailscale see your data?** No. Photos, videos, screen mirror, SMS, WhatsApp, GPS, and Walkie-Talkie audio are end-to-end encrypted inside WireGuard directly between your phone and PC.
- **Auto-login safety:** `/api/auth/session` and `/api/auth/register` are strictly blocked (`403`) from non-loopback requests, even over Tailscale.
