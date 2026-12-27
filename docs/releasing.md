# Making a release

The workflow `.github/workflows/release.yml` makes a release from `master`. It

1. checks that it can finish: the change log has a dated section for the version, the tag is new, the workflow *Build*
   with its variant tests passed on this commit, and GitHub Pages is set up
2. builds everything and runs the plain tests
3. installs the SDK from the new p2 repository, starts the new server and connects to it, and checks the container image
4. creates the tag and a GitHub release with the zipped p2 repository, the server products and SHA-256 sums
5. publishes a p2 site on GitHub Pages that has every release so far
6. publishes the container image as `ghcr.io/<owner>/emfstore-server`, for x86-64 and ARM
7. repeats step 3 with the published files and image

Nothing is public before step 4.

## Once per repository

1. In the repository's settings, under *Pages*, choose *GitHub Actions* as the source.
2. Under *Advanced Security*, turn on *Private vulnerability reporting*, which `SECURITY.md` refers to.
3. After the first release with a container image, open the package `emfstore-server` on your GitHub profile and make it
   public under *Package settings*. New packages are private.

## Each release

1. Set the version, for example `releng/release/set-version.py 2.0.1`. It changes every POM, manifest, feature and
   product.
2. Give the version's heading in `CHANGELOG.md` a date, as in `## 2.0.1 (2027-01-31)`. Its section becomes the
   release's text.
3. Merge that into `master` and wait for the workflow *Build*.
4. Start the workflow: *Actions > Release > Run workflow* on `master`, with *publish* ticked.
5. Once the release is on the p2 site, set the next version, and start a new section in the change log. `set-version.py` also
   makes the new release the one that the [API check](../CONTRIBUTING.md#keep-the-api-compatible) compares with.

Without *publish*, the workflow is a rehearsal on any branch: it does steps 2 and 3 and uploads the files it would have
published. If the job `site`, `image` or `check` fails, correct the cause and choose *Re-run failed jobs*. The GitHub release is
already there and stays as it is.

Pushing the tag yourself, for example `v2.0.1`, starts the same workflow. For that, *Environments > github-pages* also
needs a deployment rule for tags with the pattern `v*`, because by default only the default branch may deploy.

To check a release by hand, run `releng/release/check.sh`. It describes its arguments.

## The p2 site

`https://<owner>.github.io/<repository>/` is a composite of all releases, and
`https://<owner>.github.io/<repository>/releases/<version>/` has one. Use the second kind in a target platform, so that
a new release doesn't change your build. `releng/release/site.py` builds the site from the zipped repositories of the
GitHub releases, so nothing but the releases has to be kept.
