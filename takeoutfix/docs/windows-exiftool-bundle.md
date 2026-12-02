# Windows ExifTool bundle

The Windows ZIP uses the ExifTool 13.64 launcher and metadata code with the Strawberry Perl 5.42.3.1 runtime. The replacement updates the Perl zlib binding implicated in CVE-2026-4176. The Unix archive comes directly from the ExifTool publisher. [CPANSec advisory](https://lists.security.metacpan.org/cve-announce/msg/38393284/)

| Build input | SHA-256 |
| --- | --- |
| [ExifTool 13.64 Windows archive](https://sourceforge.net/projects/exiftool/files/checksums-13.64.txt/download) | `72c29c44d1e860eebcaefa71692d979af9858fe9a6d7d791a5e7f1dac77804af` |
| [Strawberry Perl 5.42.3.1 x64 portable ZIP](https://strawberryperl.com/) | `6a081a811781c30aca51dbc036afd93092af91e3297901f02c17043795a10690` |
| [Win32::FindFile 0.15](https://metacpan.org/release/GRIAN/Win32-FindFile-0.15) | `bfd4ef029f0a0e0d0c952d8bdc1bbfdf1ca63e4bb120752d35597e4e9a6e9578` |
| [IO::Compress::Brotli 0.023](https://metacpan.org/release/TIMLEGGE/IO-Compress-Brotli-0.023) | `fb30386115589dbdc71ff3ab0af1b67c33c202df4bbdb4e00093f1c50a2cf2f8` |
| [File::Slurper 0.014](https://metacpan.org/release/LEONT/File-Slurper-0.014) for Brotli tests | `d5a36487339888c3cd758e648160ee1d70eb4153cacbaff57846dbcefb344b0c` |

## Build notes

1. Use the verified Strawberry Perl toolchain, with its `perl/bin` and `c/bin` on the build PATH. In Win32::FindFile’s `FindFile.xs`, rename the private `nil()` declaration in `Win32::FindFile::_WFT` to `overload_marker()`, retaining `OVERLOAD: )`. Current XS tooling generates its own `nil` C symbol. Build with `perl Makefile.PL`, `gmake`, and `gmake test`.
2. In Brotli’s `Makefile.PL`, point the CMake lookup at the verified toolchain’s `cmake` executable and remove the corresponding `Alien::cmake3` import and prerequisite declarations. Use the verified File::Slurper source on the test include path. Run the same build and test commands.
3. Keep the upstream launcher as `exiftool.exe`. Keep ExifTool’s script, `Image/` tree, `File/RandomAccess` sources, and notices under `exiftool_files`. Use Strawberry Perl’s `perl.exe`, `perl542.dll`, bundled compiler runtime DLLs and `liblzma-5__.dll`, and its `perl/lib` tree excluding `CORE/`. Copy matching modules from Strawberry Perl’s site and vendor libraries for the remaining paths in the original bundle. Add the rebuilt FindFile and Brotli Perl modules and XS DLLs, preserving their paths relative to `lib`. Include the runtime and module notices.
4. Run the ExifTool provisioning and restoration tests on Windows. Verify both rebuilt modules load from the extracted bundle and confirm Perl reports Compress::Raw::Zlib 2.222 or later. In the release workflow, pin the SHA-256 of the exact ZIP that passed verification.
