$ErrorActionPreference = 'Stop'
$root = 'D:\sepsis-registry'
Set-Location $root

$yaml = Get-Content 'backend\src\main\resources\application.yml'
function Read-MongoSection([string]$section) {
    $current = $false
    $values = @{}
    foreach ($line in $yaml) {
        if ($line -match '^  ([A-Za-z0-9_-]+):\s*$') {
            $current = $Matches[1] -eq $section
            continue
        }
        if ($current -and $line -match '^\s{4}([A-Za-z0-9_-]+):\s*(.*?)\s*$') {
            $values[$Matches[1]] = $Matches[2].Trim('"').Trim("'")
        }
    }
    if (-not $values.Count) { throw "Missing mongodb.$section in application.yml" }
    return $values
}
foreach ($section in @('smartcare', 'datacenter', 'registry')) {
    $config = Read-MongoSection $section
    $prefix = 'MONGODB_' + $section.ToUpperInvariant()
    foreach ($key in @('host', 'port', 'database', 'username', 'password', 'authentication-database')) {
        $envName = $prefix + '_' + $key.Replace('-', '_').ToUpperInvariant()
        [Environment]::SetEnvironmentVariable($envName, $config[$key], 'Process')
    }
    if (-not $config.username -or -not $config.password -or -not $config['authentication-database'] -or $config.username.StartsWith('请填写') -or $config.password.StartsWith('请填写') -or $config['authentication-database'].StartsWith('请填写')) {
        throw "请先在 application.yml 中填写 mongodb.$section 的真实认证库、用户名和密码。"
    }
}

function Export-MongoJson([string]$ScriptPath, [string]$OutputPath) {
    $env:MONGOSH_TARGET_SCRIPT = $ScriptPath
    $result = & mongosh --nodb --quiet --file analysis\mongosh_runner.js
    $exitCode = $LASTEXITCODE
    Remove-Item Env:\MONGOSH_TARGET_SCRIPT -ErrorAction SilentlyContinue
    if ($exitCode -ne 0) { throw "mongosh failed: $ScriptPath (exit $exitCode)" }
    $result | Set-Content -Encoding utf8 $OutputPath
}
function Invoke-AnalysisScript([string]$ScriptPath) {
    & python $ScriptPath
    if ($LASTEXITCODE -ne 0) { throw "Python analysis failed: $ScriptPath (exit $LASTEXITCODE)" }
}

Export-MongoJson 'analysis\build_windows.js' 'analysis\window_features.json'
Export-MongoJson 'analysis\build_sofa.js' 'analysis\sofa_trajectory_features.json'
Export-MongoJson 'analysis\outcome_link.js' 'analysis\deidentified_outcomes.json'
Export-MongoJson 'analysis\demographic_link.js' 'analysis\deidentified_demographics.json'
Invoke-AnalysisScript 'analysis\run_cluster.py'
Invoke-AnalysisScript 'analysis\validate_and_adjust.py'
Invoke-AnalysisScript 'analysis\finalize_reports.py'
Invoke-AnalysisScript 'analysis\k_selection.py'
Invoke-AnalysisScript 'analysis\resampling_stability.py'
Invoke-AnalysisScript 'analysis\analyze_k2.py'
Invoke-AnalysisScript 'analysis\summarize_sofa.py'
Invoke-AnalysisScript 'analysis\baseline_0_24_cluster.py'
Invoke-AnalysisScript 'analysis\temporal_validation.py'
Invoke-AnalysisScript 'analysis\prepare_clinical_review_sample.py'
Invoke-AnalysisScript 'analysis\write_manifest.py'


