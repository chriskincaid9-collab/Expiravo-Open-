# Expiravo Open

An independent, open-source Android expiry-date diary for retail shops. No Floot service, paid SDK, or mandatory cloud account. This is an initial source release, not yet a verified production APK. Licensed AGPL-3.0-only. No data is imported from or written to the existing Floot project.

## Features
- Native Kotlin/Jetpack Compose interface; distinct application ID `org.expiravo.open`, explicit launcher activity, existing Floot app can coexist.
- Room/SQLite offline product library, multiple batches, date types, UK-format date display, check dates, quantities, locations and overdue/today/upcoming/completed filters.
- ZXing barcode camera scan (manual entry works without camera); optional Open Food Facts lookup using only barcode, saved product cache, confirm product names manually.
- Checks, removals, other actions, notes, named staff attribution and a local audit history. An early check schedules a final check at expiry; no automatic removal is assumed.
- Android WorkManager reminder around 07:00 Europe/London, subject to Android battery optimisation, device availability and notification permission; not guaranteed exact-time alarm.
- Offline mode needs no account. Staff names are self-reported on the device and are not authenticated. JSON local backup export and restore into an empty local diary.
- Optional self-hosted single-retailer team workspace with admin and staff credentials, server-side access, server-verified actor attribution, local cached records, queued offline changes while signed in, manual refresh, and server-side revision conflict checks. Local and shared records are separate; each signed-in staff cache is separate. Shared login requires an Internet connection; a restart requires sign-in again. Shared caches remain locally after logout, protected by Android app sandbox, not separately encrypted. Use trusted locked devices.
- Shared staff administration: managers create staff accounts in-app; admins can disable an account on the server command line. No public self-registration.

## Get an APK without installing development tools
1. Create a new public GitHub repository, select no README/licence/.gitignore, and upload **all** source files including the hidden `.github/workflows/android.yml`.
2. In the repository select **Actions → Android APK**. The workflow runs on pushes, pull requests and manual dispatch.
3. Open a successful run and download the **Expiravo-Open-debug** artifact. Extract the ZIP; install `app-debug.apk` on a trusted Android device (Android 8.0+).
4. Verify the actual app drawer, scan, manual entry, offline persistence, check actions and notifications on a physical device before deploying to staff.

Debug APKs are for testing. A fresh CI machine may generate a different debug signing key; upgrading another build may require export/restore and reinstall. For a permanent deployment, create and securely retain your own release keystore, configure release signing through GitHub secrets and distribute signed release APKs. Never commit a signing key or password. This project is not a Play Store update to the existing Floot app; it has a separate package and signing identity.

## Signed releases (maintainers)

The **Signed Android release** workflow is manually dispatched from the main branch after the repository's private Actions secret `EXPIRAVO_SIGNING_BUNDLE` is configured. This secret contains a JSON object with the base64 PKCS12 keystore (`keystore`) and its password (`password`); alias `expiravo`. Keep a secure, offline backup controlled by the owner. Never commit that secret or a keystore, and never paste it into an issue, discussion, action input or public file. The workflow uses the key only in a temporary runner directory, disables Gradle caching, verifies the APK signature, publishes a checksum and creates a GitHub Release. Increment `versionCode` and `versionName` for every new release before dispatching again.

After the first successful signed release, the permanent download URL will be https://github.com/chriskincaid9-collab/Expiravo-Open-/releases/latest/download/Expiravo-Open.apk.

**Migration from the previously distributed debug build:** Android will not update an APK signed by a different key. Export your offline diary through Settings and verify you have the backup file before uninstalling the debug version. Install the newly signed APK and restore into the empty offline diary. Any shared changes should be synchronised before switching. Once using the permanent signing key, future signed updates with increasing version codes preserve local records. The separate Floot app is unaffected.

## Build locally
Install JDK 17, Android SDK platform 35 and build-tools 35.0.0, and Gradle 8.9. Set ANDROID_HOME or local.properties as usual. The CI workflow installs the same toolchain.

    gradle --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

Output: `app/build/outputs/apk/debug/app-debug.apk`.

## Optional shared workspace (Python 3, standard library only)
Run one instance and SQLite database per shop or organisation. It is deliberately not a multi-tenant SaaS. Offline users don't need this service. Use a machine you control; hosting, domain and Internet costs depend on your setup.

    cd server
    export EXPIRAVO_DB=/absolute/private/path/expiravo.sqlite3
    python3 server.py create-admin manager "Shop manager"
    python3 server.py serve --host 127.0.0.1 --port 8765

The application accepts HTTPS only. Put the loopback service behind a trusted TLS reverse proxy, with request limits, connection timeouts, IP rate limiting and a firewall. For example with Caddy (domain and DNS must be configured by you):

    expiry.example.org {
        reverse_proxy 127.0.0.1:8765
    }

Use Settings → Shared workspace with the HTTPS URL, username and password; in Overview the admin can create individual staff accounts. Disable departing staff with `python3 server.py disable-staff USERNAME`. Passwords use PBKDF2-HMAC-SHA256 with per-user salts; sessions have a 12-hour expiry and only token hashes are stored on the server. Local shared access is a cached session, and revocation is enforced by the server on the next request. Synchronisation uses server-authoritative timestamps and actor identity, idempotent operations and optimistic batch revisions. It sends the whole workspace snapshot; designed for a small store, not high-volume enterprise deployment. Up to 500 pending operations per sync. If a conflict occurs, pending work is retained; a staff member must review/reconcile and explicitly discard the local pending changes to reload the server. No silent overwrite. Do not expose the prototype directly to the Internet or store real staff data until security, backup and device testing have been completed.

Backup SQLite using its online backup API or sqlite3 `.backup` while retaining permissions, encrypt backups at rest, and test recovery. Shared backups are administrator responsibilities; local JSON export is not a shared server backup.

    python3 -m unittest discover -s server -p 'test_*.py'

## Privacy
In offline mode the diary is device-local, except a barcode-only lookup to Open Food Facts when selected/needed. Android notifications are optional and don't list product or employee names on the lock screen. The shared mode transmits stock records, staff names, notes and access tokens to your own HTTPS server. The operator is responsible for staff notices, access control and retention. Backups contain personal information; store them securely. The AGPL licence does not grant rights to third-party trademarks, product photos or databases. Product lookups are subject to Open Food Facts' terms/ODbL attribution requirements: https://world.openfoodfacts.org/terms-of-use.

## Release verification status
Python shared-server tests cover authentication, validation, duplicate operation protection, revision conflicts and atomic rollback. Android unit test source tests date rules. No physical Android device or installed Android SDK is available in the authoring environment, so the native compile, lint, APK installation, real scanning and notifications must be verified by CI and device testing. This is a functional initial implementation, not an audited production release.
