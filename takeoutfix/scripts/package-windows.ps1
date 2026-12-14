param(
    [string]$AppImage = (Join-Path $PSScriptRoot '../build/compose/binaries/main/app/TakeoutFix'),
    [string]$OutputDirectory = (Join-Path $PSScriptRoot '../build/windows-installers'),
    [string]$WixBin
)

$ErrorActionPreference = 'Stop'
$image = (Resolve-Path -LiteralPath $AppImage).Path
[xml]$imageState = Get-Content -LiteralPath (Join-Path $image 'app/.jpackage.xml') -Raw
$version = $imageState.'jpackage-state'.'app-version'
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Expected a three-part Windows app version.' }

if (!$WixBin -and $env:WIX) { $WixBin = Join-Path $env:WIX 'bin' }
if ($WixBin) { $env:Path = "$((Resolve-Path -LiteralPath $WixBin).Path);$env:Path" }
$packager = Join-Path $env:JAVA_HOME 'bin/jpackage.exe'
$dark = (Get-Command dark.exe -CommandType Application).Source
$output = (New-Item -ItemType Directory -Force -Path $OutputDirectory).FullName
$work = (New-Item -ItemType Directory -Path (Join-Path $output ('work-' + [guid]::NewGuid().ToString('N').Substring(0, 8)))).FullName
$branding = (New-Item -ItemType Directory -Path (Join-Path $work 'branding')).FullName
$source = Join-Path $PSScriptRoot '../src/main/resources/wix'
$template = Get-Content -LiteralPath (Join-Path $source 'main.wxs') -Raw
foreach ($asset in 'banner.bmp', 'dialog.bmp') {
    Copy-Item -LiteralPath (Join-Path $source $asset) -Destination $branding
    $assetPath = [System.Security.SecurityElement]::Escape((Join-Path $branding $asset))
    $template = $template.Replace('Value="' + $asset + '"', 'Value="' + $assetPath + '"')
}
Set-Content -LiteralPath (Join-Path $branding 'main.wxs') -Value $template -Encoding utf8NoBOM

$common = @(
    '--app-image', $image, '--name', 'TakeoutFix', '--vendor', 'TakeoutFix', '--app-version', $version,
    '--win-per-user-install', '--win-dir-chooser', '--win-shortcut', '--win-menu', '--win-menu-group', 'TakeoutFix',
    '--license-file', (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../LICENSE')).Path,
    '--resource-dir', $branding
)
foreach ($format in 'msi', 'exe') {
    & $packager --type $format --dest $work --temp (Join-Path $work "$format-temp") @common
    if ($LASTEXITCODE -ne 0) { throw "Windows packaging failed for $format ($LASTEXITCODE)." }
}

$standaloneMsi = Join-Path $work "TakeoutFix-$version.msi"
$bundledMsi = Join-Path $work "exe-temp/images/win-exe.image/TakeoutFix-$version.msi"
$setupExe = Join-Path $work "TakeoutFix-$version.exe"
# Read the EXE as a data file. This verifies its Windows resource without running it.
if (-not ('TakeoutFixInstallerResource' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;

public static class TakeoutFixInstallerResource
{
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr LoadLibraryEx(string file, IntPtr reserved, uint flags);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr FindResource(IntPtr module, string name, IntPtr type);
    [DllImport("kernel32.dll")]
    private static extern uint SizeofResource(IntPtr module, IntPtr resource);
    [DllImport("kernel32.dll")]
    private static extern IntPtr LoadResource(IntPtr module, IntPtr resource);
    [DllImport("kernel32.dll")]
    private static extern IntPtr LockResource(IntPtr resource);
    [DllImport("kernel32.dll")]
    private static extern bool FreeLibrary(IntPtr module);

    public static string MsiSha256(string file)
    {
        const uint LoadAsData = 2;
        const int RawDataResource = 10;
        IntPtr module = LoadLibraryEx(file, IntPtr.Zero, LoadAsData);
        if (module == IntPtr.Zero) throw new IOException("Could not open the setup EXE as a data file.");
        try
        {
            IntPtr resource = FindResource(module, "MSI", new IntPtr(RawDataResource));
            if (resource == IntPtr.Zero) throw new IOException("The setup EXE has no MSI resource.");
            uint length = SizeofResource(module, resource);
            IntPtr data = LockResource(LoadResource(module, resource));
            if (length == 0 || data == IntPtr.Zero) throw new IOException("Could not read the embedded MSI.");
            using (var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
            {
                byte[] buffer = new byte[64 * 1024];
                int size = checked((int)length);
                for (int offset = 0; offset < size;)
                {
                    int count = Math.Min(buffer.Length, size - offset);
                    Marshal.Copy(IntPtr.Add(data, offset), buffer, 0, count);
                    hash.AppendData(buffer, 0, count);
                    offset += count;
                }
                return Convert.ToHexString(hash.GetHashAndReset());
            }
        }
        finally { FreeLibrary(module); }
    }
}
'@
}
if ([TakeoutFixInstallerResource]::MsiSha256($setupExe) -ne (Get-FileHash -LiteralPath $bundledMsi -Algorithm SHA256).Hash) {
    throw 'The MSI embedded in the setup EXE differs from the MSI selected for inspection.'
}
foreach ($msi in $standaloneMsi, $bundledMsi) {
    $metadata = Join-Path (Split-Path $msi) 'installer.wxs'
    & $dark -nologo -o $metadata $msi
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the Windows installer.' }
    [xml]$model = Get-Content -LiteralPath $metadata -Raw
    $newerVersion = $model.SelectSingleNode("//*[local-name()='UpgradeVersion' and @Property='JP_DOWNGRADABLE_FOUND']")
    $block = $model.SelectSingleNode("//*[local-name()='InstallExecuteSequence']/*[local-name()='Custom' and @Action='JpDisallowDowngrade']")
    if ($newerVersion.OnlyDetect -ne 'yes' -or $newerVersion.Minimum -ne $version -or $block.InnerText -ne 'JP_DOWNGRADABLE_FOUND') {
        throw 'Windows installer is missing its downgrade guard.'
    }

    # Administrative extraction expands the package without registering or launching the app.
    $inspection = New-Item -ItemType Directory -Path (Join-Path (Split-Path $msi) 'inspection')
    $arguments = '/a "{0}" /qn /norestart TARGETDIR="{1}"' -f $msi, $inspection.FullName
    $process = Start-Process -FilePath (Join-Path $env:SystemRoot 'System32/msiexec.exe') -ArgumentList $arguments -WindowStyle Hidden -Wait -PassThru
    if ($process.ExitCode -ne 0) { throw "Could not extract the Windows installer ($($process.ExitCode))." }
    $runtime = Join-Path $inspection.FullName 'TakeoutFix/runtime'
    $release = Get-Content -LiteralPath (Join-Path $runtime 'release') -Raw
    if ($release -notmatch '(?m)^JAVA_VERSION="(21\.\d+\.\d+(?:\.\d+)?)"\r?$' -or
        [version]$Matches[1] -lt [version]'21.0.13.1') {
        throw 'The Windows installer must bundle Java 21.0.13.1 or later in the Java 21 series.'
    }
    $sourceJvm = Join-Path $image 'runtime/bin/server/jvm.dll'
    $packagedJvm = Join-Path $runtime 'bin/server/jvm.dll'
    if ((Get-FileHash -LiteralPath $sourceJvm).Hash -ne (Get-FileHash -LiteralPath $packagedJvm).Hash) {
        throw 'The Windows installer runtime differs from the verified app image.'
    }
    Write-Output "Verified bundled Java version $($Matches[1]) in $msi"
}
Copy-Item -LiteralPath $standaloneMsi -Destination (Join-Path $output 'TakeoutFix-Setup.msi') -Force
Copy-Item -LiteralPath $setupExe -Destination (Join-Path $output 'TakeoutFix-Setup.exe') -Force
