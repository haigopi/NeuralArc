# NeuralArc Windows Release 3.3.1

## Artifact
- File: NeuralArc-3.3.1.exe
- Path: artifacts/windows/NeuralArc-3.3.1.exe

## Install
1. Run the EXE installer.
2. Follow installer prompts.
3. Launch NeuralArc from Start Menu.

## Verify checksum (optional, PowerShell)
powershell:
  Get-FileHash "C:\path\to\NeuralArc-3.3.1.exe" -Algorithm SHA256

## Changes
- Reduce log noise and isolate mode refreshes (b5e7d95)
- Harden position reconciliation and exit handling (2bc21bf)

