#!/usr/bin/env bash
# Builds the Linux native executable inside an Oracle Linux 8 container, so that it runs on
# any distribution with glibc 2.28 or later (RHEL/Rocky/Alma 8+, Debian 10+, Ubuntu 20.04+,
# Amazon Linux 2023). Everything but glibc, zlib included, is linked statically.
#
#   docker run --rm -v "$PWD:/src" -w /src oraclelinux:8 packaging/linux/build-native.sh
#
# Produces cli/target/maven-tools for the container's architecture (x86_64 or aarch64).
set -euo pipefail

dnf -y -q install gcc glibc-devel zlib-devel tar gzip unzip findutils >/dev/null
dnf -y -q --enablerepo=ol8_codeready_builder install zlib-static >/dev/null

case "$(uname -m)" in
  x86_64) arch=x64 ;;
  aarch64) arch=aarch64 ;;
  *) echo "unsupported architecture $(uname -m)" >&2; exit 1 ;;
esac
archive="graalvm-jdk-25_linux-${arch}_bin.tar.gz"
url="https://download.oracle.com/graalvm/25/latest/$archive"
work="$(mktemp -d)"
curl -fsSL -o "$work/$archive" "$url"
echo "$(curl -fsSL "$url.sha256")  $work/$archive" | sha256sum -c --quiet -
mkdir -p /opt/graalvm
tar -xzf "$work/$archive" -C /opt/graalvm --strip-components=1
export JAVA_HOME=/opt/graalvm PATH="/opt/graalvm/bin:$PATH"
java -version 2>&1 | head -1

./mvnw -B -q -pl cli -am -Pnative-cli,native-static-nolibc package -DskipTests
