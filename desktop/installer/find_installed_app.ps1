<#
What Windows knows about an installed application.

The claim this answers is the one a person can check by opening Settings: is the product in the list
of installed applications, at what version, from which publisher, and does the uninstall button in
that list point at a program that exists. It reads the same Uninstall keys the list is built from --
per-user first, because this installer asks for no administrator and so registers itself for the
account that ran it.

Output is `key=value` lines, and nothing at all when Windows does not list the product. Reporting an
absence is this script's job; deciding that an absence is a failure belongs to the caller, which is
why a not-found run still exits 0.

A key that cannot be read is skipped rather than fatal. The Uninstall hive on a real machine holds
entries from every application that was ever installed there, and one of them having a permission
this account lacks says nothing about whether this product is installed.
#>
param(
    [Parameter(Mandatory = $true)][string]$DisplayName
)

$roots = @(
    'HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall',
    'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall',
    'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall'
)

foreach ($root in $roots) {
    if (-not (Test-Path $root)) { continue }
    try {
        $keys = @(Get-ChildItem $root -ErrorAction Stop)
    } catch {
        Write-Warning "could not enumerate ${root}: $_"
        continue
    }
    foreach ($key in $keys) {
        try {
            $properties = Get-ItemProperty $key.PSPath -ErrorAction Stop
        } catch {
            continue
        }
        if ($properties.DisplayName -ne $DisplayName) { continue }
        Write-Output "name=$($properties.DisplayName)"
        Write-Output "version=$($properties.DisplayVersion)"
        Write-Output "publisher=$($properties.Publisher)"
        Write-Output "uninstall=$($properties.UninstallString)"
        Write-Output "icon=$($properties.DisplayIcon)"
        Write-Output "key=$($key.PSChildName)"
        exit 0
    }
}

exit 0
