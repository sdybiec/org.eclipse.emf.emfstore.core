# Making a release

The workflow `.github/workflows/release.yml` makes a release from `master`. It

1. checks that it can finish: the change log has a dated section for the version, the tag is new, and GitHub Pages is set up
2. takes the files from the run of the workflow *Build* that tested exactly this content, with all variant tests. It builds
   nothing itself, so users get what was tested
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

### For the package on npm

npm lets a workflow publish without a stored password, but only for a package that exists. The first version therefore
needs a token:

1. Create an account on [npmjs.com](https://www.npmjs.com/) with two-factor authentication.
2. Under *Access Tokens*, create a granular token that expires within days, may read and write all packages, and has
   *Bypass two-factor authentication* ticked. Save it in the GitHub repository as the Actions secret `NPM_TOKEN`.
3. Publish the first version, as described [below](#the-package-on-npm). npm plans to end direct publishing with such tokens
   on February 28, 2027.
4. Delete the secret `NPM_TOKEN` and revoke the token.
5. Shortly before publishing the second version, open the package's *Settings > Trusted Publisher* on npm. Add GitHub Actions
   with the repository's owner and name and the workflow `npm.yml`, and allow it to run `npm publish`. npm drops this setting
   if nothing is published with it within two days.

## Each release

1. Set the version, for example `releng/release/set-version.py 2.0.1`. It changes every POM, manifest, feature and
   product.
2. Give the version's heading in `CHANGELOG.md` a date, as in `## 2.0.1 (2027-01-31)`. Its section becomes the
   release's text. Do it in the last pull request before the release, because a pull request of its own costs another round
   of tests.
3. Merge that into `master` and wait for the workflow *Build*. If `master` had nothing new when the pull request was tested,
   the merge has the same content, and *Build* passes at once without testing it again.
4. Start the workflow: *Actions > Release > Run workflow* on `master`, with *publish* ticked.
5. Once the release is on the p2 site, set the next version, and start a new section in the change log. `set-version.py` also
   makes the new release the one that the [API check](../CONTRIBUTING.md#keep-the-api-compatible) compares with.

*Build* keeps the files for a release for 30 days. Later, start *Build* by hand on `master`, which always builds and tests
everything.

Without *publish*, the workflow is a rehearsal on any branch that *Build* has tested: it does steps 2 and 3 and uploads the
files it would have published. The change log needs no date for that.

If the job `site`, `image` or `check` fails, correct the cause and choose *Re-run failed jobs*. The GitHub release is
already there and stays as it is.

Pushing the tag yourself, for example `v2.0.1`, starts the same workflow. For that, *Environments > github-pages* also
needs a deployment rule for tags with the pattern `v*`, because by default only the default branch may deploy.

To check a release by hand, run `releng/release/check.sh`. It describes its arguments.

## The package on npm

After a release that changes `web/client`, start *Actions > Publish to npm > Run workflow* on `master` with *publish* ticked. It
publishes `emfstore-web-client` at the version of the release, and refuses if the package has changed since. So do it before
the next version is set. Without *publish* it is a rehearsal. A version on npm is permanent: it can't be replaced, and its
number can't be used again.

## The p2 site

`https://<owner>.github.io/<repository>/` is a composite of all releases, and
`https://<owner>.github.io/<repository>/releases/<version>/` has one. Use the second kind in a target platform, so that
a new release doesn't change your build. `releng/release/site.py` builds the site from the zipped repositories of the
GitHub releases, so nothing but the releases has to be kept.
