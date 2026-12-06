# One check round at a time on this host (owner, 2026-12-06: two rounds ran side by side for an hour on the shared
# 8 GB host). Sourced at the top of each entry script: the first to start holds build/checks/.lock with its process id;
# another round refuses at once, naming the one that runs. A lock whose process is gone is taken over. The scripts one
# round runs inside another (compile, unit) see CHECKS_LOCK_HELD and do not ask again.
if [ -z "${CHECKS_LOCK_HELD:-}" ]; then
  _lock_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/build/checks/.lock"
  mkdir -p "$(dirname "$_lock_dir")"
  if ! mkdir "$_lock_dir" 2>/dev/null; then
    _holder=$(cat "$_lock_dir/pid" 2>/dev/null)
    if [ -n "$_holder" ] && kill -0 "$_holder" 2>/dev/null; then
      echo "another check round is running (process $_holder, since $(date -r "$_lock_dir" '+%H:%M')): wait for it or stop it; never two at once"
      exit 3
    fi
    rm -rf "$_lock_dir"; mkdir "$_lock_dir" || { echo "could not take the check lock"; exit 3; }
  fi
  echo $$ > "$_lock_dir/pid"
  export CHECKS_LOCK_HELD=1
  trap 'rm -rf "$_lock_dir"' EXIT
fi
