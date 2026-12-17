$ErrorActionPreference = 'Stop'
$file = Join-Path (Get-Location).Path 'source.pptx'
$output = Join-Path (Get-Location).Path 'slides'

try {
    $app = New-Object -ComObject PowerPoint.Application
} catch {
    [Console]::Error.WriteLine($_.ToString())
    exit 2
}

$presentations = $null
$presentation = $null
$slides = $null
$pageSetup = $null
try {
    $previousSecurity = $app.AutomationSecurity
    try {
        # Disable macros and open read-only without displaying the presentation.
        $app.AutomationSecurity = 3
        $presentations = $app.Presentations
        $presentation = $presentations.Open($file, -1, 0, 0)
    } finally {
        $app.AutomationSecurity = $previousSecurity
    }

    $slides = $presentation.Slides
    $count = $slides.Count
    if ($count -lt 1 -or $count -gt 500) {
        exit 3
    }

    $pageSetup = $presentation.PageSetup
    $scale = 1920 / [Math]::Max($pageSetup.SlideWidth, $pageSetup.SlideHeight)
    $width = [Math]::Max(1, [int]($pageSetup.SlideWidth * $scale))
    $height = [Math]::Max(1, [int]($pageSetup.SlideHeight * $scale))
    for ($index = 1; $index -le $count; $index++) {
        $slide = $slides.Item($index)
        try {
            $image = Join-Path $output ('slide-{0:D4}.png' -f $index)
            $slide.Export($image, 'PNG', $width, $height)
            if (-not (Test-Path -LiteralPath $image -PathType Leaf)) {
                throw "PowerPoint did not export slide $index."
            }
        } finally {
            [void][Runtime.InteropServices.Marshal]::ReleaseComObject($slide)
        }
    }
} catch {
    [Console]::Error.WriteLine($_.ToString())
    exit 1
} finally {
    try {
        if ($null -ne $presentation) {
            $presentation.Close()
        }
    } finally {
        # Release only our references. PowerPoint may already be open with other documents.
        foreach ($reference in @($pageSetup, $slides, $presentation, $presentations, $app)) {
            if ($null -ne $reference) {
                [void][Runtime.InteropServices.Marshal]::ReleaseComObject($reference)
            }
        }
    }
}

# The importer runs this script in its own process. Avoid waiting for the
# PowerShell host to shut down after the last COM reference was released.
[Environment]::Exit(0)
