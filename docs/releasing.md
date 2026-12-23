# Making a release

A release is a tag. Pushing `v2.0.0` starts the workflow `.github/workflows/release.yml`, which

1. checks that the tag matches the version in the POMs
2. builds everything and runs the plain tests
3. creates a GitHub release with the zipped p2 repository, the server products and SHA-256 sums
4. publishes a p2 site on GitHub Pages that has every release so far

## Once per repository

1. In the repository's settings, under *Pages*, choose *GitHub Actions* as the source.
2. Under *Environments > github-pages*, add a deployment rule for tags with the pattern `v*`. By default only the default
   branch may deploy.
3. Under *Advanced Security*, turn on *Private vulnerability reporting*, which `SECURITY.md` refers to.

If the job `site` of a release fails because of the first two, correct them and choose *Re-run failed jobs*. The GitHub
release is already there and stays as it is.

## Each release

1. Make sure the last build of the branch is green, including the variant tests.
2. Set the version, for example `releng/release/set-version.py 2.0.1`. It changes every POM, manifest, feature and
   product. Run the build afterwards.
3. Give the version's heading in `CHANGELOG.md` a date. Its section becomes the release's text.
4. Commit, then tag and push:

   ```bash
   git tag v2.0.1
   ```

   ```bash
   git push origin v2.0.1
   ```

5. Install the server product and the SDK feature from the new site once.
6. Set the next version, and start a new section in the change log.

To try the workflow without publishing, start it by hand (*Actions > Release > Run workflow*). It then only uploads the
files it would have published.

## The p2 site

`https://<owner>.github.io/<repository>/` is a composite of all releases, and
`https://<owner>.github.io/<repository>/releases/<version>/` has one. Use the second kind in a target platform, so that
a new release doesn't change your build. `releng/release/site.py` builds the site from the zipped repositories of the
GitHub releases, so nothing but the releases has to be kept.
