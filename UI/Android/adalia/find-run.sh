#!/bin/bash
#
# Puts the number of the run of adalia.yml to release into GITHUB_ENV as RUN: the one in RUN, or else the newest that
# passed.
#
# Fails if it isn't a run of the branch adalia that passed, or if something of the app changed since.

set -euo pipefail

API="repos/$GITHUB_REPOSITORY"

if [ -z "${RUN:-}" ]; then
    RUN=$(gh api "$API/actions/workflows/adalia.yml/runs?branch=adalia&status=success&per_page=1" --jq '.workflow_runs[0].id // empty')
fi
if ! [[ "$RUN" =~ ^[0-9]+$ ]]; then
    echo "::error::No run of Adalia has passed yet."
    exit 1
fi

INFO=$(gh api "$API/actions/runs/$RUN" --jq '[.path, .head_branch, .head_repository.full_name, .conclusion, .head_sha] | join(" ")')
read -r path branch repository conclusion sha <<< "$INFO"
if [ "${path%%@*} $branch $repository $conclusion" != ".github/workflows/adalia.yml adalia $GITHUB_REPOSITORY success" ]; then
    echo "::error::Run $RUN isn't one of Adalia's that passed: $INFO"
    exit 1
fi

# What isn't in the app may have changed.
COMPARISON=$(gh api "$API/compare/$sha...$GITHUB_SHA")
CHANGED=$(jq -r '.files[] | .filename, (.previous_filename // empty)' <<< "$COMPARISON" \
    | grep -vE '\.md$|^\.github/|^zapstore\.yaml$|^UI/Android/adalia/(images/|[a-z-]+\.sh$)' || true)
if [ "$(jq -r .behind_by <<< "$COMPARISON")" != 0 ] || [ "$(jq '.files | length' <<< "$COMPARISON")" -ge 300 ] || [ -n "$CHANGED" ]; then
    echo "::error::The app changed since run $RUN, so it isn't what the branch has now. Wait for the newest run to pass."
    echo "$CHANGED"
    exit 1
fi

echo "RUN=$RUN" >> "$GITHUB_ENV"
echo "Releasing run $RUN, of $sha"
