# NeuralArc Linux Release 3.3.1

## Artifact
- File: NeuralArc-3.3.1.deb
- Path: artifacts/linux/NeuralArc-3.3.1.deb

## Install
1. Install the DEB package (for Debian/Ubuntu-based distributions).
2. Launch NeuralArc from applications menu.

## Verify checksum (optional)
zsh:
  cd /Users/gopimac/Documents/Workspace/NeuralArc
  sha256sum artifacts/linux/NeuralArc-3.3.1.deb

## Changes
- Reduce log noise and isolate mode refreshes (b5e7d95)
- Harden position reconciliation and exit handling (2bc21bf)

