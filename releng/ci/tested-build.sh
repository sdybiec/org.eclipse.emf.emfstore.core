#!/bin/bash
# Finds a build that already tested exactly these files.
#
#   releng/ci/tested-build.sh [TREE]
#
# Prints the id of the newest successful run of the workflow Build whose commit has the Git tree TREE (that of HEAD by
# default) and whose release files can still be downloaded, or nothing. Two commits with the same tree have the same files,
# such as a branch and its merge into an unchanged master. Runs for pull requests don't count: they test a merge, not the
# commit that they name. A run that was itself skipped has no release files. Needs gh and GITHUB_REPOSITORY.
set -euo pipefail
tree=${1:-$(git rev-parse 'HEAD^{tree}')}
runs=$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/build.yml/runs?status=success&per_page=100" \
	--jq ".workflow_runs[] | select(.event != \"pull_request\" and .head_commit.tree_id == \"$tree\") | .id")
for run in $runs; do
	files=$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$run/artifacts?per_page=100" \
		--jq '[.artifacts[] | select(.name == "release-files" and (.expired | not))] | length')
	if [ "$files" -gt 0 ]; then
		echo "$run"
		exit
	fi
done
