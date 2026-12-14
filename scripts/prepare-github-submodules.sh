#!/usr/bin/env sh
# Run once after extracting the source ZIP and initializing the parent Git repository.
# It creates the exact native submodule gitlinks expected by the GitHub Actions workflow.
set -eu
root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

if [ ! -d .git ]; then
  echo "Initialize the parent repository first: git init" >&2
  exit 1
fi

add_pinned_submodule() {
  name=$1
  url=$2
  commit=$3
  path=$4

  if git ls-files --error-unmatch "$path" >/dev/null 2>&1; then
    echo "$path is already tracked; leaving it unchanged."
    return
  fi

  if [ -d "$path" ] && [ -n "$(ls -A "$path" 2>/dev/null || true)" ]; then
    echo "Refusing to replace non-empty directory: $path" >&2
    exit 1
  fi
  rmdir "$path" 2>/dev/null || true

  git submodule add --name "$name" "$url" "$path"
  git -C "$path" fetch --depth 1 origin "$commit"
  git -C "$path" checkout --detach "$commit"
  echo "Pinned $name to $commit"
}

add_pinned_submodule libHttpClient \
  https://github.com/microsoft/libHttpClient.git \
  f8ae1d9cf931d9d55542865eee395adca5bdbe41 \
  app/src/main/cpp/libHttpClient

add_pinned_submodule preloader \
  https://github.com/galko121228-design/preloader-android.git \
  cd438c93bbe5611e7aa15c07148422ebd5841dfb \
  app/src/main/cpp/preloader

# Initialize only the libHttpClient dependencies used by its Android CMake target.
git -C app/src/main/cpp/libHttpClient submodule update --init --depth 1 --jobs 4 -- \
  External/asio External/curl External/openssl External/websocketpp External/zlib
git -C app/src/main/cpp/preloader submodule update --init --recursive --depth 1 --jobs 4

git add .gitmodules app/src/main/cpp/libHttpClient app/src/main/cpp/preloader
echo "Native submodule gitlinks are staged. Review with: git status"
