# RDL Ultra — signed releases (K29, O5)

Releases are built only in CI, signed with cosign, and described by one **signed release manifest**. `install.sh` and
the host agent's update flow (`update.check` / `update.run`, O5) start nothing until the manifest signature and every
digest are verified (install.sh additionally checks every image signature). There is no source code, git or token on a server.

```
tag vX.Y.Z ──► CI gate (ci.yml: api, web, agent, shellcheck + installer tests, actionlint)
           ──► build api/web/agent/backup/migrate × amd64/arm64, push by digest, SBOM + SLSA provenance   (build-image.sh)
           ──► multi-arch index per image, tags X.Y.Z and X.Y                                     (merge-image.sh)
           ──► cosign signature on every index digest (release key; optional keyless 2nd)        (sign-image.sh)
           ──► install.sh with the public key embedded                                            (embed-pubkey.sh)
           ──► release.json (rdlultra.release/v1) + release.json.sigstore.json   (make-manifest.sh, sign-manifest.sh)
           ──► verify exactly like install.sh                                                     (verify-release.sh)
           ──► verify exactly like the host agent: the agent image just built reports the release
               version and accepts the signed manifest   (`ultra-agent release verify`, release.yml)
           ──► offline bundle per arch, verified with docker load + image ids                     (make-offline-bundle.sh)
           ──► GitHub Release: manifest + signature, install.sh(.sha256), cosign.pub, bundles, SBOM/provenance,
               release-site tarball, SHA256SUMS + SHA256SUMS.sigstore.json
```

Workflow: [`.github/workflows/release.yml`](../../.github/workflows/release.yml). Every action is pinned by commit SHA,
every job has its own minimal `permissions:` (the workflow default is none), signing secrets are used only in the
`sign` and `release` jobs, which run in the `release` environment.

## Files

| File | Purpose |
|---|---|
| `lib.sh` | shared helpers (semver, N-1 default, registry lookups, cosign key/tlog handling) |
| `resolve-third-party.sh` | pins postgres, valkey, seaweedfs, caddy, socket-proxy to digests — names/tags come from the defaults in `infra/compose.prod.yaml` |
| `build-image.sh` | one image, one platform, push by digest, `--sbom=true --provenance=mode=max` |
| `merge-image.sh` | per-platform digests → tagged multi-arch index, prints the index digest |
| `sign-image.sh` | `cosign sign --key` per digest (+ optional keyless), then verifies with the public key |
| `embed-pubkey.sh` | writes the distributable `install.sh` with `ULTRA_COSIGN_PUBKEY` filled + `install.sh.sha256` |
| `make-manifest.sh` | builds `release.json` |
| `sign-manifest.sh` | `cosign sign-blob --bundle FILE.sigstore.json FILE` (release.json, SHA256SUMS), self-verifies |
| `make-offline-bundle.sh` | air-gapped bundle for one architecture |
| `stage-site.sh` | static site layout install.sh downloads from |
| `verify-release.sh` | the install.sh checks, standalone (manifest, image signatures, mirror, offline bundle, checksums) |
| `toolbox.Dockerfile` | bash + jq + GNU tar + docker CLI/buildx + cosign (pinned) for running the scripts anywhere |
| `local-dry-run.sh` | complete rehearsal against a private `registry:2` with a throw-away key (see below) |

## Manifest contract — `rdlultra.release/v1`

```jsonc
{
  "schema": "rdlultra.release/v1",              // install.sh refuses anything else
  "version": "1.4.0",                            // X.Y.Z only (install.sh --version must match)
  "channel": "stable",                           // stable | lts
  "minFromVersion": "1.3.0",                     // N-1 rule: oldest version that may upgrade directly
  "releasedAt": "2026-12-04T10:00:00Z",
  "source": {"repository": "owner/repo", "commit": "<sha>", "tag": "v1.4.0", "workflowRun": "<url>"},
  "platforms": ["linux/amd64", "linux/arm64"],
  "images": {                                    // api, web, agent, backup, migrate — cosign-verified by install.sh
    "api": {
      "ref": "ghcr.io/owner/rdlultra-api",       // install.sh --registry M rewrites to M/<last path segment>
      "digest": "sha256:…",                      // multi-arch index digest = what is signed and pulled
      "tag": "ghcr.io/owner/rdlultra-api:1.4.0", // name inside the offline bundle
      "platforms": {"amd64": {"manifestDigest": "sha256:…", "configDigest": "sha256:…"}, "arm64": {…}}
    }, "web": {…}, "agent": {…}, "backup": {…}, "migrate": {…}
  },
  "thirdParty": {                                // postgres, valkey, seaweedfs, caddy, socketProxy — pinned by digest
    "postgres": {"ref": "postgres", "sourceTag": "17-alpine", "digest": "sha256:…",
                 "tag": "postgres:rdlultra-1.4.0", "platforms": {…}}, …
  },
  "changelog":      {"tr": "…", "en": "…", "az": "…"},   // Markdown, from CHANGELOG/<version>.<lang>.md
  "migrationNotes": {"tr": "", "en": "", "az": ""},      // CHANGELOG/<version>.migration.<lang>.md (optional)
  "signing": {"cosignVersion": "v3.1.4", "transparencyLog": true, "publicKeySha256": "…"},
  "installer": {"version": "0.2.0", "sha256": "…"}       // the install.sh asset of this release
}
```

Signature: `release.json.sigstore.json`, a Sigstore bundle verified with
`cosign verify-blob --key cosign.pub --bundle release.json.sigstore.json release.json`.

Download layout (`ULTRA_RELEASES_URL`, default `https://get.rdlultra.net`): `channels/<stable|lts>.json`,
`releases/<X.Y.Z>.json`, each with `.sigstore.json`; plus `install.sh`, `install.sh.sha256`, `cosign.pub`.
The channel file is a byte-identical copy of the newest release of that channel, so the same bundle verifies it.

Offline image ids: after `docker load`, install.sh accepts an image only if its id equals the signed
`platforms.<arch>.configDigest` (classic image store) or `platforms.<arch>.manifestDigest` / `digest` (containerd image
store) — all content addresses from the signed manifest. The offline bundle must therefore be built on a containerd
image store (`make-offline-bundle.sh` refuses otherwise) so `docker save` keeps the registry's original manifests.

## Updates by the host agent (O5)

An installed system updates itself from the same artefacts (agent-protocol.md §5.4):

- **What the agent reads.** `ULTRA_RELEASES_URL/channels/<channel>.json` (+ `.sigstore.json`) once a day (the API's
  scheduler asks; the panel can ask now) and `releases/<version>.json` for a chosen version; or an offline bundle
  (`make-offline-bundle.sh` output) copied to `/opt/rdlultra/updates/`. No other file of the site is used.
- **What it verifies.** The manifest signature with `/opt/rdlultra/config/cosign.pub` (written by install.sh from the
  key embedded in it); a `hashedrekord` transparency-log entry of the same signature when the manifest says
  `transparencyLog: true`; `publicKeySha256` against the installed key; the schema. Images are then pulled **by the
  signed digest** and the pulled image must carry it (`digest_mismatch` otherwise); offline images are `docker load`ed
  and their ids compared with the signed per-platform digests, exactly like install.sh. The agent does not run
  `cosign verify` on images: the signed manifest pins every digest, which is the same guarantee with no extra binary
  in the agent image (K32).
- **What it needs from CI.** `version`, `channel`, `minFromVersion` (N-1 window and eligibility), `platforms`,
  `images.*` and `thirdParty.*` (`ref`, `digest`, per-platform `manifestDigest`/`configDigest`, `tag` for offline
  bundles), `changelog` and `migrationNotes` in tr/en/az (shown in the panel in the reader's language),
  `signing`. The **agent image must be built with `VERSION=<release version>`** (`build-image.sh` does): `update.run`
  rehearses the new agent and refuses it when `ultra-agent version` differs from the manifest. The agent image also
  carries the release's deployment templates (`/usr/share/rdlultra/templates`, exported with
  `ultra-agent templates export`), which the update installs into `/opt/rdlultra/config/`.
- **Release CI check.** After signing, release.yml runs the agent image it just built with
  `ultra-agent release verify release.json release.json.sigstore.json cosign.pub` (network none) and compares
  `ultra-agent version` with the release version, so a manifest the agent would refuse cannot be published.
- **Migration notes.** `CHANGELOG/<version>.migration.{tr,en,az}.md` (all three or none) are shown before an update
  as a warning; use them for anything an administrator must know (long migrations, changed behaviour).
- **Break-glass.** `infra/upgrade/upgrade.sh` (installed as `/opt/rdlultra/config/upgrade/upgrade.sh`) stays the
  manual path when the panel or the agent cannot be used (K33).

## Keys

### Generate (once, on an offline or trusted machine)

```sh
cosign generate-key-pair --output-key-prefix rdlultra-release   # asks for a strong password
# → rdlultra-release.key (encrypted private key), rdlultra-release.pub
```

Store, then delete the local private key copy unless it goes into a sealed offline backup:

| Where | What |
|---|---|
| GitHub → Settings → Environments → `release` → secrets | `COSIGN_PRIVATE_KEY` = contents of `rdlultra-release.key`, `COSIGN_PASSWORD` |
| `release` environment protection | required reviewer(s); deployment branches/tags: `v*` and the default branch |
| GitHub → variables | `COSIGN_PUBLIC_KEY` = contents of `rdlultra-release.pub` (the workflow refuses a private key that does not match) |
| repository (commit) | `infra/release/cosign.pub` = the public key (same check; also documents the key for reviewers) |
| offline backup (vault / sealed envelope) | the encrypted private key + password, separately |

### Distribution of the public key

* The `install.sh` attached to each release (and on the release site) has the key **embedded**
  (`ULTRA_COSIGN_PUBKEY`) by `embed-pubkey.sh`; institutions verify `install.sh` with `sha256sum -c install.sh.sha256`
  and the key fingerprint printed in the release notes. `cosign.pub` is attached as well.
* Installations keep it at `/opt/rdlultra/config/cosign.pub`; `install.sh --cosign-key FILE` overrides.
* The repository copy of `install.sh` may stay with `ULTRA_COSIGN_PUBKEY=''`. If you embed the key there too,
  `embed-pubkey.sh` checks that it is the same key and stops the release otherwise.

### Transparency log

`RELEASE_COSIGN_TLOG=true` (default): signatures go to the public Rekor log; install.sh verifies the inclusion proof
(online through Sigstore's TUF root; offline bundles ship `trusted_root.json`). Only digests and the public key become
public, never content. `false`: no transparency log (private pipeline); every installation then needs
`ULTRA_COSIGN_IGNORE_TLOG=1` and `verify-release.sh --ignore-tlog`. Pick one before the first release and keep it.

### Rotation

Planned rotation (e.g. yearly, or a maintainer leaves):

1. Generate the new pair (above). Do not delete the old one yet.
2. Update `COSIGN_PRIVATE_KEY`/`COSIGN_PASSWORD` in the `release` environment, `vars.COSIGN_PUBLIC_KEY`,
   `infra/release/cosign.pub` (and `ULTRA_COSIGN_PUBKEY` in `infra/install/install.sh` if it is embedded there) in one
   reviewed change; announce the new fingerprint to institutions through a channel they already trust.
3. The next release is signed with the new key; its `install.sh` embeds the new key.
4. Existing installations: put the new key at `/opt/rdlultra/config/cosign.pub` (or re-run
   `install.sh --cosign-key new.pub`). Until the agent's update flow (O5) can carry a key change signed by the old
   key, this is a manual step and belongs in the release notes of the first release signed with the new key.
5. After every supported installation has the new key, destroy the old private key.

Compromise: rotate immediately (steps 1–2), re-sign the still-supported releases with the new key — their digests do
not change, so no rebuild is needed:

```sh
COSIGN_PRIVATE_KEY="$(cat new.key)" COSIGN_PASSWORD=… infra/release/sign-image.sh $(jq -r '.images[] | .ref+"@"+.digest' release.json)
COSIGN_PRIVATE_KEY="$(cat new.key)" COSIGN_PASSWORD=… infra/release/sign-manifest.sh release.json
```

then replace the manifest signatures on the release site and in the GitHub Release, and tell institutions to replace
`cosign.pub`. Signatures made with the old key remain in the registry; they stop mattering once installations trust
only the new key.

## Channels and versioning

* **Semantic versions only** (`vX.Y.Z` tags, no pre-release suffix — install.sh accepts only `X.Y.Z`). Patch =
  fixes, no migration notes expected; minor = features, may migrate; major = breaking, explicit `minFromVersion`.
* **N-1 rule** (`minFromVersion`): an installation may upgrade directly from any patch of the previous minor or an
  earlier patch of the same minor. Default for `X.Y.Z` (Y>0) is `X.(Y-1).0`. For `X.0.0` there is no default: give
  the oldest supported source version with the `min_from` workflow input or `CHANGELOG/X.0.0.min-from`. Older
  installations upgrade step by step.
* **Channels**: a tag push releases to `stable`. `lts` is chosen with *Run workflow* (workflow_dispatch: tag +
  channel). Re-running for an existing tag rebuilds and re-signs the images (new digests) and replaces the release
  assets; installations already pinned to the old digests keep working (digests stay pullable).
* **Release notes**: `CHANGELOG/<version>.tr.md`, `.en.md`, `.az.md` are required (the `prepare` job stops without
  them); `CHANGELOG/<version>.migration.{tr,en,az}.md` are optional (all three or none). Write them in the academic
  register of the product's glossary; the panel shows them in the user's language.
* Releases must be tagged on a commit of the default branch, and the whole CI must pass on that commit.

## Registry

Default `ghcr.io/<owner>/rdlultra-{api,web,agent,backup,migrate}` (`RELEASE_IMAGE_PREFIX` changes it; another registry
needs `REGISTRY_USERNAME`/`REGISTRY_PASSWORD`). GHCR packages are created private on first push: make them public,
or give institutions pull credentials (`docker login` on the server before install.sh).

Mirrors (K29, `install.sh --registry mirror.example.edu.tr/rdlultra`): install.sh pulls
`<mirror>/<last path segment of ref>@<digest>` and verifies the signature **at the mirror**, so copy images *with*
their signatures, then check the mirror exactly as an installation will:

```sh
for r in $(jq -r '.images[] | .ref+"@"+.digest' release.json); do
  cosign copy "$r" "mirror.example.edu.tr/rdlultra/${r##*/}"   # image + signatures/attestations
done
infra/release/verify-release.sh --key cosign.pub --manifest release.json --registry mirror.example.edu.tr/rdlultra
```

## Release site

`rdlultra-<version>-release-site.tar.gz` contains the `install.sh` download layout. Publishing it to
`https://get.<distribution-domain>` (any static HTTPS host; keep older `releases/*.json`, replace only
`channels/<channel>.json*`) is deliberately a separate step. A channel pointer must only ever move forward.

## Air-gapped installation (offline bundle)

On a machine with internet access:

```sh
# from the GitHub Release of the version
sha256sum -c rdlultra-1.4.0-offline-linux-amd64.tar.gz.sha256
sha256sum -c install.sh.sha256
# optional, from a checkout of tag v1.4.0: the same checks install.sh will make
infra/release/verify-release.sh --installer install.sh --offline-bundle rdlultra-1.4.0-offline-linux-amd64.tar.gz
```

Carry `install.sh` and the bundle to the server (USB, internal file share), then:

```sh
sudo bash install.sh --offline-bundle rdlultra-1.4.0-offline-linux-amd64.tar.gz --domain arastirma.example.edu.tr --email bilgiislem@example.edu.tr
```

install.sh checks the archive structure (no links, absolute paths or `..`), verifies `release.json` with the embedded
key (offline; with `trusted_root.json` when the release used the transparency log), installs the bundled cosign only
if it matches the pinned checksum, `docker load`s `images.tar` and runs every image by an id that matches the signed
manifest. Docker Engine itself must already be installed (offline: from the institution's own apt mirror) because
the installer otherwise uses Docker's apt repository. Pick the bundle matching `uname -m` (`x86_64` → amd64,
`aarch64` → arm64). A bundle is ~1 GB; the GitHub asset limit is 2 GiB (`make-offline-bundle.sh` warns above it).

## Local dry-run

```sh
infra/release/local-dry-run.sh --bundle          # Git Bash on Windows works too
```

Builds only `agent` and `backup` (amd64 + arm64 via QEMU), pushes them to a throw-away `registry:2` on
`127.0.0.1:15123`, signs with a throw-away key without transparency log, writes and signs a manifest (api, web, migrate
and third-party entries are registry-side copies of those two images), runs `verify-release.sh` plus negative checks
(tampered manifest, wrong key, unsigned image, installer/key mismatch, tlog required but absent), runs install.sh's
own `resolve_release` against the manifest and — with `--bundle` — builds an amd64 bundle (without the cosign binary),
`docker load`s it and runs install.sh's offline `pull_images` check. Everything is removed afterwards (`--keep` to
inspect). Nothing is pushed anywhere else and nothing is written to a transparency log.

## Before the first real release

1. Push the repository to GitHub; make sure Actions may create packages (Settings → Actions → Workflow permissions).
2. Generate the key pair, create the `release` environment with reviewers + `v*` deployment rule, store the secrets
   and `vars.COSIGN_PUBLIC_KEY`, commit `infra/release/cosign.pub`.
3. Decide `RELEASE_COSIGN_TLOG` (default true) and, if arm64 hosted runners are unavailable to the repository, set
   `RELEASE_ARM64_RUNNER=ubuntu-24.04` (QEMU; slower).
4. Write `CHANGELOG/<version>.{tr,en,az}.md` (and `CHANGELOG/<version>.min-from` for an X.0.0), tag `vX.Y.Z` on
   the default branch and push the tag.
5. After the run: make the GHCR packages public (or arrange pull credentials), publish the release-site tarball to
   the distribution domain, and check one clean install end to end.
