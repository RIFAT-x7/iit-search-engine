# Phase 8A LAN foundation

Phase 6F completed the multi-format milestone. Phase 8A prioritizes a
desktop and two laptops on the same trusted home network. Use the
fictional Harbor Lantern fixtures. Institutional deployment and access
to nonpublic material require separately approved security and permissions.
[Remaining SPL-1 milestones](../PLANNED_FEATURES.md#remaining-post-midterm-milestones)

## Exposure and configuration

`SearchServer --managed-lan <private-ipv4> <port>` starts two HTTP listeners
against one `DocumentStore` and its published `SearchEngine` generation.
The working directory must contain the fixed `web/` assets and a `data/`
parent. The dedicated ignored store is `data/lan-demo/`, separate from
`data/managed/` and `data/managed-mixed/`.

| Listener | Access |
| --- | --- |
| `127.0.0.1:8080` | Desktop search and bearer-protected Document Manager. The existing loopback, Host and Origin checks apply. |
| Selected private IPv4 and port | GET-only search, health, fixed reader/browser assets, canonical text, TXT raw view and exact original downloads. Admin routes and assets are absent. |

The LAN address must be a literal RFC 1918 IPv4 address assigned to an
active local interface with a subnet that admits multiple hosts. Use an
explicit port from 1024 to 65535 other than 8080. The LAN listener rejects
non-private or off-subnet peers, a Host other than the exact selected
`address:port`, and an Origin other than its own when a request supplies
one. It grants no CORS access. The local and LAN listeners use separate
HTTP worker pools. Administration publishes updates into the shared index.
A search and a later reader request can independently observe different
complete generations during a write.

By default, all previous modes bind only to loopback. On LAN the documents,
queries and originals have no confidentiality from hosts that can reach
the service. Keep it on a trusted network, avoid router port forwarding
and use an isolated working directory containing only fictional inputs.

## Prepare and start the desktop

Follow the [Phase 6F build and fixture generation steps](PHASE_6F_FINAL_ACCEPTANCE_RUNBOOK.md#prepare-a-fresh-demo-from-a-checkout)
to build the approved Maven classpath and create a new `$demo` directory.
Use Eclipse Temurin `25.0.5.1+2` at
`C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot` and the
Maven-generated `target\runtime-classpath.txt`. Those steps set `$java`,
`$appCp` and `$demo`. Use the same fictional originals and revised PDF.

On the desktop, find the active physical interface and its IPv4 address.
The two laptops should be on the same home network and within that
interface's subnet. Avoid isolated guest Wi-Fi. Substitute the current
desktop IP in the launch block and choose a free port.

```powershell
Get-NetIPConfiguration | Select-Object InterfaceAlias, IPv4Address
Get-NetConnectionProfile | Select-Object InterfaceAlias, NetworkCategory

$lanAddress = '192.168.0.107'  # Replace if the desktop address changes.
$lanPort = 8081
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if ($listeners | Where-Object { $_.Port -in @(8080, $lanPort) }) {
    throw 'One of the selected ports already has a listener.'
}
$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
$token = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
[Array]::Clear($bytes, 0, $bytes.Length)
Push-Location -LiteralPath $demo
try {
    $env:IIT_SEARCH_ADMIN_TOKEN = $token
    Set-Clipboard -Value $token
    & $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo\tmp" -cp $appCp SearchServer --managed-lan $lanAddress $lanPort
} finally {
    Remove-Item Env:\IIT_SEARCH_ADMIN_TOKEN -ErrorAction SilentlyContinue
    if ((Get-Clipboard -Raw -ErrorAction SilentlyContinue) -ceq $token) {
        Set-Clipboard -Value 'IIT LAN demo'
    }
    $token = $null
    Pop-Location
}
```

The desktop administrator uses `http://127.0.0.1:8080/admin.html`.
Paste the token only into that loopback page. Replace the clipboard contents
after pasting. Keep the token out of command history, screenshots and test
records. The laptops open `http://192.168.0.107:8081/` using the launch IP
and port. Compare the address and labels if a browser follows a saved URL.

Stop the foreground process with **Ctrl+C** after writes finish. Check both
ports from the original PowerShell prompt:

```powershell
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
if ($listeners | Where-Object { $_.Port -in @(8080, $lanPort) }) {
    throw 'A selected port still has a listener. Identify it before taking action.'
}
'Both selected ports are free.'
```

### Proposed firewall rule, only if required and separately approved

First test the desktop LAN URL and try both laptops. The observed Ethernet
profile is **Public**. If the firewall blocks laptop connections on the trusted
home network, the proposed exception targets only the desktop's chosen
address and TCP port, the exact Java executable, the Ethernet interface,
the observed profile, and the two laptop IPv4 addresses. It leaves loopback
port 8080 outside the rule. The student should confirm both laptop addresses
and the network profile before asking for approval. If the network is
untrusted, stop the demonstration.

After approval, in an elevated Windows PowerShell window, substitute the
two laptop addresses and the current desktop settings. The script refuses
to create a rule if the example laptop placeholders remain or a rule with
the same name already exists. Confirm the current profile is still Public
before applying. Keep the rule only for the acceptance session.

```powershell
$rule = 'IITSearch-Phase8A-LAN-Demo'
$java = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot\bin\java.exe'
$lanAddress = '192.168.0.107'
$lanPort = 8081
$laptops = @('REPLACE-LAPTOP-1-IP', 'REPLACE-LAPTOP-2-IP')
$adapterIp = Get-NetIPAddress -AddressFamily IPv4 -InterfaceAlias 'Ethernet' -IPAddress $lanAddress
if (-not $adapterIp -or $adapterIp.PrefixLength -ne 24) {
    throw 'Recheck the approved Ethernet address and /24 subnet.'
}
$prefix = $lanAddress.Substring(0, $lanAddress.LastIndexOf('.') + 1)
foreach ($laptop in $laptops) {
    $parsed = $null
    if (-not [Net.IPAddress]::TryParse($laptop, [ref]$parsed) -or
        $parsed.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork -or
        $parsed.ToString() -cne $laptop -or -not $laptop.StartsWith($prefix)) {
        throw 'Enter two confirmed laptop IPv4 addresses on the desktop subnet.'
    }
}
if ($laptops[0] -eq $laptops[1] -or $lanAddress -in $laptops) {
    throw 'Enter two different client addresses.'
}
$remoteScope = @($laptops | ForEach-Object { "$_/32" })
if ((Get-NetConnectionProfile -InterfaceAlias 'Ethernet').NetworkCategory -ne 'Public') {
    throw 'Recheck the active network profile and approved rule scope.'
}
if (Get-NetFirewallRule -Name $rule -ErrorAction SilentlyContinue) {
    throw 'A firewall rule with this name already exists.'
}
New-NetFirewallRule -Name $rule -DisplayName 'IIT Search Phase 8A two-laptop demo' `
    -Direction Inbound -Action Allow -Enabled True -Profile Public `
    -InterfaceAlias 'Ethernet' -Protocol TCP -LocalAddress $lanAddress -LocalPort $lanPort `
    -RemoteAddress $remoteScope -Program $java -EdgeTraversalPolicy Block
```

After the session remove only the rule created above:

```powershell
Remove-NetFirewallRule -Name 'IITSearch-Phase8A-LAN-Demo'
Get-NetFirewallRule -Name 'IITSearch-Phase8A-LAN-Demo' -ErrorAction SilentlyContinue
```

## Three-device acceptance

Use Microsoft Edge on the desktop and both laptops. Record each laptop
separately with PASS, FAIL or NOT RUN and what was observed.

| Check | Desktop | Laptop 1 | Laptop 2 |
| --- | --- | --- | --- |
| Start and confirm loopback and LAN listeners | Verify both endpoints and their owner | Open LAN page | Open LAN page |
| Upload three fictional originals | Unlock on loopback, upload TXT, PDF and DOCX via native picker | Run `lantern` after upload | Run `lantern` after upload |
| Verify read-only retrieval | Confirm the same three results locally | Check names, order, highlights and all three document types | Repeat independently |
| Verify canonical readers and downloads | Supply fixture hashes | Open PDF/DOCX readers, TXT raw view and verify original hashes | Repeat independently |
| Verify a new generation | Replace `pier-map.pdf` using `revised-map.pdf` | Search `silverwake` and `glasswake` | Search `silverwake` and `glasswake` |
| Confirm admin isolation | Confirm manager still works on loopback | Try LAN `/admin.html` and API paths below | Repeat independently |
| Restart and verify persistence | Stop, check both ports, restart in the same directory | Confirm revised result persists | Confirm revised result persists |
| Final shutdown | Lock, press Ctrl+C, verify ports, remove approved rule if used | Refresh after shutdown | Refresh after shutdown |

After the initial uploads, `lantern` returns `lantern-notice.txt`,
`pier-map.pdf` and `watch-notes.docx` in that order. Phrase `harbor lantern`
returns TXT and PDF. Top 1 for `lantern` returns TXT. After replacement,
`silverwake` returns `pier-map.pdf` and `glasswake` has zero results.
Use the
[Phase 6F fixture hashes](PHASE_6F_FINAL_ACCEPTANCE_RUNBOOK.md#recreate-the-fictional-inputs)
for browser downloads before replacement. Compare a downloaded revised
`pier-map.pdf` against the `revised-map.pdf` fixture hash.

From **each laptop** use a browser for `/admin.html` and optionally use
the following commands to check both inventory and write rejection.
Use only this owned demo listener. The write probe sends a fictional
string without a credential. Both API requests should return HTTP 404.
The administrator token stays on the desktop.

```powershell
$lan = 'http://192.168.0.107:8081'
curl.exe -i "$lan/admin/documents"
curl.exe -i -X POST -H 'Content-Type: text/plain' --data-binary 'fictional probe' "$lan/admin/documents?name=remote-probe.txt"
```

Inspect the local inventory to confirm the probe never created a document.
If either laptop cannot connect, record the browser error and check the
current IPv4, home-network subnet, firewall scope and client isolation.
Cross-computer acceptance was completed by student report on the desktop,
personal laptop and uncle's laptop. See the reconciled 13-entry record in
`out/8a-99790ba2/manual/THREE-DEVICE-RESULTS.txt`. All checks were reported
PASS, including reader and original-download hashes, replacement visibility,
administrative GET/POST rejection (HTTP 404), restart persistence, shutdown
and port release. No firewall rule was needed or installed. These are
student-operated observations, not Codex-run or independently reproduced
physical tests; exact timestamps and browser versions were not recorded.
Phase 6F local browser evidence remains historical.
