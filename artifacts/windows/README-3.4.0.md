# NeuralArc Windows Release 3.4.0

## Artifact
- File: NeuralArc-3.4.0.exe
- Path: artifacts/windows/NeuralArc-3.4.0.exe

## Install
1. Run the EXE installer.
2. Follow installer prompts.
3. Launch NeuralArc from Start Menu.

## Verify checksum (optional, PowerShell)
powershell:
  Get-FileHash "C:\path\to\NeuralArc-3.4.0.exe" -Algorithm SHA256

## Changes
- Delete broker-empty rows during grid cleanup (7f5c032)
- List small losses in manual harvest plans (095bcbb)
- Add tax estimates and wash-sale warnings (f30f31d)

