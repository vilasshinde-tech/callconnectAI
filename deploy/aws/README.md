# CallConnect AI on the AWS test server

The owner has configured `https://callconnect.grokmedia.in` to forward to `127.0.0.1:9200`. Install in the dedicated guest account. Run these commands from the extracted archive as that user, using Node.js 22 or 24 and its npm. A user-local Node.js installation can expose `node` in `$HOME/.local/bin`.

```sh
umask 077
install -d -m 700 "$HOME/callconnect/backend" "$HOME/callconnect/data" "$HOME/.config/systemd/user"
cp -R backend/dist backend/package.json backend/package-lock.json backend/public "$HOME/callconnect/backend/"
cd "$HOME/callconnect/backend"
npm ci --omit=dev
```

Provision `.env` in the backend directory with mode `600`. Set separate random `DEVICE_API_TOKEN` and `ADMIN_API_TOKEN` values. Set `RESEND_API_KEY` and `EMAIL_FROM` when individual verification emails have been approved and configured. The systemd unit supplies the bind address, port, and database path. An existing customer database needs a separate migration using a consistent SQLite backup before an Android endpoint change.

From the extracted archive directory:

```sh
install -m 600 callconnect.service "$HOME/.config/systemd/user/callconnect.service"
systemctl --user daemon-reload
systemctl --user enable --now callconnect.service
curl --fail --show-error http://127.0.0.1:9200/health
curl --fail --show-error https://callconnect.grokmedia.in/health
```

Ask the server owner to confirm user services can run after logout and reboot. On a systemd host this generally requires enabling linger for the guest account. Back up the SQLite data using its backup API or a consistent snapshot that includes the write-ahead log. Verify account sign-in and quota against the public endpoint before configuring an Android build to use it.
