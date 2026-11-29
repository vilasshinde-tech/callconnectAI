# Free Oracle Cloud pilot deployment

This single-VM setup is for a free pilot, not a high-availability production service. It keeps the current SQLite backend on the VM's persistent boot volume and uses Caddy for HTTPS. Do not deploy multiple API replicas against this SQLite database.

## Before running the installer

1. Create an Oracle Cloud Always Free Ubuntu ARM VM in the account's home region. Keep the VM and boot volume within the Always Free limits shown in Oracle Console.
2. Give the VM a reserved public IPv4 address if available. Add inbound TCP rules for `22`, `80`, and `443` in both the VCN security list/NSG. Keep SSH limited to your own IP where possible.
3. Choose a DNS hostname pointing to the VM's public IPv4. For a no-cost pilot, a hostname such as `<public-ip-with-dashes>.sslip.io` can be used; a domain you control is preferable. Caddy needs public inbound port 80/443 to issue and renew HTTPS certificates.
4. SSH into Ubuntu and run the installer from the public repository checkout:

```bash
git clone https://github.com/vilasshinde-tech/callconnectAI.git
cd callconnectAI
sudo bash deploy/oracle/bootstrap.sh <https-domain>
```

Example: `sudo bash deploy/oracle/bootstrap.sh 203-0-113-10.sslip.io` (replace with the VM's actual IP).

The installer generates separate random device/admin backend tokens and stores them only in `/etc/callconnect-ai/backend.env`. It never writes credentials into the repository. SQLite data stays in `/var/lib/callconnect-ai` across container restarts and code updates.

## Check deployment

Open `https://<https-domain>/health`. It should return a small JSON health response. Caddy may take a short time to obtain its first certificate. Check logs with:

```bash
cd /opt/callconnect-ai
sudo docker compose --env-file /etc/callconnect-ai/compose.env -f deploy/oracle/docker-compose.yml logs -f
```

Set `CALLCONNECT_API_URL=https://<https-domain>` when building the Android release, or enter that base URL in the app's backend endpoint setting. Do not put the device/admin server secrets in the Android app.

## Remaining production credentials

The API can start without these, but account email verification and paid Play subscription verification are not production-ready until configured:

- Add verified Resend sender credentials (`RESEND_API_KEY`, `EMAIL_FROM`) to `/etc/callconnect-ai/backend.env`.
- Add Play Developer API service-account JSON, Pub/Sub OIDC audience and service-account email for Play billing/RTDN.
- Restart after editing: `sudo docker compose --env-file /etc/callconnect-ai/compose.env -f deploy/oracle/docker-compose.yml up -d`.

After editing secrets, keep the file root-only (`sudo chmod 600 /etc/callconnect-ai/backend.env`). Keep a separate encrypted backup of the SQLite file. Oracle may reclaim idle Always Free compute instances, and the free VM has no managed availability SLA.
