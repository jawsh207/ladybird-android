#!/usr/bin/env bash

set -euo pipefail

version=4.4.1
prefix="${1:-/usr/local}"
sha256=dd16fb1d67bfab79a72f5e8390735c49e3e8e70b4945a15ab1f81ddb78658fb3
directory="$(mktemp -d)"
trap 'rm -rf "${directory}"' EXIT

cd "${directory}"
# ftp.gnu.org can be out of reach for a while, so fall back to a mirror.
downloaded=false
for base_url in https://ftp.gnu.org/gnu/make https://ftpmirror.gnu.org/make; do
    if curl --fail --silent --show-error --location --connect-timeout 20 --retry 2 --retry-all-errors \
        --output make.tar.gz "${base_url}/make-${version}.tar.gz" \
        && echo "${sha256}  make.tar.gz" | sha256sum --check --quiet; then
        downloaded=true
        break
    fi
    echo "Could not download make from ${base_url}" >&2
done
if [[ "${downloaded}" != true ]]; then
    exit 1
fi
tar -xzf make.tar.gz
cd "make-${version}"
./configure --prefix="${prefix}"
make -j2
make install
if [[ ! "${prefix}/bin/gmake" -ef "${prefix}/bin/make" ]]; then
    ln -sfT make "${prefix}/bin/gmake"
fi
