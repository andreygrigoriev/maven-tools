#!/usr/bin/env bash
# Renders the Scoop manifest for a release from the Windows checksum file that the release
# workflow attaches to the GitHub Release (maven-tools-<version>-windows-x86_64.zip.sha256).
# The release workflow pushes it to bucket/maven-tools.json in andreygrigoriev/homebrew-tap,
# which Scoop reads as a bucket:
#
#   scoop bucket add andreygrigoriev https://github.com/andreygrigoriev/homebrew-tap
#   scoop install maven-tools
#
#   packaging/scoop/render-manifest.sh <version> <dist-dir> > maven-tools.json
set -euo pipefail

if [ $# -ne 2 ]; then
    echo "usage: $0 <version> <dist-dir>" >&2
    exit 2
fi
version=$1
dist=$2
name="maven-tools-$version-windows-x86_64"
file="$dist/$name.zip.sha256"
[ -f "$file" ] || { echo "missing checksum file: $file" >&2; exit 1; }
hash=$(cut -d' ' -f1 "$file")
[[ $hash =~ ^[0-9a-f]{64}$ ]] || { echo "not a sha256 in $file: $hash" >&2; exit 1; }

cat <<JSON
{
    "version": "$version",
    "description": "Maven dependency CLI and agent skill: effective versions, latest versions, upgrades, CVEs, health",
    "homepage": "https://github.com/andreygrigoriev/maven-tools",
    "license": "MIT",
    "architecture": {
        "64bit": {
            "url": "https://github.com/andreygrigoriev/maven-tools/releases/download/v$version/$name.zip",
            "hash": "$hash",
            "extract_dir": "$name"
        }
    },
    "bin": [
        "maven-tools.exe",
        [
            "install.ps1",
            "maven-tools-install-skill"
        ]
    ],
    "notes": "Run maven-tools-install-skill to give your coding agents the maven-pom-resolve skill.",
    "checkver": "github",
    "autoupdate": {
        "architecture": {
            "64bit": {
                "url": "https://github.com/andreygrigoriev/maven-tools/releases/download/v\$version/maven-tools-\$version-windows-x86_64.zip",
                "extract_dir": "maven-tools-\$version-windows-x86_64"
            }
        },
        "hash": {
            "url": "\$url.sha256"
        }
    }
}
JSON
