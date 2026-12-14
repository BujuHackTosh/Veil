# Install reports

When someone installs Veil with the one-command installer, it asks whether to send one anonymous report
(Yes is preselected, No sends nothing). This folder is the small [Cloudflare Worker](https://developers.cloudflare.com/workers/)
that receives those reports. It runs on Cloudflare's free plan.

- `POST /v1/report`: the report. Every field must match a fixed list or a strict pattern, so there is no free
  text anyone could abuse.
- `GET /v1/tvs.json` and `/v1/tvs.tsv`: the public list of TV models where 3 or more different TVs installed
  and started Veil. Once a day, the **TV list** GitHub Action copies it to the `data` branch, and the installers
  read it from there to say "Works on your TV".
- `GET /`: a private dashboard (password protected) with models, problems and trends.

## What a report holds

TV brand, manufacturer, model and codename; Android version and API level; Veil version; `windows`, `macos` or
`linux`; `install` or `update`; `ok`, `failed` or `stopped`; the step where it stopped and a short code (like
`INSTALL_FAILED_OLDER_SDK`); whether Veil started and whether the Home button opens it directly; and a random
number the installer made up for that TV on that computer or phone, so the same TV is counted once.

No names, accounts, IP addresses, Android IDs, serial numbers or anything from Veil's settings. Reports are
deleted after 400 days.

## Abuse protection

- Strict checks on every field; unknown fields, bigger bodies and anything else are refused.
- At most 4 reports a minute per IP address (counted by Cloudflare in memory, never stored), and 5,000 a day in all.
- The same TV on the same day counts once, and "works" needs 3 different TVs that started Veil.
- Models can be hidden from the public list in the dashboard if their reports look fake.
- The Worker has no GitHub token. The GitHub Action pulls the list and checks every entry again before committing.
- The free plan can't run up a bill: past its limits, requests are simply refused.

## Setting it up

You need a free Cloudflare account. When it asks for a `workers.dev` subdomain, pick something neutral (like
`veil-tv`), because it's part of the public address.

```sh
cd reports
npx wrangler login                                   # opens Cloudflare in the browser
npx wrangler d1 create veil-reports                  # copy the database_id into wrangler.toml
npx wrangler d1 execute veil-reports --remote --file schema.sql
npx wrangler secret put DASHBOARD_PASSWORD           # at least 12 characters
npx wrangler deploy                                  # prints the Worker's address
```

Then:

1. In the GitHub repository, go to **Settings → Secrets and variables → Actions → Variables** and add
   `REPORTS_URL` = the Worker's address, without a trailing slash.
2. Run the **TV list** workflow once (Actions → TV list → Run workflow) to create the `data` branch.
3. Put the Worker's address in `install.ps1` and `install.sh` (`$ReportUrl` and `REPORTS`).

The dashboard is the Worker's address itself; sign in as `admin` with the dashboard password.

## Testing locally

```sh
echo "DASHBOARD_PASSWORD=test-password-123" > .dev.vars
npx wrangler d1 execute veil-reports --local --file schema.sql
npx wrangler dev
```

Point an installer at it with `VEIL_REPORTS=http://127.0.0.1:8787`.
