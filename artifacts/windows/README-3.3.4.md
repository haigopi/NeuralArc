# NeuralArc Windows Release 3.3.4

## Artifact
- File: NeuralArc-3.3.4.exe
- Path: artifacts/windows/NeuralArc-3.3.4.exe

## Install
1. Run the EXE installer.
2. Follow installer prompts.
3. Launch NeuralArc from Start Menu.

## Verify checksum (optional, PowerShell)
powershell:
  Get-FileHash "C:\path\to\NeuralArc-3.3.4.exe" -Algorithm SHA256

## Changes
- Add grouped conviction scoring and shared cache (7bb99ef)
- Rank loss harvests; pause exhausted OpenAI (ce48821)
- Add guarded year-end tax-loss harvesting (d8a00d1)

