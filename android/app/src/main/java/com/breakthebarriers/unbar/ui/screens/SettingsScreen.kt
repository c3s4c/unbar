package com.breakthebarriers.unbar.ui.screens

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import com.breakthebarriers.unbar.ui.components.AnimatedDialog
import com.breakthebarriers.unbar.ui.components.UnbarFilterChip
import com.breakthebarriers.unbar.ui.components.TutorialAccordion
import com.breakthebarriers.unbar.ui.components.TutorialGroup
import com.breakthebarriers.unbar.ui.components.TutorialTopic
import com.breakthebarriers.unbar.ui.theme.InnerPanelRadius
import com.breakthebarriers.unbar.ui.theme.OuterCardRadius
import com.breakthebarriers.unbar.ui.theme.UnbarBlue
import com.breakthebarriers.unbar.ui.theme.UnbarOrange
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.breakthebarriers.unbar.BuildConfig
import com.breakthebarriers.unbar.R
import com.breakthebarriers.unbar.data.datastore.MANUAL_MAX_ANSWER_OPTIONS
import com.breakthebarriers.unbar.data.datastore.ResolverHealthStore
import com.breakthebarriers.unbar.data.datastore.droppedResolverTokens
import com.breakthebarriers.unbar.data.datastore.expandedResolverCount
import com.breakthebarriers.unbar.data.datastore.normalizeAetherFragmentSpec
import com.breakthebarriers.unbar.data.datastore.normalizeResolvers
import com.breakthebarriers.unbar.data.datastore.oversizeResolverRanges
import com.breakthebarriers.unbar.data.tunnel.CoreTunnelBridge
import com.breakthebarriers.unbar.data.tunnel.ResolverScanStatus
import com.breakthebarriers.unbar.data.update.AppUpdateChecker
import com.breakthebarriers.unbar.data.update.ReleaseInfo
import com.breakthebarriers.unbar.data.update.UpdateCheckResult
import com.breakthebarriers.unbar.data.update.UpdateFailureKind
import com.breakthebarriers.unbar.model.AetherIpVersion
import com.breakthebarriers.unbar.model.AetherLogLevel
import com.breakthebarriers.unbar.model.AetherNoise
import com.breakthebarriers.unbar.model.AetherProtocol
import com.breakthebarriers.unbar.model.AetherScanMode
import com.breakthebarriers.unbar.model.AetherSettings
import com.breakthebarriers.unbar.model.AetherTransport
import com.breakthebarriers.unbar.model.AppLanguage
import com.breakthebarriers.unbar.model.AppSettings
import com.breakthebarriers.unbar.model.AppThemeMode
import com.breakthebarriers.unbar.model.ConnectionMode
import com.breakthebarriers.unbar.model.DiscoveryMode
import com.breakthebarriers.unbar.model.VpnBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    settings: AppSettings,
    socksPasswordFlow: StateFlow<String>,
    resolverScanStatusFlow: StateFlow<ResolverScanStatus>,
    notificationsAllowedFlow: StateFlow<Boolean>,
    isIgnoringBatteryFlow: StateFlow<Boolean>,
    onTestResolvers: () -> Unit,
    onStopScan: () -> Unit,
    onPauseScan: () -> Unit,
    onResumeScan: () -> Unit,
    onRefreshSystemStatuses: () -> Unit,
    onSetConnectionMode: (ConnectionMode) -> Unit,
    // Backend selection (Unbar DNS tunnel vs the optional
    // Aether/WARP client). The choice is stored immediately and
    // applies on the NEXT connect; aetherAvailable is false in a
    // build that does not package the Aether native library.
    onSetVpnBackend: (VpnBackend) -> Unit = {},
    aetherAvailable: Boolean = false,
    // Aether backend settings. They are inert while the DNS backend
    // is the selected one, but they stay editable so the profile can
    // be prepared before the backend is switched.
    onSetAetherProtocol: (AetherProtocol) -> Unit = {},
    onSetAetherTransport: (AetherTransport) -> Unit = {},
    onSetAetherScanMode: (AetherScanMode) -> Unit = {},
    onSetAetherNoise: (AetherNoise) -> Unit = {},
    onSetAetherIpVersion: (AetherIpVersion) -> Unit = {},
    onSetAetherQuickReconnect: (Boolean) -> Unit = {},
    onSetAetherDataCheck: (Boolean) -> Unit = {},
    onSetAetherFragment: (Boolean) -> Unit = {},
    onSetAetherFragmentSize: (String) -> Unit = {},
    onSetAetherFragmentDelay: (String) -> Unit = {},
    onSetAetherPeer: (String) -> Unit = {},
    onSetAetherWgPeer: (String) -> Unit = {},
    onSetAetherGoolPeer: (String) -> Unit = {},
    onSetAetherMimOuterPeer: (String) -> Unit = {},
    onSetAetherMimInnerPeer: (String) -> Unit = {},
    onSetAetherKeepaliveSecs: (Int) -> Unit = {},
    onSetAetherValidateSecs: (Int) -> Unit = {},
    onSetAetherStartupSecs: (Int) -> Unit = {},
    onSetAetherReconnectSecs: (Int) -> Unit = {},
    onSetAetherLogLevel: (AetherLogLevel) -> Unit = {},
    onResetAetherSettings: () -> Unit = {},
    onSetResolverConfig: (Boolean, DiscoveryMode, List<String>, String) -> Unit,
    onImportResolverList: (List<String>, String) -> Unit,
    onClearImportedResolvers: () -> Unit,
    onSetTcpMode: (Boolean) -> Unit,
    onSetMtu: (Int) -> Unit,
    onSetMaxAnswer: (Int) -> Unit,
    // (1.0.3): resolver scan over UDP only / UDP + TCP.
    onSetScanUdpTcp: (Boolean) -> Unit = {},
    onSetSocksConfig: (Int, String, String?) -> Unit,
    onSetBandwidthLimit: (Long, Long) -> Unit,
    onSetIranGeoBypass: (Boolean) -> Unit,
    onSetCustomBypassList: (List<String>) -> Unit,
    onSetLanguage: (AppLanguage) -> Unit,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetShowSpeedsInNotification: (Boolean) -> Unit,
    onSetDiagnosticLogsEnabled: (Boolean) -> Unit,
    onOpenPerAppRouting: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenHistory: () -> Unit,
    // (1.0.3): live per-path stats for the Path diagnostics panel.
    // Called off the main thread (it is a Go Stats() call).
    pathStatsProvider: () -> List<CoreTunnelBridge.SoarPathStat> = { emptyList() }
) {
    val context = LocalContext.current
    val initialSocksPassword by socksPasswordFlow.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0. Tutorial — two-level accordion at the top of Settings.
        // Only the "Tutorial" header shows first; tapping it reveals
        // the 13 Settings topics grouped under their 5 headings, and
        // tapping a topic shows its short paragraph.
        item(key = "tutorial") {
            TutorialAccordion(
                groups = listOf(
                    TutorialGroup(
                        R.string.tutorial_settings_group_connection,
                        listOf(
                            TutorialTopic(R.string.tutorial_settings_mode_title, R.string.tutorial_settings_mode_body),
                            TutorialTopic(R.string.tutorial_settings_tcp_title, R.string.tutorial_settings_tcp_body),
                            TutorialTopic(R.string.tutorial_settings_mtu_title, R.string.tutorial_settings_mtu_body),
                            TutorialTopic(R.string.tutorial_settings_answer_title, R.string.tutorial_settings_answer_body)
                        )
                    ),
                    TutorialGroup(
                        R.string.tutorial_settings_group_resolvers,
                        listOf(
                            TutorialTopic(R.string.tutorial_settings_resolvers_title, R.string.tutorial_settings_resolvers_body),
                            TutorialTopic(R.string.tutorial_settings_test_title, R.string.tutorial_settings_test_body)
                        )
                    ),
                    TutorialGroup(
                        R.string.tutorial_settings_group_proxy,
                        listOf(
                            TutorialTopic(R.string.tutorial_settings_proxy_title, R.string.tutorial_settings_proxy_body),
                            TutorialTopic(R.string.tutorial_settings_bandwidth_title, R.string.tutorial_settings_bandwidth_body)
                        )
                    ),
                    TutorialGroup(
                        R.string.tutorial_settings_group_routing,
                        listOf(
                            TutorialTopic(R.string.tutorial_settings_bypass_title, R.string.tutorial_settings_bypass_body),
                            TutorialTopic(R.string.tutorial_settings_bypass_list_title, R.string.tutorial_settings_bypass_list_body),
                            TutorialTopic(R.string.tutorial_settings_per_app_title, R.string.tutorial_settings_per_app_body)
                        )
                    ),
                    TutorialGroup(
                        R.string.tutorial_settings_group_system,
                        listOf(
                            TutorialTopic(R.string.tutorial_settings_update_title, R.string.tutorial_settings_update_body),
                            TutorialTopic(R.string.tutorial_settings_logs_title, R.string.tutorial_settings_logs_body),
                            TutorialTopic(R.string.tutorial_settings_paths_title, R.string.tutorial_settings_paths_body)
                        )
                    )
                )
            )
        }

        // 1. Connection Mode
        item(key = "connection") {
            ConnectionSection(
                connectionMode = settings.connectionMode,
                vpnBackend = settings.vpnBackend,
                aetherAvailable = aetherAvailable,
                tcpMode = settings.tcpMode,
                mtu = settings.mtu,
                maxAnswer = settings.maxAnswer,
                onSetConnectionMode = onSetConnectionMode,
                onSetVpnBackend = onSetVpnBackend,
                onSetTcpMode = onSetTcpMode,
                onSetMtu = onSetMtu,
                onSetMaxAnswer = onSetMaxAnswer
            )
        }

        // 2. Aether (Cloudflare WARP) — the optional backend's own
        // settings. It sits right after the Connection card, where the
        // backend itself is chosen.
        item(key = "aether") {
            AetherSection(
                settings = settings.aether,
                onSetProtocol = onSetAetherProtocol,
                onSetTransport = onSetAetherTransport,
                onSetScanMode = onSetAetherScanMode,
                onSetNoise = onSetAetherNoise,
                onSetIpVersion = onSetAetherIpVersion,
                onSetQuickReconnect = onSetAetherQuickReconnect,
                onSetDataCheck = onSetAetherDataCheck,
                onSetFragment = onSetAetherFragment,
                onSetFragmentSize = onSetAetherFragmentSize,
                onSetFragmentDelay = onSetAetherFragmentDelay,
                onSetPeer = onSetAetherPeer,
                onSetWgPeer = onSetAetherWgPeer,
                onSetGoolPeer = onSetAetherGoolPeer,
                onSetMimOuterPeer = onSetAetherMimOuterPeer,
                onSetMimInnerPeer = onSetAetherMimInnerPeer,
                onSetKeepaliveSecs = onSetAetherKeepaliveSecs,
                onSetValidateSecs = onSetAetherValidateSecs,
                onSetStartupSecs = onSetAetherStartupSecs,
                onSetReconnectSecs = onSetAetherReconnectSecs,
                onSetLogLevel = onSetAetherLogLevel,
                onResetDefaults = onResetAetherSettings
            )
        }

        // 3. Resolvers — Built-in or Custom only. No on/off toggle,
        // no country field, no Save button: the built-in list is
        // always the internal Iranian resolvers, Custom is only the
        // field's resolvers, and every change saves immediately.
        item(key = "resolvers") {
            ResolversSection(
                discoveryMode = settings.discoveryMode,
                customResolversJoined = settings.customResolvers.joinToString(","),
                importedResolvers = settings.importedResolvers,
                importFileName = settings.importFileName,
                importedAtMs = settings.importedAtMs,
                resolverScanStatusFlow = resolverScanStatusFlow,
                onSetResolverConfig = onSetResolverConfig,
                onImportResolverList = onImportResolverList,
                onClearImportedResolvers = onClearImportedResolvers,
                onTestResolvers = onTestResolvers,
                onStopScan = onStopScan,
                onPauseScan = onPauseScan,
                onResumeScan = onResumeScan,
                scanUdpTcp = settings.scanUdpTcp,
                onSetScanUdpTcp = onSetScanUdpTcp,
                // The Aether backend carries the DNS inside the WARP
                // tunnel: it has no resolvers of its own, so the scan
                // has nothing to scan.
                aetherBackend = settings.vpnBackend == VpnBackend.AETHER
            )
        }

        // 3. Local SOCKS Proxy Settings (Encrypted Password in Keystore)
        item(key = "proxy") {
            ProxySection(
                socksPort = settings.socksPort,
                socksUsername = settings.socksUsername,
                initialSocksPassword = initialSocksPassword,
                onSetSocksConfig = onSetSocksConfig
            )
        }

        // 4. Bandwidth Limits (KB/s in the UI, bytes/sec stored, 0 = unlimited)
        item(key = "bandwidth") {
            BandwidthSection(
                uploadLimitBps = settings.uploadLimitBps,
                downloadLimitBps = settings.downloadLimitBps,
                onSetBandwidthLimit = onSetBandwidthLimit
            )
        }

        // 5. Routing (Order: Per-app -> Iran geo bypass -> Tunnel)
        item(key = "routing") {
            RoutingSection(
                iranGeoBypass = settings.iranGeoBypass,
                customBypassListJoined = settings.customBypassList.joinToString("\n"),
                connectionMode = settings.connectionMode,
                perAppPackagesCount = settings.perAppPackages.size,
                onSetIranGeoBypass = onSetIranGeoBypass,
                onSetCustomBypassList = onSetCustomBypassList,
                onOpenPerAppRouting = onOpenPerAppRouting
            )
        }

        // 6. Language & Theme Appearance
        item(key = "appearance") {
            AppearanceSection(
                language = settings.language,
                themeMode = settings.themeMode,
                onSetLanguage = onSetLanguage,
                onSetThemeMode = onSetThemeMode
            )
        }

    // 7. System & Diagnostics
    item(key = "diagnostics") {
        SystemDiagnosticsSection(
            context = context,
            showSpeedsInNotification = settings.showSpeedsInNotification,
            diagnosticLogsEnabled = settings.diagnosticLogsEnabled,
            notificationsAllowedFlow = notificationsAllowedFlow,
            isIgnoringBatteryFlow = isIgnoringBatteryFlow,
            onRefreshSystemStatuses = onRefreshSystemStatuses,
            onSetShowSpeedsInNotification = onSetShowSpeedsInNotification,
            onSetDiagnosticLogsEnabled = onSetDiagnosticLogsEnabled,
            onOpenLogs = onOpenLogs,
            onOpenHistory = onOpenHistory,
            pathStatsProvider = pathStatsProvider
        )
    }

    item(key = "bottom_spacer") {
        Spacer(modifier = Modifier.height(68.dp))
    }
    }
}

// (1.0.21): each Settings section is its own composable with narrow,
// stable params, so a toggle re-executes only its own section —
// Compose skips every section whose params did not change. The
// top-level SettingsScreen stays thin: it only collects the flows
// and passes one field at a time down.

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionSection(
    connectionMode: ConnectionMode,
    vpnBackend: VpnBackend,
    aetherAvailable: Boolean,
    tcpMode: Boolean,
    mtu: Int,
    maxAnswer: Int,
    onSetConnectionMode: (ConnectionMode) -> Unit,
    onSetVpnBackend: (VpnBackend) -> Unit,
    onSetTcpMode: (Boolean) -> Unit,
    onSetMtu: (Int) -> Unit,
    onSetMaxAnswer: (Int) -> Unit
) {
    SettingsCard(title = stringResource(R.string.section_connection)) {
        // Backend (data plane): the original Unbar DNS tunnel
        // (default) or the optional Aether/Cloudflare-WARP client.
        // The choice applies on the NEXT connect; the running
        // tunnel is never torn down by this tap.
        Text(
            text = stringResource(R.string.backend_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            UnbarFilterChip(
                selected = vpnBackend == VpnBackend.UNBAR_DNS,
                onClick = { onSetVpnBackend(VpnBackend.UNBAR_DNS) },
                label = { Text(stringResource(R.string.backend_unbar_dns)) }
            )
            UnbarFilterChip(
                selected = vpnBackend == VpnBackend.AETHER,
                onClick = { onSetVpnBackend(VpnBackend.AETHER) },
                label = { Text(stringResource(R.string.backend_aether)) }
            )
        }
        Text(
            text = stringResource(R.string.backend_explanation),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!aetherAvailable) {
            // The native library is not in this APK (or cannot be
            // loaded on this device): say so here instead of failing
            // at connect time with a native library error. The chip
            // stays tappable so the choice is not silently changed —
            // the warning is the same whether or not Aether is the
            // selected backend.
            Text(
                text = stringResource(R.string.backend_aether_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UnbarFilterChip(
                selected = connectionMode == ConnectionMode.VPN,
                onClick = { onSetConnectionMode(ConnectionMode.VPN) },
                label = { Text(stringResource(R.string.mode_vpn)) }
            )
            UnbarFilterChip(
                selected = connectionMode == ConnectionMode.SOCKS,
                onClick = { onSetConnectionMode(ConnectionMode.SOCKS) },
                label = { Text(stringResource(R.string.mode_socks)) }
            )
        }
        SwitchRow(
            label = stringResource(R.string.tcp_mode_label),
            subtitle = stringResource(R.string.tcp_mode_explanation),
            checked = tcpMode,
            onCheckedChange = onSetTcpMode
        )
        // MTU (VPN mode only): the packet size for the tunnel. Auto
        // (1.0.34, default) measures the network interface MTU and
        // subtracts the tunnel overhead, so it fits the real path;
        // 1280 helps when pages stall, 1500 can be faster on a
        // stable link. Saves immediately on tap (no Save button),
        // applies on next connect.
        Text(
            text = stringResource(R.string.mtu_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UnbarFilterChip(
                selected = mtu == 0,
                onClick = { onSetMtu(0) },
                label = { Text(stringResource(R.string.mtu_auto)) }
            )
            listOf(1280, 1400, 1500).forEach { value ->
                UnbarFilterChip(
                    selected = mtu == value,
                    onClick = { onSetMtu(value) },
                    label = { Text(value.toString()) }
                )
            }
        }
        Text(
            text = stringResource(R.string.mtu_explanation),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // (1.0.38): MTU is not a live setting — it only takes
        // effect on the next connect (it is deliberately absent
        // from TunnelManager.applyLiveSettings). Say so with the
        // existing "applies on reconnect" string, the same
        // wording as the DNS answer-size section below.
        Text(
            text = stringResource(R.string.applies_on_reconnect),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // DNS answer size (1.0.28): the cap on how much downstream
        // data one DNS answer may carry. Auto lets the client probe
        // up to 1232 bytes; a manual value caps it. Smaller answers
        // are more likely to arrive on a lossy path, larger ones are
        // faster on a healthy path. Saves immediately on tap (no
        // Save button), applies on next connect.
        Text(
            text = stringResource(R.string.dns_answer_size_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        // (Before-release #1): FlowRow, not Row — on narrow
        // screens (Mi 9) the 5 chips did not fit and the last one
        // ("1232") was squeezed until its text broke over two
        // lines. FlowRow wraps the overflow chip cleanly onto a
        // second line instead.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            UnbarFilterChip(
                selected = maxAnswer == 0,
                onClick = { onSetMaxAnswer(0) },
                label = { Text(stringResource(R.string.dns_answer_size_auto)) }
            )
            // (1.0.3): Soar class boundaries (512+48k); 768/1024 were
            // floored by Soar to 752/992 anyway, and 1232 equals Auto.
            MANUAL_MAX_ANSWER_OPTIONS.forEach { value ->
                UnbarFilterChip(
                    selected = maxAnswer == value,
                    onClick = { onSetMaxAnswer(value) },
                    label = { Text(value.toString()) }
                )
            }
        }
        Text(
            text = stringResource(R.string.dns_answer_size_explanation),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // (1.0.3): the answer size is NOT live — Soar fixes each
        // path's answer class when the path is created — so say so
        // right under the chips.
        Text(
            text = stringResource(R.string.dns_answer_size_next_connect),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // (Hygiene, 1.0.15): mode + TCP also apply on reconnect.
        Text(
            text = stringResource(R.string.applies_on_reconnect),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// The Aether backend's own settings. The card sits right after the
// Connection card (where the backend itself is chosen) and is always
// visible and editable: a profile can be prepared before the backend
// is switched. The settings are inert while the DNS backend is
// selected — the service reads them only when it starts Aether.
//
// The groups follow the flags the upstream Aether CLI actually has:
// the transport only means something for MASQUE, the fragmentation is
// an HTTP/2-over-TCP feature, the keepalive belongs to WireGuard and
// the startup timeout to MASQUE. The hidden groups are not passed to
// the core at all.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AetherSection(
    settings: AetherSettings,
    onSetProtocol: (AetherProtocol) -> Unit,
    onSetTransport: (AetherTransport) -> Unit,
    onSetScanMode: (AetherScanMode) -> Unit,
    onSetNoise: (AetherNoise) -> Unit,
    onSetIpVersion: (AetherIpVersion) -> Unit,
    onSetQuickReconnect: (Boolean) -> Unit,
    onSetDataCheck: (Boolean) -> Unit,
    onSetFragment: (Boolean) -> Unit,
    onSetFragmentSize: (String) -> Unit,
    onSetFragmentDelay: (String) -> Unit,
    onSetPeer: (String) -> Unit,
    onSetWgPeer: (String) -> Unit,
    onSetGoolPeer: (String) -> Unit,
    onSetMimOuterPeer: (String) -> Unit,
    onSetMimInnerPeer: (String) -> Unit,
    onSetKeepaliveSecs: (Int) -> Unit,
    onSetValidateSecs: (Int) -> Unit,
    onSetStartupSecs: (Int) -> Unit,
    onSetReconnectSecs: (Int) -> Unit,
    onSetLogLevel: (AetherLogLevel) -> Unit,
    onResetDefaults: () -> Unit
) {
    SettingsCard(title = stringResource(R.string.section_aether)) {
        // What the core will actually be started with, in one line.
        Text(
            text = stringResource(
                R.string.aether_summary,
                stringResource(aetherProtocolLabelRes(settings.protocol)),
                stringResource(aetherTransportLabelRes(settings.protocol, settings.transport)),
                stringResource(aetherScanLabelRes(settings.scanMode)),
                stringResource(aetherNoiseLabelRes(settings.noise))
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.aether_applies_on_reconnect),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.aether_first_connect_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // --- Protocol ---
        Text(
            text = stringResource(R.string.aether_protocol_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AetherProtocol.entries.forEach { protocol ->
                UnbarFilterChip(
                    selected = settings.protocol == protocol,
                    onClick = { onSetProtocol(protocol) },
                    label = { Text(stringResource(aetherProtocolLabelRes(protocol))) }
                )
            }
        }
        Text(
            text = stringResource(R.string.aether_protocol_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // --- MASQUE transport (the MASQUE family only) ---
        if (settings.protocol == AetherProtocol.MASQUE ||
            settings.protocol == AetherProtocol.MIM
        ) {
            Text(
                text = stringResource(R.string.aether_transport_label),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AetherTransport.entries.forEach { transport ->
                    UnbarFilterChip(
                        selected = settings.transport == transport,
                        onClick = { onSetTransport(transport) },
                        label = { Text(stringResource(aetherTransportValueRes(transport))) }
                    )
                }
            }
            Text(
                text = stringResource(R.string.aether_transport_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // --- Endpoint scan ---
        Text(
            text = stringResource(R.string.aether_scan_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AetherScanMode.entries.forEach { mode ->
                UnbarFilterChip(
                    selected = settings.scanMode == mode,
                    onClick = { onSetScanMode(mode) },
                    label = { Text(stringResource(aetherScanLabelRes(mode))) }
                )
            }
        }
        Text(
            text = stringResource(R.string.aether_scan_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // --- Noise profile ---
        Text(
            text = stringResource(R.string.aether_noise_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AetherNoise.entries.forEach { noise ->
                UnbarFilterChip(
                    selected = settings.noise == noise,
                    onClick = { onSetNoise(noise) },
                    label = { Text(stringResource(aetherNoiseLabelRes(noise))) }
                )
            }
        }
        Text(
            text = stringResource(R.string.aether_noise_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // --- IP version ---
        Text(
            text = stringResource(R.string.aether_ip_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AetherIpVersion.entries.forEach { version ->
                UnbarFilterChip(
                    selected = settings.ipVersion == version,
                    onClick = { onSetIpVersion(version) },
                    label = { Text(stringResource(aetherIpLabelRes(version))) }
                )
            }
        }

        // --- A pinned Cloudflare edge (one field, per protocol) ---
        when (settings.protocol) {
            AetherProtocol.WIREGUARD -> AetherTextField(
                value = settings.wgPeer,
                label = stringResource(R.string.aether_wg_peer_label),
                hint = stringResource(R.string.aether_peer_hint),
                normalize = { it.trim() },
                onValueChange = onSetWgPeer
            )
            AetherProtocol.GOOL -> AetherTextField(
                value = settings.goolPeer,
                label = stringResource(R.string.aether_gool_peer_label),
                hint = stringResource(R.string.aether_peer_hint),
                normalize = { it.trim() },
                onValueChange = onSetGoolPeer
            )
            AetherProtocol.MIM -> {
                // MASQUE-in-MASQUE has two hops, and Aether refuses
                // to run them through the same address.
                AetherTextField(
                    value = settings.mimOuterPeer,
                    label = stringResource(R.string.aether_mim_outer_peer_label),
                    hint = stringResource(R.string.aether_mim_peer_hint),
                    normalize = { it.trim() },
                    onValueChange = onSetMimOuterPeer
                )
                AetherTextField(
                    value = settings.mimInnerPeer,
                    label = stringResource(R.string.aether_mim_inner_peer_label),
                    hint = stringResource(R.string.aether_mim_peer_hint),
                    normalize = { it.trim() },
                    onValueChange = onSetMimInnerPeer
                )
            }
            else -> AetherTextField(
                value = settings.peer,
                label = stringResource(R.string.aether_peer_label),
                hint = stringResource(R.string.aether_peer_hint),
                normalize = { it.trim() },
                onValueChange = onSetPeer
            )
        }

        // --- HTTP/2 fragmentation (the MASQUE family over HTTP/2) ---
        if ((settings.protocol == AetherProtocol.MASQUE ||
            settings.protocol == AetherProtocol.MIM) &&
            settings.transport == AetherTransport.H2
        ) {
            SwitchRow(
                label = stringResource(R.string.aether_fragment_label),
                checked = settings.fragment,
                onCheckedChange = onSetFragment
            )
            if (settings.fragment) {
                AetherTextField(
                    value = settings.fragmentSize,
                    label = stringResource(R.string.aether_fragment_size_label),
                    hint = stringResource(R.string.aether_fragment_size_hint),
                    normalize = { normalizeAetherFragmentSpec(it) },
                    onValueChange = onSetFragmentSize
                )
                AetherTextField(
                    value = settings.fragmentDelay,
                    label = stringResource(R.string.aether_fragment_delay_label),
                    hint = stringResource(R.string.aether_fragment_delay_hint),
                    normalize = { normalizeAetherFragmentSpec(it) },
                    onValueChange = onSetFragmentDelay
                )
                Text(
                    text = stringResource(R.string.aether_fragment_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // --- Switches ---
        SwitchRow(
            label = stringResource(R.string.aether_quick_reconnect_label),
            subtitle = stringResource(R.string.aether_quick_reconnect_note),
            checked = settings.quickReconnect,
            onCheckedChange = onSetQuickReconnect
        )
        SwitchRow(
            label = stringResource(R.string.aether_data_check_label),
            subtitle = stringResource(R.string.aether_data_check_note),
            checked = settings.dataCheck,
            onCheckedChange = onSetDataCheck
        )

        // --- Timers (0 = Aether's own default) ---
        if (settings.protocol == AetherProtocol.WIREGUARD) {
            AetherNumberField(
                value = settings.keepaliveSecs,
                label = stringResource(R.string.aether_keepalive_label),
                onValueChange = onSetKeepaliveSecs
            )
        }
        if (settings.protocol == AetherProtocol.MASQUE ||
            settings.protocol == AetherProtocol.MIM ||
            settings.protocol == AetherProtocol.WIREGUARD
        ) {
            AetherNumberField(
                value = settings.validateSecs,
                label = stringResource(R.string.aether_validate_label),
                onValueChange = onSetValidateSecs
            )
            AetherNumberField(
                value = settings.reconnectSecs,
                label = stringResource(R.string.aether_reconnect_label),
                onValueChange = onSetReconnectSecs
            )
        }
        if (settings.protocol == AetherProtocol.MASQUE ||
            settings.protocol == AetherProtocol.MIM
        ) {
            AetherNumberField(
                value = settings.startupSecs,
                label = stringResource(R.string.aether_startup_label),
                onValueChange = onSetStartupSecs
            )
        }
        Text(
            text = stringResource(R.string.aether_timers_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // --- Log level ---
        Text(
            text = stringResource(R.string.aether_log_level_label),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AetherLogLevel.entries.forEach { level ->
                UnbarFilterChip(
                    selected = settings.logLevel == level,
                    onClick = { onSetLogLevel(level) },
                    label = { Text(stringResource(aetherLogLevelLabelRes(level))) }
                )
            }
        }

        // --- Back to the bundled defaults ---
        OutlinedButton(onClick = onResetDefaults) {
            Text(stringResource(R.string.aether_reset_defaults))
        }
    }
}

// A text field in the Aether card. It saves 5s after the user stops
// typing — the same rule as the other text fields in this screen (no
// Save button). The stored value is adopted back into the field when
// it changes elsewhere (a reset to the defaults), but never while the
// user is typing in it.
@Composable
private fun AetherTextField(
    value: String,
    label: String,
    hint: String,
    normalize: (String) -> String = { it },
    onValueChange: (String) -> Unit
) {
    var text by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(value) {
        if (!focused && value != text) text = value
    }
    LaunchedEffect(text, value) {
        delay(5000)
        // The normalized text is what is stored, so it is what is
        // compared — otherwise a value the repository rewrites (a
        // trimmed peer, a "16-8" range) would be "saved" again every
        // five seconds, forever.
        val normalized = normalize(text)
        if (normalized != value) onValueChange(normalized)
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(label) },
        supportingText = { Text(hint) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
    )
}

// A number field in the Aether card (a timer, in seconds). 0 means
// "Aether's own default", so 0 is a real value and not "empty".
@Composable
private fun AetherNumberField(
    value: Int,
    label: String,
    onValueChange: (Int) -> Unit
) {
    var text by remember { mutableStateOf(value.toString()) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(value) {
        if (!focused && value.toString() != text) text = value.toString()
    }
    LaunchedEffect(text, value) {
        delay(5000)
        val number = text.trim().toIntOrNull()
        if (number != null && number >= 0 && number != value) onValueChange(number)
    }

    OutlinedTextField(
        value = text,
        onValueChange = { text = it.filter { ch -> ch.isDigit() } },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
    )
}

// The labels of the Aether profile. They live next to the card so
// the mapping from a stored value to the Aether wire value is in one
// place.
private fun aetherProtocolLabelRes(protocol: AetherProtocol): Int = when (protocol) {
    AetherProtocol.MASQUE -> R.string.aether_protocol_masque
    AetherProtocol.WIREGUARD -> R.string.aether_protocol_wireguard
    AetherProtocol.GOOL -> R.string.aether_protocol_gool
    AetherProtocol.MIM -> R.string.aether_protocol_mim
}

private fun aetherTransportValueRes(transport: AetherTransport): Int = when (transport) {
    AetherTransport.H3 -> R.string.aether_transport_h3
    AetherTransport.H2 -> R.string.aether_transport_h2
}

// The transport only exists for the MASQUE family; the summary line
// shows a dash for the other protocols.
private fun aetherTransportLabelRes(
    protocol: AetherProtocol,
    transport: AetherTransport
): Int = if (protocol == AetherProtocol.MASQUE || protocol == AetherProtocol.MIM) {
    aetherTransportValueRes(transport)
} else {
    R.string.aether_transport_not_applicable
}

private fun aetherScanLabelRes(mode: AetherScanMode): Int = when (mode) {
    AetherScanMode.TURBO -> R.string.aether_scan_turbo
    AetherScanMode.BALANCED -> R.string.aether_scan_balanced
    AetherScanMode.THOROUGH -> R.string.aether_scan_thorough
    AetherScanMode.VERIFIED -> R.string.aether_scan_verified
    AetherScanMode.IRONCLAD -> R.string.aether_scan_ironclad
}

private fun aetherNoiseLabelRes(noise: AetherNoise): Int = when (noise) {
    AetherNoise.OFF -> R.string.aether_noise_off
    AetherNoise.LIGHT -> R.string.aether_noise_light
    AetherNoise.BALANCED -> R.string.aether_noise_balanced
    AetherNoise.AGGRESSIVE -> R.string.aether_noise_aggressive
}

private fun aetherIpLabelRes(version: AetherIpVersion): Int = when (version) {
    AetherIpVersion.V4 -> R.string.aether_ip_v4
    AetherIpVersion.V6 -> R.string.aether_ip_v6
    AetherIpVersion.DUAL -> R.string.aether_ip_dual
}

private fun aetherLogLevelLabelRes(level: AetherLogLevel): Int = when (level) {
    AetherLogLevel.ERROR -> R.string.aether_log_level_error
    AetherLogLevel.WARN -> R.string.aether_log_level_warn
    AetherLogLevel.INFO -> R.string.aether_log_level_info
    AetherLogLevel.DEBUG -> R.string.aether_log_level_debug
    AetherLogLevel.TRACE -> R.string.aether_log_level_trace
}

@Composable
private fun ResolversSection(
    discoveryMode: DiscoveryMode,
    customResolversJoined: String,
    importedResolvers: List<String>,
    importFileName: String,
    importedAtMs: Long,
    resolverScanStatusFlow: StateFlow<ResolverScanStatus>,
    onSetResolverConfig: (Boolean, DiscoveryMode, List<String>, String) -> Unit,
    onImportResolverList: (List<String>, String) -> Unit,
    onClearImportedResolvers: () -> Unit,
    onTestResolvers: () -> Unit,
    onStopScan: () -> Unit,
    onPauseScan: () -> Unit,
    onResumeScan: () -> Unit,
    scanUdpTcp: Boolean = false,
    onSetScanUdpTcp: (Boolean) -> Unit = {},
    // True when the Aether backend is selected: it carries the DNS
    // inside the WARP tunnel, so the resolver scan is not used.
    aetherBackend: Boolean = false
) {
    // Custom resolvers field: the text the user types. Normalized
    // (comma-separated, :53 added, stray symbols stripped) and saved
    // automatically 3s after the user stops typing — there is no Save
    // button in the Resolvers section. The 3s window (not 700ms) gives
    // room to type a whole resolver; and while the field is focused the
    // text is NEVER rewritten — the old code re-set the text on every
    // debounce, which moved the caret and made typing impossible.
    // Normalization is applied to the saved value immediately, and to
    // the visible text only once focus is lost.
    var customText by remember { mutableStateOf(customResolversJoined) }
    var customFocused by remember { mutableStateOf(false) }

    // Keep the field in sync if the saved list changes elsewhere
    // (e.g. a config import), without clobbering an in-progress edit.
    LaunchedEffect(customResolversJoined) {
        val saved = customResolversJoined
        if (!customFocused && normalizeResolvers(customText).joinToString(",") != saved) {
            customText = saved
        }
    }

    // Debounced auto-normalize + auto-save for the Custom field.
    // 3s after the last keystroke (typing resets the clock); the
    // field is never rewritten while the user is actively typing.
    // Discovery is always on and the country is always IR now, so
    // those two arguments are fixed (1.0.16).
    LaunchedEffect(customText) {
        delay(3000)
        val normalized = normalizeResolvers(customText)
        val joined = normalized.joinToString(",")
        if (!customFocused && joined != customText) customText = joined
        if (joined != customResolversJoined) {
            onSetResolverConfig(
                true,
                discoveryMode,
                normalized,
                "IR"
            )
        }
    }

    // When the field loses focus, show the normalized form of what was
    // typed (adds :53, strips symbols) without waiting for the debounce.
    // This only formats the typed text — it never reverts to the saved
    // value, so it cannot clobber an edit whose save is still pending.
    LaunchedEffect(customFocused) {
        if (!customFocused) {
            val joined = normalizeResolvers(customText).joinToString(",")
            if (joined != customText) customText = joined
        }
    }

    SettingsCard(title = stringResource(R.string.section_resolvers)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UnbarFilterChip(
                selected = discoveryMode == DiscoveryMode.BUILTIN,
                onClick = {
                    onSetResolverConfig(
                        true,
                        DiscoveryMode.BUILTIN,
                        normalizeResolvers(customText),
                        "IR"
                    )
                },
                label = { Text(stringResource(R.string.discovery_builtin)) }
            )
            UnbarFilterChip(
                selected = discoveryMode == DiscoveryMode.CUSTOM,
                onClick = {
                    onSetResolverConfig(
                        true,
                        DiscoveryMode.CUSTOM,
                        normalizeResolvers(customText),
                        "IR"
                    )
                },
                label = { Text(stringResource(R.string.discovery_custom)) }
            )
            // (1.0.2): Import — a resolver list loaded from a .txt
            // file, kept separately from the Custom field.
            UnbarFilterChip(
                selected = discoveryMode == DiscoveryMode.IMPORT,
                onClick = {
                    onSetResolverConfig(
                        true,
                        DiscoveryMode.IMPORT,
                        normalizeResolvers(customText),
                        "IR"
                    )
                },
                label = { Text(stringResource(R.string.discovery_import)) }
            )
        }

        if (discoveryMode == DiscoveryMode.CUSTOM) {
            OutlinedTextField(
                value = customText,
                onValueChange = { customText = it },
                label = { Text(stringResource(R.string.custom_resolvers_label)) },
                supportingText = {
                    // (1.0.33): the count is the EXPANDED number of
                    // addresses the scan will probe — a /24 shows
                    // 256, not 1 — so a range never reads as a
                    // single IP.
                    val count = expandedResolverCount(customText)
                    Text(stringResource(R.string.custom_resolvers_count, count))
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { customFocused = it.isFocused }
            )
            // (B5, 1.0.15): warn about dropped entries (IPv6 /
            // hostnames) instead of silently ignoring them.
            val dropped = droppedResolverTokens(customText)
            if (dropped.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.custom_resolvers_ignored,
                        dropped.joinToString(", ")
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            // (1.0.33): warn about ranges too large to scan
            // (>4096 addresses, prefix < /20) — the core skips
            // them, so say so instead of letting the scan run
            // on nothing.
            val oversize = oversizeResolverRanges(customText)
            if (oversize.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.custom_resolvers_range_too_large,
                        oversize.joinToString(", ")
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                text = stringResource(R.string.custom_resolvers_format_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // CIDR ranges are supported too — the field accepts
            // them (1.0.32) and the core expands them when
            // scanning/connecting.
            Text(
                text = stringResource(R.string.custom_resolvers_cidr_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (discoveryMode == DiscoveryMode.IMPORT) {
            ResolverImportBlock(
                importedResolvers = importedResolvers,
                importFileName = importFileName,
                importedAtMs = importedAtMs,
                onImport = onImportResolverList,
                onClear = onClearImportedResolvers
            )
        } else {
            Text(
                text = stringResource(R.string.discovery_builtin_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        ResolversHealthSection(
            discoveryMode = discoveryMode,
            resolverScanStatusFlow = resolverScanStatusFlow,
            onTestResolvers = onTestResolvers,
            onStopScan = onStopScan,
            onPauseScan = onPauseScan,
            onResumeScan = onResumeScan,
            scanUdpTcp = scanUdpTcp,
            onSetScanUdpTcp = onSetScanUdpTcp,
            aetherBackend = aetherBackend,
            // (1.0.3): the list the core will expand (Custom /
            // Import only), for the CheckResolverList summary.
            resolverListCsv = when (discoveryMode) {
                DiscoveryMode.CUSTOM -> customResolversJoined
                DiscoveryMode.IMPORT -> importedResolvers.joinToString(",")
                DiscoveryMode.BUILTIN -> ""
            }
        )

        // (Hygiene, 1.0.15): resolver changes apply on reconnect.
        Text(
            text = stringResource(R.string.applies_on_reconnect),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ProxySection(
    socksPort: Int,
    socksUsername: String,
    initialSocksPassword: String,
    onSetSocksConfig: (Int, String, String?) -> Unit
) {
    var socksPortText by remember(socksPort) { mutableStateOf(socksPort.toString()) }
    var socksUserText by remember(socksUsername) { mutableStateOf(socksUsername) }
    var socksPassText by remember(initialSocksPassword) { mutableStateOf(initialSocksPassword) }
    var socksFocused by remember { mutableStateOf(false) }

    // Local SOCKS5 proxy: NO Save button — each field saves
    // automatically 5s after the user stops typing, exactly like the
    // Resolvers section. The save itself never touches the text
    // field, so it cannot move the caret; only the port
    // normalization (on focus loss) rewrites the visible text, and
    // only while the field is not focused.
    LaunchedEffect(socksPortText, socksUserText, socksPassText) {
        delay(5000)
        val port = socksPortText.toIntOrNull()?.coerceIn(1024, 65535) ?: 1080
        if (port != socksPort ||
            socksUserText != socksUsername ||
            socksPassText != initialSocksPassword
        ) {
            onSetSocksConfig(port, socksUserText, socksPassText)
        }
    }
    // Normalize the port when the field loses focus ("80" -> "1080").
    LaunchedEffect(socksFocused) {
        if (!socksFocused) {
            val port = socksPortText.toIntOrNull()?.coerceIn(1024, 65535) ?: 1080
            if (port.toString() != socksPortText) socksPortText = port.toString()
        }
    }

    SettingsCard(title = stringResource(R.string.section_proxy)) {
        OutlinedTextField(
            value = socksPortText,
            onValueChange = { socksPortText = it.filter(Char::isDigit) },
            label = { Text("Port (default 1080)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { socksFocused = it.isFocused }
        )
        OutlinedTextField(
            value = socksUserText,
            onValueChange = { socksUserText = it },
            label = { Text("Username (optional)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { socksFocused = it.isFocused }
        )
        OutlinedTextField(
            value = socksPassText,
            onValueChange = { socksPassText = it },
            label = { Text("Password (optional, stored in Android Keystore)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { socksFocused = it.isFocused }
        )
    }
}

@Composable
private fun BandwidthSection(
    uploadLimitBps: Long,
    downloadLimitBps: Long,
    onSetBandwidthLimit: (Long, Long) -> Unit
) {
    // Bandwidth limits are entered in KB/s (1.0.38, matching iOS),
    // while the stored/applied value stays bytes/sec (x1024, same
    // factor iOS uses). A stored byte value that is not a multiple
    // of 1024 displays rounded down and re-saves as an exact
    // multiple — self-correcting.
    var upLimitText by remember(uploadLimitBps) { mutableStateOf((uploadLimitBps / 1024L).toString()) }
    var downLimitText by remember(downloadLimitBps) { mutableStateOf((downloadLimitBps / 1024L).toString()) }

    // Bandwidth limits: NO Save button — each saves automatically
    // 5s after the user stops typing, exactly like the other fields.
    LaunchedEffect(upLimitText, downLimitText) {
        delay(5000)
        val up = (upLimitText.toLongOrNull() ?: 0L) * 1024L
        val down = (downLimitText.toLongOrNull() ?: 0L) * 1024L
        if (up != uploadLimitBps || down != downloadLimitBps) {
            onSetBandwidthLimit(up, down)
        }
    }

    SettingsCard(title = stringResource(R.string.section_bandwidth)) {
        OutlinedTextField(
            value = upLimitText,
            onValueChange = { upLimitText = it.filter(Char::isDigit) },
            label = { Text(stringResource(R.string.bandwidth_upload_kbps)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = downLimitText,
            onValueChange = { downLimitText = it.filter(Char::isDigit) },
            label = { Text(stringResource(R.string.bandwidth_download_kbps)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun RoutingSection(
    iranGeoBypass: Boolean,
    customBypassListJoined: String,
    connectionMode: ConnectionMode,
    perAppPackagesCount: Int,
    onSetIranGeoBypass: (Boolean) -> Unit,
    onSetCustomBypassList: (List<String>) -> Unit,
    onOpenPerAppRouting: () -> Unit
) {
    var customBypassText by remember(customBypassListJoined) {
        mutableStateOf(customBypassListJoined)
    }
    var customBypassFocused by remember { mutableStateOf(false) }

    // Custom bypass list: NO Save button — saves automatically 5s
    // after the user stops typing, exactly like the other fields.
    LaunchedEffect(customBypassText) {
        delay(5000)
        val parsed = parseLines(customBypassText)
        if (parsed.joinToString("\n") != customBypassListJoined) {
            onSetCustomBypassList(parsed)
        }
    }
    // Clean up the visible list when the field loses focus (drop empty
    // lines, trim, de-duplicate) — same as the Custom resolvers field.
    LaunchedEffect(customBypassFocused) {
        if (!customBypassFocused) {
            val joined = parseLines(customBypassText).joinToString("\n")
            if (joined != customBypassText) customBypassText = joined
        }
    }

    SettingsCard(title = stringResource(R.string.section_routing)) {
        SwitchRow(
            label = stringResource(R.string.iran_geo_bypass),
            checked = iranGeoBypass,
            onCheckedChange = onSetIranGeoBypass
        )

        OutlinedTextField(
            value = customBypassText,
            onValueChange = { customBypassText = it },
            label = { Text("${stringResource(R.string.custom_bypass_list)} (one domain/IP per line)") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { customBypassFocused = it.isFocused }
        )

        // VPN-mode-only controls: Per-app routing. (Kill Switch
        // and Always-on VPN were removed in 1.0.15 — they are
        // not effective for a DNS-tunnel app. Always-on is
        // delegated to Android's own system setting.)
        if (connectionMode == ConnectionMode.VPN) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            NavigationRow(
                label = "${stringResource(R.string.per_app_routing)} ($perAppPackagesCount)",
                onClick = onOpenPerAppRouting
            )
        }
    }
}

@Composable
private fun AppearanceSection(
    language: AppLanguage,
    themeMode: AppThemeMode,
    onSetLanguage: (AppLanguage) -> Unit,
    onSetThemeMode: (AppThemeMode) -> Unit
) {
    SettingsCard(title = stringResource(R.string.section_appearance)) {
        Text("Language / زبان", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UnbarFilterChip(
                selected = language == AppLanguage.SYSTEM,
                onClick = { onSetLanguage(AppLanguage.SYSTEM) },
                label = { Text("System") }
            )
            UnbarFilterChip(
                selected = language == AppLanguage.ENGLISH,
                onClick = { onSetLanguage(AppLanguage.ENGLISH) },
                label = { Text("English") }
            )
            UnbarFilterChip(
                selected = language == AppLanguage.PERSIAN,
                onClick = { onSetLanguage(AppLanguage.PERSIAN) },
                label = { Text("فارسی") }
            )
        }

        Text("Theme", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UnbarFilterChip(
                selected = themeMode == AppThemeMode.SYSTEM,
                onClick = { onSetThemeMode(AppThemeMode.SYSTEM) },
                label = { Text("System") }
            )
            UnbarFilterChip(
                selected = themeMode == AppThemeMode.LIGHT,
                onClick = { onSetThemeMode(AppThemeMode.LIGHT) },
                label = { Text("Light") }
            )
            UnbarFilterChip(
                selected = themeMode == AppThemeMode.DARK,
                onClick = { onSetThemeMode(AppThemeMode.DARK) },
                label = { Text("Dark") }
            )
        }
    }
}

@Composable
private fun ResolversHealthSection(
    discoveryMode: DiscoveryMode,
    resolverScanStatusFlow: StateFlow<ResolverScanStatus>,
    onTestResolvers: () -> Unit,
    onStopScan: () -> Unit,
    onPauseScan: () -> Unit,
    onResumeScan: () -> Unit,
    scanUdpTcp: Boolean = false,
    onSetScanUdpTcp: (Boolean) -> Unit = {},
    resolverListCsv: String = "",
    // True when the Aether backend is selected: the Scan button is
    // disabled and the card says why.
    aetherBackend: Boolean = false
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val healthStore = remember(context.applicationContext) {
        ResolverHealthStore(context.applicationContext)
    }
    val scanStatus by resolverScanStatusFlow.collectAsStateWithLifecycle()
    val remembered by healthStore.entriesFlow.collectAsState(initial = emptyList())
    val sortedRemembered = remember(remembered) { remembered.sortedBy { it.rttMs } }

    var isTesting by remember { mutableStateOf(false) }
    LaunchedEffect(scanStatus.scanRunning) {
        if (!scanStatus.scanRunning) isTesting = false
    }

    val testing = isTesting || scanStatus.scanRunning
    // A scan has completed (in this process) once any scan
    // counter is non-zero and no scan is running. The stepper
    // appears when a scan starts and stays visible after it
    // completes, showing all 3 stages done.
    val scanCompleted = !testing && (
        scanStatus.testedResolvers > 0 ||
            scanStatus.respondingResolvers > 0 ||
            scanStatus.verifiedCount > 0 ||
            scanStatus.scanVerifiedCount > 0
        )
    val showStepper = testing || scanCompleted

    // (1.0.3): scan transport, above the Scan button. UDP (default)
    // is the classic scan; UDP + TCP also keeps resolvers that answer
    // only over TCP/53 (each resolver is probed over both in
    // parallel, so the scan takes longer). Saved at once; locked
    // while a scan runs (the running scan keeps its mode).
    Text(
        text = stringResource(R.string.scan_over_label),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        UnbarFilterChip(
            selected = !scanUdpTcp,
            onClick = { if (!testing) onSetScanUdpTcp(false) },
            label = { Text(stringResource(R.string.scan_over_udp)) }
        )
        UnbarFilterChip(
            selected = scanUdpTcp,
            onClick = { if (!testing) onSetScanUdpTcp(true) },
            label = { Text(stringResource(R.string.scan_over_udp_tcp)) }
        )
    }
    Text(
        text = stringResource(R.string.scan_over_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    // (1.0.32): Stop / Pause / Resume sit next to Test while a scan
    // runs. Test is disabled while testing; Stop cancels the scan
    // (partial results kept); Pause holds it and Resume continues
    // it — the button flips between Pause and Resume from the
    // scanPaused flag, so only one of the two is ever shown.
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(
            onClick = {
                isTesting = true
                onTestResolvers()
            },
            // The Aether backend carries the DNS inside the WARP
            // tunnel — there is no resolver list to scan.
            enabled = !testing && !aetherBackend
        ) {
            Text(stringResource(R.string.test_resolvers))
        }
        if (testing) {
            OutlinedButton(
                onClick = onStopScan
            ) {
                Text(stringResource(R.string.stop_scan))
            }
            if (scanStatus.scanPaused) {
                OutlinedButton(
                    onClick = onResumeScan
                ) {
                    Text(stringResource(R.string.resume_scan))
                }
            } else {
                OutlinedButton(
                    onClick = onPauseScan
                ) {
                    Text(stringResource(R.string.pause_scan))
                }
            }
        }
    }

    // The Aether backend carries the DNS inside the WARP tunnel, so
    // Unbar's resolver scan has nothing to scan. Say that instead of
    // leaving a dead button behind.
    if (aetherBackend) {
        Text(
            text = stringResource(R.string.aether_dns_not_used),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    // B1 scan stepper (replaces the old spinner + "testing"
    // text and the responding/verified count rows — the stepper
    // IS the counts display now).
    if (showStepper) {
        ResolverScanStepper(
            testing = testing,
            scanCompleted = scanCompleted,
            testedResolvers = scanStatus.testedResolvers,
            totalResolvers = scanStatus.totalResolvers,
            respondingResolvers = scanStatus.respondingResolvers,
            // (1.0.33): stage 2 shows the SCAN's own vetted
            // count — what the scan itself verified — not the
            // live client's paths (which are 0 when
            // disconnected and never reflect the scan).
            verifiedCount = scanStatus.scanVerifiedCount,
            savedCount = sortedRemembered.size
        )
    }

    // (1.0.3): pre-scan check of the Custom / Import list with the
    // core's own expansion (Core.CheckResolverList, no tunnel needed):
    // how many resolvers will be used and what is left out (ranges
    // wider than /20 skipped, 5000 cap). Runs off the main thread and
    // re-runs when the list changes. Null (older .aar, empty list or
    // Built-in) shows nothing. The core's warning lines are English
    // and name the exact ranges, so they are shown LTR as details
    // under the localized summary.
    val listCheck by produceState<CoreTunnelBridge.ResolverListCheck?>(null, resolverListCsv, discoveryMode) {
        value = if (discoveryMode == DiscoveryMode.BUILTIN || resolverListCsv.isBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) { CoreTunnelBridge.checkResolverList(resolverListCsv) }
        }
    }
    listCheck?.let { check ->
        Text(
            text = stringResource(R.string.resolver_list_check_count, check.count),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (check.dropped > 0) {
            Text(
                text = stringResource(R.string.resolver_list_check_dropped, check.dropped),
                style = MaterialTheme.typography.bodySmall,
                color = UnbarOrange
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column {
                    check.warnings.take(5).forEach { w ->
                        Text(
                            text = w,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // (1.0.3): the core reports resolver-list entries it could not
    // use — CIDR ranges larger than /20 are skipped and the expanded
    // list is capped at 5000 (Stats() "resolverListDropped"). Shown
    // in Custom / Import mode only (Built-in never trips it), and
    // only when the pre-scan check above is unavailable (it already
    // says the same thing).
    if (discoveryMode != DiscoveryMode.BUILTIN && scanStatus.resolverListDropped > 0 && listCheck == null) {
        Text(
            text = stringResource(R.string.resolver_list_trimmed_warning, scanStatus.resolverListDropped),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }

if (discoveryMode == DiscoveryMode.BUILTIN && sortedRemembered.isNotEmpty()) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.remembered_resolvers_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        OutlinedButton(
            onClick = {
                clipboard.setText(
                    AnnotatedString(sortedRemembered.joinToString(", ") { it.addr })
                )
            }
        ) {
            Text(stringResource(R.string.copy_all_resolvers, sortedRemembered.size))
        }
    }
    val verifiedN = if (scanStatus.verifiedCount > 0) scanStatus.verifiedCount else sortedRemembered.size
    Text(
        text = stringResource(R.string.resolvers_spread_note, verifiedN),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Card(
        shape = RoundedCornerShape(InnerPanelRadius),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        // (1.0.53): shows the 16 fastest remembered resolvers —
        // the pool can hold ~600 entries, so the full list is never
        // composed eagerly here; the rest is counted below and the
        // whole pool is still copied by "Copy all".
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            sortedRemembered.take(16).forEach { entry ->
                RememberedResolverRow(addr = entry.addr, rttMs = entry.rttMs, transport = entry.transport)
            }
        }
    }
    if (sortedRemembered.size > 16) {
        Text(
            text = stringResource(R.string.remembered_resolvers_more, sortedRemembered.size - 16),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

}

// B1 scan stepper, minimal style (approved 2026-11-20): the 3 real
// scan stages as a delicate vertical timeline — a 1dp line, tiny
// markers (9dp hollow blue dot pending, 13dp orange check done,
// 12dp orange spinner active), no card behind the timeline, compact
// text and airy spacing. Stage 1 is the long live part (tested /
// total + responding); stage 2 vets next (up to 30s) with a LIVE
// verified count, then stage 3 lands when the scan completes. A
// completed stage gets an ORANGE checkmark — blue (#0B4F9E) and
// orange (#FF7A1A) only, no other success colour anywhere in this
// UI. (1.0.36): stages follow real progress — stage 1 goes DONE
// as soon as tested reaches total, stage 2 is ACTIVE during
// vetting with its live count.
private enum class ScanStageState { PENDING, ACTIVE, DONE }

@Composable
private fun ResolverScanStepper(
    testing: Boolean,
    scanCompleted: Boolean,
    testedResolvers: Int,
    totalResolvers: Int,
    respondingResolvers: Int,
    verifiedCount: Int,
    savedCount: Int
) {
    // (1.0.36): per-stage states follow REAL progress, not just
    // "scan running / scan done" — the 1.0.35 field report was
    // that the scan looked stuck on stage 1 (spinner) and then
    // suddenly jumped to all-done with the verified count.
    // Stage 1 is DONE as soon as tested reaches total (stage 1
    // finished), even while the scan still runs (stage 2
    // vetting). Stage 2 is ACTIVE while stage 1 is done and the
    // scan still runs — its count is live now (the Go core
    // publishes scanVerified on every vet poll). Stages 2 and 3
    // are DONE once the scan completes. All PENDING before any
    // scan.
    val stage1Done = scanCompleted ||
        (totalResolvers > 0 && testedResolvers >= totalResolvers)
    val stage1State = when {
        stage1Done -> ScanStageState.DONE
        testing -> ScanStageState.ACTIVE
        else -> ScanStageState.PENDING
    }
    val stage2State = when {
        scanCompleted -> ScanStageState.DONE
        stage1Done && testing -> ScanStageState.ACTIVE
        else -> ScanStageState.PENDING
    }
    val stage3State = if (scanCompleted) ScanStageState.DONE else ScanStageState.PENDING
    Column(modifier = Modifier.fillMaxWidth()) {
        ScanStageRow(
            state = stage1State,
            name = stringResource(R.string.scan_stage_screening),
            stats = listOf(
                stringResource(R.string.scan_tested, testedResolvers, totalResolvers),
                stringResource(R.string.resolvers_responding, respondingResolvers)
            ),
            isLast = false
        )
        ScanStageRow(
            state = stage2State,
            name = stringResource(R.string.scan_stage_handshake),
            stats = listOf(
                stringResource(R.string.resolvers_verified, verifiedCount)
            ),
            isLast = false
        )
        ScanStageRow(
            state = stage3State,
            name = stringResource(R.string.scan_stage_ranking),
            // The saved count is only meaningful once the scan
            // has landed; before that the remembered list is
            // still the previous scan's.
            stats = if (scanCompleted) {
                listOf(stringResource(R.string.scan_saved, savedCount))
            } else {
                emptyList()
            },
            isLast = true
        )
    }
}

@Composable
private fun ScanStageRow(
    state: ScanStageState,
    name: String,
    stats: List<String>,
    isLast: Boolean
) {
    // Minimal timeline: a 1dp line and tiny markers centred in a
    // 13dp column (the largest marker, the check, is 13dp). No
    // card behind the stepper — it floats on the section surface.
    Row(modifier = Modifier.fillMaxWidth()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(13.dp)
        ) {
            Box(
                modifier = Modifier.size(13.dp),
                contentAlignment = Alignment.Center
            ) {
                when (state) {
                    ScanStageState.DONE -> Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = UnbarOrange,
                        modifier = Modifier.size(13.dp)
                    )
                    ScanStageState.ACTIVE -> CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.5.dp,
                        color = UnbarOrange
                    )
                    ScanStageState.PENDING -> Box(
                        modifier = Modifier
                            .size(9.dp)
                            .border(1.dp, UnbarBlue.copy(alpha = 0.5f), CircleShape)
                    )
                }
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(24.dp)
                        .background(UnbarBlue.copy(alpha = 0.25f))
                )
            }
        }
        Column(
            modifier = Modifier.padding(start = 10.dp, bottom = 16.dp)
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (state == ScanStageState.PENDING) FontWeight.Normal else FontWeight.Medium,
                color = if (state == ScanStageState.PENDING) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            stats.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SystemDiagnosticsSection(
    context: Context,
    showSpeedsInNotification: Boolean,
    diagnosticLogsEnabled: Boolean,
    notificationsAllowedFlow: StateFlow<Boolean>,
    isIgnoringBatteryFlow: StateFlow<Boolean>,
    onRefreshSystemStatuses: () -> Unit,
    onSetShowSpeedsInNotification: (Boolean) -> Unit,
    onSetDiagnosticLogsEnabled: (Boolean) -> Unit,
    onOpenLogs: () -> Unit,
    onOpenHistory: () -> Unit,
    pathStatsProvider: () -> List<CoreTunnelBridge.SoarPathStat>
) {
    val notificationsAllowed by notificationsAllowedFlow.collectAsStateWithLifecycle()
    val isIgnoringBattery by isIgnoringBatteryFlow.collectAsStateWithLifecycle()
    var pendingStatusRefresh by remember { mutableStateOf(false) }

    // Check-for-update state: whether a check is running, the release
    // an available update offers (shown in the dialog), a release whose
    // download waits for the install permission, and the DownloadManager
    // id + APK name of a download in progress.
    var updateChecking by remember { mutableStateOf(false) }
    var updateDialog by remember { mutableStateOf<ReleaseInfo?>(null) }
    var pendingUpdateDownload by remember { mutableStateOf<ReleaseInfo?>(null) }
    var pendingDownloadId by remember { mutableStateOf(-1L) }
    var pendingApkName by remember { mutableStateOf<String?>(null) }
    val updateScope = rememberCoroutineScope()

    fun showUpdateToast(resId: Int, long: Boolean = false) {
        Toast.makeText(
            context,
            context.getString(resId),
            if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        ).show()
    }

    // One check per tap, no retries: the result is a toast, or the
    // update dialog when a newer release exists.
    fun startUpdateCheck() {
        if (updateChecking) return
        updateChecking = true
        updateScope.launch {
            val result = AppUpdateChecker.checkForUpdate(BuildConfig.VERSION_NAME)
            updateChecking = false
            when (result) {
                is UpdateCheckResult.UpToDate -> showUpdateToast(R.string.update_latest)
                is UpdateCheckResult.Failed -> showUpdateToast(
                    when (result.kind) {
                        UpdateFailureKind.NO_APK -> R.string.update_no_apk
                        else -> R.string.update_check_failed
                    },
                    long = true
                )
                is UpdateCheckResult.Available -> updateDialog = result.release
            }
        }
    }

    // Download (or install, when the APK is already on disk). The
    // install permission comes first: without it the installer cannot
    // open, so the release is remembered and the download starts when
    // the user comes back from system settings (see the ON_RESUME
    // observer below).
    fun startUpdateDownload(release: ReleaseInfo) {
        if (!AppUpdateChecker.canInstallUnknownApps(context)) {
            pendingUpdateDownload = release
            showUpdateToast(R.string.update_allow_install, long = true)
            AppUpdateChecker.openInstallUnknownAppsSettings(context)
            return
        }
        if (AppUpdateChecker.installDownloadedApk(context, release.apkName)) return
        val id = AppUpdateChecker.enqueueDownload(context, release)
        if (id == -1L) {
            showUpdateToast(R.string.update_download_failed, long = true)
            return
        }
        pendingDownloadId = id
        pendingApkName = release.apkName
        showUpdateToast(R.string.update_downloading)
    }

val lifecycleOwner = LocalLifecycleOwner.current
DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
            if (pendingStatusRefresh) {
                pendingStatusRefresh = false
                onRefreshSystemStatuses()
            }
            val pending = pendingUpdateDownload
            if (pending != null && AppUpdateChecker.canInstallUnknownApps(context)) {
                pendingUpdateDownload = null
                startUpdateDownload(pending)
            }
        }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
}

    // When a download started here finishes, open the installer for
    // it — or say so when the download itself failed. (If the user
    // left Settings meanwhile, the section is gone and so is this
    // receiver; the finished APK stays on disk and the next Download
    // tap installs it instead of downloading again.)
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (id == -1L || id != pendingDownloadId) return
                pendingDownloadId = -1L
                val apkName = pendingApkName
                pendingApkName = null
                if (apkName != null && AppUpdateChecker.isDownloadSuccessful(c, id)) {
                    AppUpdateChecker.installDownloadedApk(c, apkName)
                } else {
                    Toast.makeText(
                        c,
                        c.getString(R.string.update_download_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

SettingsCard(title = stringResource(R.string.section_diagnostics)) {
    SwitchRow(
        label = stringResource(R.string.speeds_in_notification),
        checked = showSpeedsInNotification,
        onCheckedChange = onSetShowSpeedsInNotification
    )
    HorizontalDivider()
    NavigationRow(
        label = if (notificationsAllowed) {
            "${stringResource(R.string.notification_permission)} (${stringResource(R.string.status_allowed)})"
        } else {
            "${stringResource(R.string.notification_permission)} (${stringResource(R.string.status_not_allowed)})"
        },
        onClick = {
            pendingStatusRefresh = true
            openNotificationSettings(context)
        }
    )
    HorizontalDivider()
    NavigationRow(
        label = if (isIgnoringBattery) {
            "${stringResource(R.string.battery_optimization)} (${stringResource(R.string.status_exempted)})"
        } else {
            stringResource(R.string.battery_optimization)
        },
        onClick = {
            pendingStatusRefresh = true
            openBatteryOptimizationSettings(context)
        }
    )
    HorizontalDivider()
    SwitchRow(
        label = stringResource(R.string.diagnostic_logs),
        subtitle = stringResource(R.string.diagnostic_logs_note),
        checked = diagnosticLogsEnabled,
        onCheckedChange = onSetDiagnosticLogsEnabled
    )
    HorizontalDivider()
    NavigationRow(
        label = stringResource(R.string.view_logs),
        onClick = onOpenLogs
    )
    HorizontalDivider()
    // (1.0.15, C8): connection history — last ~30 sessions.
    NavigationRow(
        label = stringResource(R.string.history_title),
        onClick = onOpenHistory
    )
    HorizontalDivider()
    // (1.0.3): Path diagnostics — live per-path state of the tunnel.
    PathDiagnosticsPanel(pathStatsProvider = pathStatsProvider)
    // Check for update: one tap checks GitHub Releases for a newer
    // build. While a check runs the row is disabled and shows a
    // spinner instead of the chevron. Hidden in F-Droid builds
    // (-Pfdroid), where F-Droid itself delivers updates.
    if (BuildConfig.UPDATE_CHECK) {
    HorizontalDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !updateChecking) { startUpdateCheck() }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.update_check),
            style = MaterialTheme.typography.bodyMedium
        )
        if (updateChecking) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp
            )
        } else {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null)
        }
    }
    }
}

    // A newer release is available: its version + notes, with
    // Download / Later. The notes scroll when they are long.
    if (updateDialog != null) {
        val release = updateDialog!!
        AnimatedDialog(onDismiss = { updateDialog = null }) { dismiss ->
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(text = stringResource(R.string.update_available_title)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.update_available_body, release.version),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (release.notes.isNotBlank()) {
                            Text(
                                text = release.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            dismiss()
                            startUpdateDownload(release)
                        }
                    ) {
                        Text(stringResource(R.string.update_download))
                    }
                },
                dismissButton = {
                    TextButton(onClick = dismiss) {
                        Text(stringResource(R.string.update_later))
                    }
                }
            )
        }
    }
}

// (1.0.3) Path diagnostics: the Go core's Stats() "pathStats" array
// (soar.PathStat, parsed by CoreTunnelBridge) shown per path — state,
// transport, RTT, loss, window, answer limit and query-name length —
// with a Copy button for bug reports. Collapsed by default; while
// open it re-reads the stats every 3 s (off the main thread). Nested
// radius: the 24dp outer card with 16dp padding holds 8dp inner
// panels. Numbers and IPs are forced LTR so the Persian layout never
// mirrors them.
private fun pathStateRes(p: CoreTunnelBridge.SoarPathStat): Int = when {
    p.suspended -> R.string.path_state_suspended
    !p.verified -> R.string.path_state_unverified
    p.healthy -> R.string.path_state_healthy
    else -> R.string.path_state_degraded
}

private fun pathDiagnosticsReport(paths: List<CoreTunnelBridge.SoarPathStat>): String {
    if (paths.isEmpty()) return "Unbar ${BuildConfig.VERSION_NAME} path diagnostics: no paths"
    val header = "Unbar ${BuildConfig.VERSION_NAME} path diagnostics: ${paths.size} paths, " +
        "${paths.count { it.healthy }} healthy"
    val lines = paths.map { p ->
        val state = when {
            p.suspended -> "suspended"
            !p.verified -> "unverified"
            p.healthy -> "healthy"
            else -> "degraded"
        }
        "${p.resolver} state=$state transport=${p.transport} rtt=${p.rttMs}ms " +
            "loss=${"%.2f".format(java.util.Locale.US, p.loss)} window=${"%.1f".format(java.util.Locale.US, p.window)} " +
            "answer_limit=${p.answerLimit} name_len=${p.nameLen} inflight=${p.inflight}"
    }
    return (listOf(header) + lines).joinToString("\n")
}

@Composable
private fun PathDiagnosticsPanel(
    pathStatsProvider: () -> List<CoreTunnelBridge.SoarPathStat>
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var expanded by remember { mutableStateOf(false) }
    var paths by remember { mutableStateOf<List<CoreTunnelBridge.SoarPathStat>>(emptyList()) }
    LaunchedEffect(expanded) {
        while (expanded) {
            paths = withContext(Dispatchers.IO) {
                runCatching { pathStatsProvider() }.getOrDefault(emptyList())
            }
            delay(3_000L)
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.path_diag_title),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(R.string.path_diag_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (expanded) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (paths.isEmpty()) {
                        stringResource(R.string.path_diag_empty)
                    } else {
                        stringResource(R.string.path_diag_summary, paths.size, paths.count { it.healthy })
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(pathDiagnosticsReport(paths)))
                        Toast.makeText(context, context.getString(R.string.path_diag_copied), Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(
                        Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.copy))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                paths.forEach { p -> PathDiagnosticsRow(p) }
            }
        }
    }
}

@Composable
private fun PathDiagnosticsRow(p: CoreTunnelBridge.SoarPathStat) {
    val stateColor = when {
        p.suspended || !p.verified -> UnbarOrange
        p.healthy -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(InnerPanelRadius),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = p.resolver.ifBlank { "—" },
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = stringResource(pathStateRes(p)),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = stateColor
                )
            }
            val loss = "%.0f%%".format(java.util.Locale.US, p.loss * 100.0)
            val window = "%.1f".format(java.util.Locale.US, p.window)
            PathMetricLine(
                stringResource(R.string.path_diag_transport) to p.transport.ifBlank { "—" },
                stringResource(R.string.path_diag_rtt) to "${p.rttMs} ms",
                stringResource(R.string.path_diag_loss) to loss
            )
            PathMetricLine(
                stringResource(R.string.path_diag_window) to window,
                stringResource(R.string.path_diag_answer_limit) to "${p.answerLimit}",
                stringResource(R.string.path_diag_name_len) to "${p.nameLen}"
            )
        }
    }
}

@Composable
private fun PathMetricLine(vararg items: Pair<String, String>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        items.forEach { (label, value) ->
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    // (1.0.2) nested-radius rule: outer = inner + padding.
    // 24dp card, 16dp padding -> 8dp panels and fields inside.
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(OuterCardRadius),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable private fun SwitchRow(
    label: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        // The OFF state must still read as an interactive switch, not a
        // greyed-out disabled control: a light-blue track and a white
        // thumb with a blue border. The ON state is the brand blue.
        val blue = MaterialTheme.colorScheme.primary
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = blue,
                checkedThumbColor = Color.White,
                checkedBorderColor = blue,
                uncheckedTrackColor = blue.copy(alpha = 0.22f),
                uncheckedThumbColor = Color.White,
                uncheckedBorderColor = blue
            )
        )
    }
}

@Composable
private fun NavigationRow(
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Icon(Icons.Rounded.ChevronRight, contentDescription = null)
    }
}

// (1.0.16, item 4, Model A): one remembered healthy resolver. The IP is monospace with the ":53" dimmed beside it; the copy icon copies the full "IP:53" (same pattern as AboutScreen's CopyableAddressRow). The ping is shown small, after the address.
// The row is numbers + an IP (mathematical, left-to-right): forced LTR so the
// Persian RTL locale neither mirrors the row nor reverses the IP octets.
@Composable private fun RememberedResolverRow(addr: String, rttMs: Int, transport: String = "") {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val ip = addr.substringBeforeLast(':')
    val port = addr.substringAfterLast(':', "")
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = ip,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
                if (port.isNotEmpty()) {
                    Text(
                        text = ":$port",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // (1.0.3): transport tag between ip:port and the ping.
                // Unknown (entries saved before 1.0.3) -> no tag.
                TransportTag(transport)
                Text(
                    text = "  $rttMs ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.copy),
                tint = if (copied) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable {
                        clipboard.setText(AnnotatedString(addr))
                        copied = true
                    }
                    .padding(6.dp)
                    .size(20.dp)
            )
        }
    }
}

// (1.0.3): small transport tag on a remembered resolver row: "UDP"
// on the blue container, "TCP" on the orange container, "UDP·TCP"
// on blue with orange text (blue and orange only in this UI). Pill
// radius 8dp (InnerPanelRadius) with 6/1dp padding; text centred.
@Composable private fun TransportTag(transport: String) {
    val t = transport.lowercase().replace(" ", "")
    val (label, container, content) = when (t) {
        "udp" -> Triple("UDP", UnbarBlue.copy(alpha = 0.16f), MaterialTheme.colorScheme.primary)
        "tcp" -> Triple("TCP", UnbarOrange.copy(alpha = 0.20f), UnbarOrange)
        "udp+tcp", "tcp+udp" -> Triple("UDP·TCP", UnbarBlue.copy(alpha = 0.16f), UnbarOrange)
        else -> return
    }
    Box(
        modifier = Modifier
            .padding(start = 6.dp)
            .background(container, RoundedCornerShape(InnerPanelRadius))
            .padding(horizontal = 6.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = content,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

private fun parseLines(raw: String): List<String> = raw.split('\n', ',').map { it.trim()
}.filter { it.isNotEmpty() }.distinct()

private fun openBatteryOptimizationSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        runCatching { context.startActivity(intent) }.onFailure {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}

private fun openNotificationSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            openAppDetailsSettings(context)
        }
    } else {
        openAppDetailsSettings(context)
    }
}

private fun openAppDetailsSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    context.startActivity(intent)
}
