[CmdletBinding()]
param(
    [string]$RepositoryRoot = ""
)

# Coverage includes .rs, .swift, .py, .mjs, .tsv, .sh and the existing text
# extensions, plus IPv4/IPv6/ts3server URLs, non-documentation HTTP(S) hosts,
# sensitive filenames/suffixes, private-key blocks, provider tokens, and
# hard-coded secret assignments. Rules live in repository_privacy.py so they
# are unit-tested on every platform without duplicating matching logic.
$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest
if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
} else {
    $repositoryRoot = (Resolve-Path $RepositoryRoot).Path
}
$scanner = Join-Path $PSScriptRoot "repository_privacy.py"
$python = Get-Command python3 -ErrorAction SilentlyContinue
if ($null -eq $python) {
    $python = Get-Command python -ErrorAction SilentlyContinue
}
if ($null -eq $python) {
    throw "Python 3 is required for the repository privacy scan"
}
& $python.Source $scanner --root $repositoryRoot
exit $LASTEXITCODE
