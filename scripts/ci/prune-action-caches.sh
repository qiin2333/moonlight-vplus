#!/usr/bin/env bash
# Delete superseded GitHub Actions cache entries so the shared quota (10 GB per repository, LRU eviction)
# keeps the lineages the builds restore from. A cache that was never saved (actions/cache/save reports a failed
# save as a warning) must not lose its predecessor, so every rule below keeps a replacement first.
#
# Rules:
#   buildcache-<scope>-<run> and gradle-config-cache-v1-<scope>-<run>
#       Keep this run's entry and delete the older generations. If this run saved none for the scope (the save
#       failed, or the job did not run), keep the newest earlier entry instead, so the lineage never becomes empty.
#   Other entries on the default branch (ccache-android-*, gradle-deps-v1-*, usbip-archives-*, ...)
#       Keep the two newest entries per key family (the key without its hashes). Delete the rest only when no
#       run has accessed them for seven days, so entries that in-flight runs still restore stay.
#   Pull-request entries (refs/pull/*)
#       Delete when no run has accessed them for fourteen days.
#   Entries that share a key, a ref and a cache version
#       Keep the newest, delete the rest: two runs that saved the same key seconds apart (the second restored before
#       the first entry was listed) hold the same content twice. The ref is part of the scope because a cache saved
#       by one pull request cannot be restored by another, so entries of different refs are never duplicates.
#
# Usage: prune-action-caches.sh [--dry-run] [run-id]
#   --dry-run lists what would be deleted. run-id defaults to GITHUB_RUN_ID.
#   Needs GITHUB_REPOSITORY and GH_TOKEN with actions:write (the dry run only needs actions:read).
set -euo pipefail

dry_run=false
if [[ "${1:-}" == "--dry-run" ]]; then
  dry_run=true
  shift
fi
run="${1:-${GITHUB_RUN_ID:-}}"
repo="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}"
default_branch="${GITHUB_EVENT_REPOSITORY_DEFAULT_BRANCH:-master}"
if [[ -z "$run" ]]; then
  echo "usage: $0 [--dry-run] <run-id>" >&2
  exit 2
fi

# GitHub reports ISO-8601 UTC timestamps; ISO strings order lexicographically.
family_cutoff="$(date -u -d '7 days ago' +%Y-%m-%dT%H:%M:%SZ)"
pull_request_cutoff="$(date -u -d '14 days ago' +%Y-%m-%dT%H:%M:%SZ)"

# A cache that was just saved takes a moment to show up in the listing. Wait until this run's rolling entries
# are visible and the listing has stopped growing, so the keep-the-newest fallback below does not mistake a save
# that has not been listed yet for a failed one and leave the superseded generation in place. A run that saved
# nothing waits for the full window and then keeps the newest earlier entry, as before.
wait_limit="${PRUNE_WAIT_SECONDS:-90}"
seen=-1
stable=0
waited=0
while (( waited < wait_limit )); do
  listed="$(gh api --paginate --slurp "repos/$repo/actions/caches?per_page=100" \
    | jq -r --arg run "$run" '[.[].actions_caches[]? | select(.key | endswith("-" + $run))] | length')"
  if (( listed > 0 )) && (( listed == seen )); then
    stable=$((stable + 1))
    if (( stable >= 2 )); then
      break
    fi
  else
    stable=0
  fi
  seen="$listed"
  sleep 10
  waited=$((waited + 10))
done
echo "rolling cache entries of run $run listed: $seen (waited ${waited}s)"

entries="$(
  gh api --paginate --slurp "repos/$repo/actions/caches?per_page=100" \
    | jq -r --arg run "$run" --arg default "refs/heads/$default_branch" \
        --arg family_cutoff "$family_cutoff" --arg pull_request_cutoff "$pull_request_cutoff" '
    def rolling: (.key | test("^(buildcache|gradle-config-cache-v1)-[a-z-]+-[0-9]+$"));
    def run_id: (.key | capture("-(?<run>[0-9]+)$").run);
    def family: (.key | sub("-[0-9]+$"; ""));
    def hashless: (.key | gsub("[0-9a-f]{40,}"; ""));
    [.[].actions_caches[]] as $all
    | ($all | map(select(rolling))) as $rolling
    | ($all | map(select(rolling | not))) as $others
    | [ $rolling
        | group_by(family)[]
        | . as $group
        | ($group | map(select(run_id == $run))) as $mine
        | (if ($mine | length) > 0 then $mine else [($group | sort_by(.created_at) | last)] end) as $keep
        | $group[]
        | select(.id as $id | ($keep | map(.id) | index($id)) | not)
        | {id, key, size: .size_in_bytes, reason: ("superseded by " + $keep[0].key)} ]
      + [ $others
        | map(select(.ref == $default))
        | group_by(hashless)[]
        | sort_by(.created_at) | reverse
        | .[2:][]
        | select(.last_accessed_at < $family_cutoff)
        | {id, key, size: .size_in_bytes, reason: "beyond the two newest entries of its family and unused for 7 days"} ]
      + [ $others
        | map(select(.ref | startswith("refs/pull/")))[]
        | select(.last_accessed_at < $pull_request_cutoff)
        | {id, key, size: .size_in_bytes, reason: "pull-request entry unused for 14 days"} ]
      + [ $all
        | group_by([.key, .ref, .version])[]
        | select(length > 1)
        | sort_by(.created_at) | reverse
        | .[1:][]
        | {id, key, size: .size_in_bytes, reason: "older entry of a duplicated key in the same scope"} ]
      | unique_by(.id)
      | .[] | [.id, .size, .key, .reason] | @tsv
  '
)"

if [[ -z "$entries" ]]; then
  echo "no cache entry to delete"
  exit 0
fi

count=0
megabytes=0
while IFS=$'\t' read -r id size key reason; do
  count=$((count + 1))
  megabytes=$((megabytes + size / 1048576))
  if [[ "$dry_run" == true ]]; then
    echo "would delete $key ($((size / 1048576)) MB): $reason"
  else
    if gh api --silent -X DELETE "repos/$repo/actions/caches/$id"; then
      echo "deleted $key ($((size / 1048576)) MB): $reason"
    else
      echo "::warning title=Cache prune::could not delete $key"
    fi
  fi
done <<< "$entries"

echo "cache entries pruned: $count ($megabytes MB)"
