package com.breakthebarriers.unbar.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.breakthebarriers.unbar.data.security.SocksPasswordStore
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
import com.breakthebarriers.unbar.model.PerAppRoutingMode
import com.breakthebarriers.unbar.model.ResolverMode
import com.breakthebarriers.unbar.model.VpnBackend
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private val Context.unbarDataStore: DataStore<Preferences> by preferencesDataStore(name = "unbar_settings")

class SettingsRepository(
    private val context: Context,
    private val passwordStore: SocksPasswordStore
) {
    companion object {
        private const val LANGUAGE_PREFS_NAME = "unbar_language"
        private const val LANGUAGE_PREFS_KEY = "language"

        /**
         * The bundled default Aether profile — a settings set, not an
         * Aether identity file. `aether.toml` is written by Aether
         * itself and is never touched by Unbar.
         */
        private const val AETHER_DEFAULTS_ASSET = "aether/default-profile.json"

        /**
         * Synchronous best-effort read of the stored app language, for
         * use in Activity.attachBaseContext (which runs before any
         * coroutine scope exists). The locale must be applied before
         * the activity is created: if it is only applied later via
         * AppCompatDelegate.setApplicationLocales, AppCompat recreates
         * the activity on cold start and the screen flashes black
         * while nothing is drawn.
         *
         * The language lives in SharedPreferences (a synchronous,
         * millisecond read, no timeout, no race) — the old DataStore
         * read could time out at 200 ms on a cold start and return
         * SYSTEM even though a language was stored, which is exactly
         * the race that recreated the activity. If SharedPreferences
         * has no value yet (a user who set a language before this
         * change), fall back to one DataStore read and seed
         * SharedPreferences from it, so every later cold start is
         * fast. Never throws — on any failure it falls back to SYSTEM.
         */
        fun readLanguageSync(context: Context): AppLanguage {
            val prefs = context.getSharedPreferences(LANGUAGE_PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getString(LANGUAGE_PREFS_KEY, null)?.let { raw ->
                return runCatching { enumValueOf<AppLanguage>(raw) }
                    .getOrDefault(AppLanguage.SYSTEM)
            }
            val fromDataStore = runCatching {
                runBlocking {
                    withTimeoutOrNull(200) {
                        val data = context.unbarDataStore.data.first()
                        val raw = data[Keys.LANGUAGE]
                        if (raw == null) AppLanguage.SYSTEM
                        else runCatching { enumValueOf<AppLanguage>(raw) }
                            .getOrDefault(AppLanguage.SYSTEM)
                    }
                } ?: AppLanguage.SYSTEM
            }.getOrDefault(AppLanguage.SYSTEM)
            prefs.edit().putString(LANGUAGE_PREFS_KEY, fromDataStore.name).apply()
            return fromDataStore
        }

        /** Mirrors a language change into SharedPreferences (see above). */
        fun mirrorLanguage(context: Context, language: AppLanguage) {
            context.getSharedPreferences(LANGUAGE_PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(LANGUAGE_PREFS_KEY, language.name).commit()
        }
    }

    private object Keys {
        val CONNECTION_MODE = stringPreferencesKey("connection_mode")
        val VPN_BACKEND = stringPreferencesKey("vpn_backend")
        val ACTIVE_SERVER_ID = longPreferencesKey("active_server_id")
        val RESOLVER_MODE = stringPreferencesKey("resolver_mode")
        val RESOLVER_POOL = stringPreferencesKey("resolver_pool")
        val MANUAL_RESOLVER = stringPreferencesKey("manual_resolver")
        val DISCOVERY_ENABLED = booleanPreferencesKey("discovery_enabled")
        val DISCOVERY_MODE = stringPreferencesKey("discovery_mode")
        val CUSTOM_RESOLVERS = stringPreferencesKey("custom_resolvers")
        val DISCOVERY_COUNTRY = stringPreferencesKey("discovery_country")
        val TCP_MODE = booleanPreferencesKey("tcp_mode")
        val SCAN_UDP_TCP = booleanPreferencesKey("scan_udp_tcp")
        val MTU = intPreferencesKey("mtu")
        val MAX_ANSWER = intPreferencesKey("max_answer")
        val SHOW_SPEEDS_IN_NOTIFICATION = booleanPreferencesKey("show_speeds_in_notification")
        val DIAGNOSTIC_LOGS_ENABLED = booleanPreferencesKey("diagnostic_logs_enabled")
        val SOCKS_PORT = intPreferencesKey("socks_port")
        val SOCKS_USERNAME = stringPreferencesKey("socks_username")
        val UPLOAD_LIMIT_BPS = longPreferencesKey("upload_limit_bps")
        val DOWNLOAD_LIMIT_BPS = longPreferencesKey("download_limit_bps")
        val IRAN_GEO_BYPASS = booleanPreferencesKey("iran_geo_bypass")
        val CUSTOM_BYPASS_LIST = stringPreferencesKey("custom_bypass_list")
        val PER_APP_MODE = stringPreferencesKey("per_app_mode")
        val PER_APP_PACKAGES = stringSetPreferencesKey("per_app_packages")
        val LANGUAGE = stringPreferencesKey("language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_UPDATE_SUBSCRIPTIONS = booleanPreferencesKey("auto_update_subscriptions")
        val IMPORTED_RESOLVERS = stringPreferencesKey("imported_resolvers")
        val IMPORT_FILE_NAME = stringPreferencesKey("import_file_name")
        val IMPORTED_AT_MS = longPreferencesKey("imported_at_ms")

        // Aether (Cloudflare WARP) backend settings. The enum values
        // are stored by their Kotlin name (MASQUE, H3, BALANCED, ...),
        // exactly like VPN_BACKEND above; the Aether wire values are
        // produced later, by the argument builder.
        val AETHER_PROTOCOL = stringPreferencesKey("aether_protocol")
        val AETHER_TRANSPORT = stringPreferencesKey("aether_transport")
        val AETHER_SCAN_MODE = stringPreferencesKey("aether_scan_mode")
        val AETHER_NOIZE = stringPreferencesKey("aether_noize")
        val AETHER_IP_VERSION = stringPreferencesKey("aether_ip_version")
        val AETHER_QUICK_RECONNECT = booleanPreferencesKey("aether_quick_reconnect")
        val AETHER_DATA_CHECK = booleanPreferencesKey("aether_data_check")
        val AETHER_FRAGMENT = booleanPreferencesKey("aether_fragment")
        val AETHER_FRAGMENT_SIZE = stringPreferencesKey("aether_fragment_size")
        val AETHER_FRAGMENT_DELAY = stringPreferencesKey("aether_fragment_delay")
        val AETHER_PEER = stringPreferencesKey("aether_peer")
        val AETHER_WG_PEER = stringPreferencesKey("aether_wg_peer")
        val AETHER_GOOL_PEER = stringPreferencesKey("aether_gool_peer")
        val AETHER_MIM_OUTER_PEER = stringPreferencesKey("aether_mim_outer_peer")
        val AETHER_MIM_INNER_PEER = stringPreferencesKey("aether_mim_inner_peer")
        val AETHER_KEEPALIVE_SECS = intPreferencesKey("aether_keepalive_secs")
        val AETHER_VALIDATE_SECS = intPreferencesKey("aether_validate_secs")
        val AETHER_STARTUP_SECS = intPreferencesKey("aether_startup_secs")
        val AETHER_RECONNECT_SECS = intPreferencesKey("aether_reconnect_secs")
        val AETHER_LOG_LEVEL = stringPreferencesKey("aether_log_level")
    }

    val settingsFlow: Flow<AppSettings> = context.unbarDataStore.data.map { prefs ->
        // Migration from the pre-round-3 resolver settings (DISCOVERY /
        // POOL / MANUAL + pool/manual fields): if the new Custom list was
        // never saved, carry the old pool/manual over as Custom so a
        // user's resolvers are not lost by the redesign.
        val legacyPool = parseLineList(prefs[Keys.RESOLVER_POOL])
        val legacyManual = prefs[Keys.MANUAL_RESOLVER]?.trim().orEmpty()
        val legacyMode = parseEnum(prefs[Keys.RESOLVER_MODE], ResolverMode.DISCOVERY)
        val migratedCustom = when {
            prefs[Keys.CUSTOM_RESOLVERS] != null -> parseLineList(prefs[Keys.CUSTOM_RESOLVERS])
            legacyMode == ResolverMode.MANUAL && legacyManual.isNotBlank() -> listOf(legacyManual)
            legacyPool.isNotEmpty() -> legacyPool
            else -> emptyList()
        }
        val migratedMode = when {
            prefs[Keys.DISCOVERY_MODE] != null -> parseEnum(prefs[Keys.DISCOVERY_MODE], DiscoveryMode.BUILTIN)
            legacyMode == ResolverMode.MANUAL -> DiscoveryMode.CUSTOM
            legacyMode == ResolverMode.POOL && legacyPool.isNotEmpty() -> DiscoveryMode.CUSTOM
            else -> DiscoveryMode.BUILTIN
        }
        AppSettings(
            connectionMode = parseEnum(prefs[Keys.CONNECTION_MODE], ConnectionMode.VPN),
            // Missing/unknown values (including every pre-Aether
            // install) read back as the original DNS backend.
            vpnBackend = parseEnum(prefs[Keys.VPN_BACKEND], VpnBackend.UNBAR_DNS),
            aether = readAetherSettings(prefs),
            activeServerId = prefs[Keys.ACTIVE_SERVER_ID]?.takeIf { it > 0L },
            discoveryEnabled = prefs[Keys.DISCOVERY_ENABLED] ?: true,
            discoveryMode = migratedMode,
            customResolvers = migratedCustom,
            importedResolvers = parseLineList(prefs[Keys.IMPORTED_RESOLVERS]),
            importFileName = prefs[Keys.IMPORT_FILE_NAME].orEmpty(),
            importedAtMs = prefs[Keys.IMPORTED_AT_MS] ?: 0L,
            discoveryCountry = prefs[Keys.DISCOVERY_COUNTRY]?.ifBlank { "IR" } ?: "IR",
            tcpMode = prefs[Keys.TCP_MODE] ?: false,
            scanUdpTcp = prefs[Keys.SCAN_UDP_TCP] ?: false,
            // MTU (1.0.34): 0 = Auto (measure the interface MTU at
            // connect and subtract the tunnel overhead); otherwise
            // 1280/1400/1500. Anything else is stored as Auto (0).
            mtu = validMtu(prefs[Keys.MTU] ?: 0),
            maxAnswer = validMaxAnswer(prefs[Keys.MAX_ANSWER] ?: 0),
            showSpeedsInNotification = prefs[Keys.SHOW_SPEEDS_IN_NOTIFICATION] ?: true,
            diagnosticLogsEnabled = prefs[Keys.DIAGNOSTIC_LOGS_ENABLED] ?: true,
            socksPort = (prefs[Keys.SOCKS_PORT] ?: 1080).coerceIn(1024, 65535),
            socksUsername = prefs[Keys.SOCKS_USERNAME] ?: "",
            hasSocksPassword = passwordStore.hasPassword(),
            uploadLimitBps = (prefs[Keys.UPLOAD_LIMIT_BPS] ?: 0L).coerceAtLeast(0L),
            downloadLimitBps = (prefs[Keys.DOWNLOAD_LIMIT_BPS] ?: 0L).coerceAtLeast(0L),
            iranGeoBypass = prefs[Keys.IRAN_GEO_BYPASS] ?: true,
            customBypassList = parseLineList(prefs[Keys.CUSTOM_BYPASS_LIST]),
            perAppMode = parseEnum(prefs[Keys.PER_APP_MODE], PerAppRoutingMode.ALLOW_ALL_EXCEPT),
            perAppPackages = prefs[Keys.PER_APP_PACKAGES] ?: emptySet(),
            language = parseEnum(prefs[Keys.LANGUAGE], AppLanguage.SYSTEM),
            themeMode = parseEnum(prefs[Keys.THEME_MODE], AppThemeMode.SYSTEM)
        )
    }

    val autoUpdateSubscriptionsFlow: Flow<Boolean> = context.unbarDataStore.data.map { prefs ->
        prefs[Keys.AUTO_UPDATE_SUBSCRIPTIONS] ?: false
    }

    /**
     * The Aether backend's settings, read from DataStore. Every
     * missing or unknown value falls back to the Aether default, so
     * an install that predates these settings — or a DataStore that
     * was written by a newer version — never reads back as a broken
     * profile.
     */
    private fun readAetherSettings(prefs: Preferences): AetherSettings = AetherSettings(
        protocol = parseEnum(prefs[Keys.AETHER_PROTOCOL], AetherProtocol.MASQUE),
        transport = parseEnum(prefs[Keys.AETHER_TRANSPORT], AetherTransport.H3),
        scanMode = parseEnum(prefs[Keys.AETHER_SCAN_MODE], AetherScanMode.BALANCED),
        noise = parseEnum(prefs[Keys.AETHER_NOIZE], AetherNoise.BALANCED),
        ipVersion = parseEnum(prefs[Keys.AETHER_IP_VERSION], AetherIpVersion.V4),
        quickReconnect = prefs[Keys.AETHER_QUICK_RECONNECT] ?: true,
        dataCheck = prefs[Keys.AETHER_DATA_CHECK] ?: true,
        fragment = prefs[Keys.AETHER_FRAGMENT] ?: false,
        fragmentSize = prefs[Keys.AETHER_FRAGMENT_SIZE].orEmpty(),
        fragmentDelay = prefs[Keys.AETHER_FRAGMENT_DELAY].orEmpty(),
        peer = prefs[Keys.AETHER_PEER].orEmpty(),
        wgPeer = prefs[Keys.AETHER_WG_PEER].orEmpty(),
        goolPeer = prefs[Keys.AETHER_GOOL_PEER].orEmpty(),
        mimOuterPeer = prefs[Keys.AETHER_MIM_OUTER_PEER].orEmpty(),
        mimInnerPeer = prefs[Keys.AETHER_MIM_INNER_PEER].orEmpty(),
        keepaliveSecs = (prefs[Keys.AETHER_KEEPALIVE_SECS] ?: 0).coerceAtLeast(0),
        validateSecs = (prefs[Keys.AETHER_VALIDATE_SECS] ?: 0).coerceAtLeast(0),
        startupSecs = (prefs[Keys.AETHER_STARTUP_SECS] ?: 0).coerceAtLeast(0),
        reconnectSecs = (prefs[Keys.AETHER_RECONNECT_SECS] ?: 0).coerceAtLeast(0),
        logLevel = parseEnum(prefs[Keys.AETHER_LOG_LEVEL], AetherLogLevel.INFO)
    )

    suspend fun current(): AppSettings = settingsFlow.first()

    suspend fun setConnectionMode(mode: ConnectionMode) {
        context.unbarDataStore.edit { it[Keys.CONNECTION_MODE] = mode.name }
    }

    // Backend selection is stored immediately but, like MTU, only
    // takes effect on the next connect — the running tunnel is never
    // torn down by a settings write.
    suspend fun setVpnBackend(backend: VpnBackend) {
        context.unbarDataStore.edit { it[Keys.VPN_BACKEND] = backend.name }
    }

    // --- Aether backend settings -------------------------------------
    //
    // Each setter writes one key and nothing else, so a tap on one
    // chip never rewrites the rest of the profile. The values are
    // validated here (not in the UI), so a bad value can never reach
    // the Aether core.

    suspend fun setAetherProtocol(protocol: AetherProtocol) {
        context.unbarDataStore.edit { it[Keys.AETHER_PROTOCOL] = protocol.name }
    }

    suspend fun setAetherTransport(transport: AetherTransport) {
        context.unbarDataStore.edit { it[Keys.AETHER_TRANSPORT] = transport.name }
    }

    suspend fun setAetherScanMode(mode: AetherScanMode) {
        context.unbarDataStore.edit { it[Keys.AETHER_SCAN_MODE] = mode.name }
    }

    suspend fun setAetherNoise(noise: AetherNoise) {
        context.unbarDataStore.edit { it[Keys.AETHER_NOIZE] = noise.name }
    }

    suspend fun setAetherIpVersion(version: AetherIpVersion) {
        context.unbarDataStore.edit { it[Keys.AETHER_IP_VERSION] = version.name }
    }

    suspend fun setAetherQuickReconnect(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.AETHER_QUICK_RECONNECT] = enabled }
    }

    suspend fun setAetherDataCheck(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.AETHER_DATA_CHECK] = enabled }
    }

    suspend fun setAetherFragment(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.AETHER_FRAGMENT] = enabled }
    }

    // Fragment size (bytes) and delay (ms) accept a single number or
    // a "min-max" range. Anything else is stored as empty, which
    // means "Aether's own default" (8-16 bytes / 2-10 ms).
    suspend fun setAetherFragmentSize(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_FRAGMENT_SIZE] = validFragmentSpec(value) }
    }

    suspend fun setAetherFragmentDelay(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_FRAGMENT_DELAY] = validFragmentSpec(value) }
    }

    suspend fun setAetherPeer(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_PEER] = value.trim() }
    }

    suspend fun setAetherWgPeer(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_WG_PEER] = value.trim() }
    }

    suspend fun setAetherGoolPeer(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_GOOL_PEER] = value.trim() }
    }

    suspend fun setAetherMimOuterPeer(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_MIM_OUTER_PEER] = value.trim() }
    }

    suspend fun setAetherMimInnerPeer(value: String) {
        context.unbarDataStore.edit { it[Keys.AETHER_MIM_INNER_PEER] = value.trim() }
    }

    suspend fun setAetherKeepaliveSecs(value: Int) {
        context.unbarDataStore.edit { it[Keys.AETHER_KEEPALIVE_SECS] = value.coerceAtLeast(0) }
    }

    suspend fun setAetherValidateSecs(value: Int) {
        context.unbarDataStore.edit { it[Keys.AETHER_VALIDATE_SECS] = value.coerceAtLeast(0) }
    }

    suspend fun setAetherStartupSecs(value: Int) {
        context.unbarDataStore.edit { it[Keys.AETHER_STARTUP_SECS] = value.coerceAtLeast(0) }
    }

    suspend fun setAetherReconnectSecs(value: Int) {
        context.unbarDataStore.edit { it[Keys.AETHER_RECONNECT_SECS] = value.coerceAtLeast(0) }
    }

    suspend fun setAetherLogLevel(level: AetherLogLevel) {
        context.unbarDataStore.edit { it[Keys.AETHER_LOG_LEVEL] = level.name }
    }

    /**
     * Writes the bundled default profile (assets/aether/default-profile.json)
     * into DataStore, but only for the keys that are still missing.
     * A value the user has changed is never overwritten, and the
     * function is safe to call on every start.
     *
     * The asset is the app's "default Aether config": it is a settings
     * set, NOT an Aether identity file. `aether.toml` belongs to
     * Aether itself and is never written by Unbar.
     */
    suspend fun seedAetherDefaults() {
        val defaults = readAetherDefaultsAsset() ?: return
        context.unbarDataStore.edit { prefs ->
            if (prefs[Keys.AETHER_PROTOCOL] == null) prefs[Keys.AETHER_PROTOCOL] = defaults.protocol.name
            if (prefs[Keys.AETHER_TRANSPORT] == null) prefs[Keys.AETHER_TRANSPORT] = defaults.transport.name
            if (prefs[Keys.AETHER_SCAN_MODE] == null) prefs[Keys.AETHER_SCAN_MODE] = defaults.scanMode.name
            if (prefs[Keys.AETHER_NOIZE] == null) prefs[Keys.AETHER_NOIZE] = defaults.noise.name
            if (prefs[Keys.AETHER_IP_VERSION] == null) prefs[Keys.AETHER_IP_VERSION] = defaults.ipVersion.name
            if (prefs[Keys.AETHER_QUICK_RECONNECT] == null) prefs[Keys.AETHER_QUICK_RECONNECT] = defaults.quickReconnect
            if (prefs[Keys.AETHER_DATA_CHECK] == null) prefs[Keys.AETHER_DATA_CHECK] = defaults.dataCheck
            if (prefs[Keys.AETHER_FRAGMENT] == null) prefs[Keys.AETHER_FRAGMENT] = defaults.fragment
            if (prefs[Keys.AETHER_FRAGMENT_SIZE] == null) prefs[Keys.AETHER_FRAGMENT_SIZE] = defaults.fragmentSize
            if (prefs[Keys.AETHER_FRAGMENT_DELAY] == null) prefs[Keys.AETHER_FRAGMENT_DELAY] = defaults.fragmentDelay
            if (prefs[Keys.AETHER_PEER] == null) prefs[Keys.AETHER_PEER] = defaults.peer
            if (prefs[Keys.AETHER_WG_PEER] == null) prefs[Keys.AETHER_WG_PEER] = defaults.wgPeer
            if (prefs[Keys.AETHER_GOOL_PEER] == null) prefs[Keys.AETHER_GOOL_PEER] = defaults.goolPeer
            if (prefs[Keys.AETHER_MIM_OUTER_PEER] == null) prefs[Keys.AETHER_MIM_OUTER_PEER] = defaults.mimOuterPeer
            if (prefs[Keys.AETHER_MIM_INNER_PEER] == null) prefs[Keys.AETHER_MIM_INNER_PEER] = defaults.mimInnerPeer
            if (prefs[Keys.AETHER_KEEPALIVE_SECS] == null) prefs[Keys.AETHER_KEEPALIVE_SECS] = defaults.keepaliveSecs
            if (prefs[Keys.AETHER_VALIDATE_SECS] == null) prefs[Keys.AETHER_VALIDATE_SECS] = defaults.validateSecs
            if (prefs[Keys.AETHER_STARTUP_SECS] == null) prefs[Keys.AETHER_STARTUP_SECS] = defaults.startupSecs
            if (prefs[Keys.AETHER_RECONNECT_SECS] == null) prefs[Keys.AETHER_RECONNECT_SECS] = defaults.reconnectSecs
            if (prefs[Keys.AETHER_LOG_LEVEL] == null) prefs[Keys.AETHER_LOG_LEVEL] = defaults.logLevel.name
        }
    }

    /**
     * Clears every Aether setting and re-seeds it from the bundled
     * default profile — the "Reset to defaults" action in Settings.
     */
    suspend fun resetAetherSettings() {
        context.unbarDataStore.edit { prefs ->
            prefs.remove(Keys.AETHER_PROTOCOL)
            prefs.remove(Keys.AETHER_TRANSPORT)
            prefs.remove(Keys.AETHER_SCAN_MODE)
            prefs.remove(Keys.AETHER_NOIZE)
            prefs.remove(Keys.AETHER_IP_VERSION)
            prefs.remove(Keys.AETHER_QUICK_RECONNECT)
            prefs.remove(Keys.AETHER_DATA_CHECK)
            prefs.remove(Keys.AETHER_FRAGMENT)
            prefs.remove(Keys.AETHER_FRAGMENT_SIZE)
            prefs.remove(Keys.AETHER_FRAGMENT_DELAY)
            prefs.remove(Keys.AETHER_PEER)
            prefs.remove(Keys.AETHER_WG_PEER)
            prefs.remove(Keys.AETHER_GOOL_PEER)
            prefs.remove(Keys.AETHER_MIM_OUTER_PEER)
            prefs.remove(Keys.AETHER_MIM_INNER_PEER)
            prefs.remove(Keys.AETHER_KEEPALIVE_SECS)
            prefs.remove(Keys.AETHER_VALIDATE_SECS)
            prefs.remove(Keys.AETHER_STARTUP_SECS)
            prefs.remove(Keys.AETHER_RECONNECT_SECS)
            prefs.remove(Keys.AETHER_LOG_LEVEL)
        }
        seedAetherDefaults()
    }

    /**
     * The bundled default profile. A missing or unreadable asset is
     * not an error: the Kotlin defaults (which are the same values)
     * are used instead.
     */
    private fun readAetherDefaultsAsset(): AetherSettings? = runCatching {
        val text = context.assets.open(AETHER_DEFAULTS_ASSET)
            .bufferedReader()
            .use { it.readText() }
        val json = JSONObject(text)
        AetherSettings(
            protocol = parseEnum(json.optString("aether_protocol", AetherProtocol.MASQUE.name), AetherProtocol.MASQUE),
            transport = parseEnum(json.optString("aether_transport", AetherTransport.H3.name), AetherTransport.H3),
            scanMode = parseEnum(json.optString("aether_scan_mode", AetherScanMode.BALANCED.name), AetherScanMode.BALANCED),
            noise = parseEnum(json.optString("aether_noize", AetherNoise.BALANCED.name), AetherNoise.BALANCED),
            ipVersion = parseEnum(json.optString("aether_ip_version", AetherIpVersion.V4.name), AetherIpVersion.V4),
            quickReconnect = json.optBoolean("aether_quick_reconnect", true),
            dataCheck = json.optBoolean("aether_data_check", true),
            fragment = json.optBoolean("aether_fragment", false),
            fragmentSize = validFragmentSpec(json.optString("aether_fragment_size", "")),
            fragmentDelay = validFragmentSpec(json.optString("aether_fragment_delay", "")),
            peer = json.optString("aether_peer", "").trim(),
            wgPeer = json.optString("aether_wg_peer", "").trim(),
            goolPeer = json.optString("aether_gool_peer", "").trim(),
            mimOuterPeer = json.optString("aether_mim_outer_peer", "").trim(),
            mimInnerPeer = json.optString("aether_mim_inner_peer", "").trim(),
            keepaliveSecs = json.optInt("aether_keepalive_secs", 0).coerceAtLeast(0),
            validateSecs = json.optInt("aether_validate_secs", 0).coerceAtLeast(0),
            startupSecs = json.optInt("aether_startup_secs", 0).coerceAtLeast(0),
            reconnectSecs = json.optInt("aether_reconnect_secs", 0).coerceAtLeast(0),
            logLevel = parseEnum(json.optString("aether_log_level", AetherLogLevel.INFO.name), AetherLogLevel.INFO)
        )
    }.getOrNull()

    suspend fun setActiveServerId(serverId: Long?) {
        context.unbarDataStore.edit {
            if (serverId == null) it.remove(Keys.ACTIVE_SERVER_ID)
            else it[Keys.ACTIVE_SERVER_ID] = serverId
        }
    }

    // Resolver Discovery only. Every change auto-saves immediately —
    // there is no Save button in the Resolvers section anymore.
    suspend fun setResolverConfig(
        discoveryEnabled: Boolean,
        mode: DiscoveryMode,
        customResolvers: List<String>,
        country: String
    ) {
        val normalized = normalizeResolvers(customResolvers.joinToString(","))
        context.unbarDataStore.edit {
            it[Keys.DISCOVERY_ENABLED] = discoveryEnabled
            it[Keys.DISCOVERY_MODE] = mode.name
            it[Keys.CUSTOM_RESOLVERS] = normalized.joinToString(",")
            it[Keys.DISCOVERY_COUNTRY] = country.trim().uppercase().ifBlank { "IR" }
        }
    }

    // (1.0.2): store an imported (already cleaned) resolver list and
    // switch to Import mode in one edit. The Custom list is untouched.
    suspend fun setImportedResolvers(entries: List<String>, fileName: String, atMs: Long) {
        context.unbarDataStore.edit {
            it[Keys.IMPORTED_RESOLVERS] = entries.joinToString(",")
            it[Keys.IMPORT_FILE_NAME] = fileName
            it[Keys.IMPORTED_AT_MS] = atMs
            it[Keys.DISCOVERY_ENABLED] = true
            it[Keys.DISCOVERY_MODE] = DiscoveryMode.IMPORT.name
        }
    }

    // (1.0.2): forget the imported list (Clear). Stays in Import
    // mode with an empty list, like an empty Custom field.
    suspend fun clearImportedResolvers() {
        context.unbarDataStore.edit {
            it.remove(Keys.IMPORTED_RESOLVERS)
            it.remove(Keys.IMPORT_FILE_NAME)
            it.remove(Keys.IMPORTED_AT_MS)
        }
    }

    suspend fun setShowSpeedsInNotification(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.SHOW_SPEEDS_IN_NOTIFICATION] = enabled }
    }

    suspend fun setDiagnosticLogsEnabled(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.DIAGNOSTIC_LOGS_ENABLED] = enabled }
    }

    suspend fun setTcpMode(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.TCP_MODE] = enabled }
    }

    // (1.0.3): resolver scan over UDP only (false, default) or
    // UDP + TCP (true).
    suspend fun setScanUdpTcp(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.SCAN_UDP_TCP] = enabled }
    }

    // MTU (1.0.34): 0 = Auto, otherwise 1280/1400/1500.
    // Anything else is stored as Auto (0).
    suspend fun setMtu(mtu: Int) {
        context.unbarDataStore.edit { it[Keys.MTU] = validMtu(mtu) }
    }

    private fun validMtu(value: Int): Int {
        return if (value == 0 || value == 1280 || value == 1400 || value == 1500) value else 0
    }

    // DNS answer-size cap (1.0.28; 1.0.3 class boundaries): 0 = Auto,
    // otherwise 512/752/992 (see normalizeMaxAnswer). Anything else
    // is stored as Auto (0).
    suspend fun setMaxAnswer(value: Int) {
        context.unbarDataStore.edit { it[Keys.MAX_ANSWER] = validMaxAnswer(value) }
    }

    suspend fun setSocksConfig(port: Int, username: String, password: String?) {
        if (password != null) {
            passwordStore.savePassword(password)
        }
        context.unbarDataStore.edit {
            it[Keys.SOCKS_PORT] = port.coerceIn(1024, 65535)
            it[Keys.SOCKS_USERNAME] = username.trim()
        }
    }

    fun getSocksPassword(): String = passwordStore.getPassword()

    suspend fun setBandwidthLimit(uploadBps: Long, downloadBps: Long) {
        context.unbarDataStore.edit {
            it[Keys.UPLOAD_LIMIT_BPS] = uploadBps.coerceAtLeast(0L)
            it[Keys.DOWNLOAD_LIMIT_BPS] = downloadBps.coerceAtLeast(0L)
        }
    }

    suspend fun setIranGeoBypass(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.IRAN_GEO_BYPASS] = enabled }
    }

    suspend fun setCustomBypassList(items: List<String>) {
        context.unbarDataStore.edit {
            it[Keys.CUSTOM_BYPASS_LIST] = items.map { s -> s.trim() }.filter { s -> s.isNotEmpty() }.joinToString("\n")
        }
    }

    suspend fun setPerAppRouting(mode: PerAppRoutingMode, packages: Set<String>) {
        context.unbarDataStore.edit {
            it[Keys.PER_APP_MODE] = mode.name
            it[Keys.PER_APP_PACKAGES] = packages
        }
    }

    suspend fun setLanguage(language: AppLanguage) {
        // Mirror into SharedPreferences synchronously (commit) so the
        // next cold start reads the right locale without a DataStore
        // round-trip; DataStore stays the source for settingsFlow.
        mirrorLanguage(context, language)
        context.unbarDataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    suspend fun setThemeMode(themeMode: AppThemeMode) {
        context.unbarDataStore.edit { it[Keys.THEME_MODE] = themeMode.name }
    }

    suspend fun setAutoUpdateSubscriptions(enabled: Boolean) {
        context.unbarDataStore.edit { it[Keys.AUTO_UPDATE_SUBSCRIPTIONS] = enabled }
    }

    // DNS answer-size cap. (1.0.3): Soar only works in answer-size
    // classes of 512+48k bytes (512, 560, ... 1184, 1232) and floors
    // any other value to its class, so the manual choices are class
    // boundaries now: Auto (0) / 512 / 752 / 992. Legacy values are
    // migrated: 768 -> 752 and 1024 -> 992 (what Soar actually used
    // for them), 1232 -> Auto (1232 is exactly what Auto probes up
    // to). Any other class boundary below 1232 is kept as is;
    // anything else reads back as Auto.
    private fun validMaxAnswer(value: Int): Int = normalizeMaxAnswer(value)

    // (1.0.3): persist the migration once, so the stored value
    // matches what the UI shows (the read path already normalizes).
    suspend fun migrateMaxAnswer() {
        context.unbarDataStore.edit { prefs ->
            val stored = prefs[Keys.MAX_ANSWER] ?: return@edit
            val normalized = normalizeMaxAnswer(stored)
            if (normalized != stored) prefs[Keys.MAX_ANSWER] = normalized
        }
    }

    private fun parseLineList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split('\n', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, default: T): T {
        if (raw == null) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    /**
     * A fragment size or delay: a single number of bytes/milliseconds,
     * or a "min-max" range. Anything else becomes empty, which means
     * "Aether's own default" (the flag is then not passed at all).
     *
     * The UI uses the same function, so the value it shows and the
     * value it stores are always the same string — otherwise the
     * field would keep "saving" the same normalized value over and
     * over.
     */
    private fun validFragmentSpec(raw: String): String = normalizeAetherFragmentSpec(raw)
}

/**
 * Normalizes an Aether fragment size or delay: a single number of
 * bytes/milliseconds, or a "min-max" range. Anything else becomes
 * empty, which means "Aether's own default" (the flag is then not
 * passed to the core at all).
 *
 * The same function is used by the Settings field and by the
 * repository, so the text the user sees and the text that is stored
 * are always identical.
 */
fun normalizeAetherFragmentSpec(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return ""
    val parts = text.split('-').map { it.trim() }
    if (parts.size !in 1..2) return ""
    if (parts.any { it.isEmpty() || it.any { ch -> !ch.isDigit() } }) return ""
    val numbers = parts.map { it.toIntOrNull() ?: return "" }
    if (numbers.any { it <= 0 }) return ""
    return if (numbers.size == 2 && numbers[0] > numbers[1]) {
        "${numbers[1]}-${numbers[0]}"
    } else {
        parts.joinToString("-")
    }
}

/**
 * Normalizes resolver input to the standard comma-separated form
 * ("1.1.1.1:53,8.8.8.8:53"), whatever format it was typed in: lines,
 * commas, spaces or semicolons as separators; a missing port becomes
 * :53; extra spaces, symbols and letters are stripped. Entries that are
 * not a valid IPv4 address with an optional port are dropped.
 *
 * Dot-as-separator (1.0.16): a dot between two complete IPv4
 * addresses separates them — "1.1.1.1.8.8.8.8" becomes two
 * resolvers, "1.1.1.1:53.8.8.8.8" too, and a chain splits at every
 * such dot. A trailing dot after the last IP is dropped, so
 * "1.1.1.1. 8.8.8.8" becomes "1.1.1.1:53, 8.8.8.8:53". The rule
 * applies ONLY when both sides of the dot are a complete IPv4;
 * dots inside an address are untouched, and an incomplete
 * right-hand side ("1.1.1.1.8.8.8") is not split — the whole token
 * is dropped as invalid instead.
 */
fun normalizeResolvers(raw: String): List<String> {
    return splitResolverTokens(raw)
        .mapNotNull { cleanResolverToken(it) }
        .distinct()
}

// expandedResolverCount (1.0.33): how many addresses the raw
// input expands to — the number the scan will actually probe.
// Mirrors the Go core's expandResolverEntries: a CIDR range
// counts as 2^(32-prefix) addresses, a plain IP as 1; a range
// larger than /20 (>4096 addresses) is skipped by the core and
// counts as 0 here too. Capped at 5000 (the core's cap).
// The Custom field's count used to count TOKENS (a /24 showed
// "1 resolvers"), which read as "one IP" — now it shows the
// real expanded count.
fun expandedResolverCount(raw: String): Int {
    var total = 0
    for (token in normalizeResolvers(raw)) {
        if (!token.contains('/')) {
            total += 1
        } else {
            val prefix = token.substringAfter('/').toIntOrNull() ?: continue
            val hostBits = 32 - prefix
            if (hostBits > 12) continue // skipped by the core
            total += 1 shl hostBits
        }
        if (total >= 5000) return 5000
    }
    return total
}

// oversizeResolverRanges (1.0.33): the CIDR ranges in the raw
// input that are too large to scan (>4096 addresses, prefix
// < 20) — the core skips them silently, so the UI warns
// instead of letting the user wonder why the range never
// scans. Returns the original tokens (e.g. "2.188.21.0/0").
fun oversizeResolverRanges(raw: String): List<String> {
    return splitResolverTokens(raw).mapNotNull { token ->
        if (!token.contains('/')) return@mapNotNull null
        val cleaned = cleanResolverToken(token) ?: return@mapNotNull null
        val prefix = cleaned.substringAfter('/').toIntOrNull() ?: return@mapNotNull null
        if (32 - prefix > 12) cleaned else null
    }.distinct()
}

// A dot joining two complete IPv4 addresses (the first may carry a
// port: "1.1.1.1:53.8.8.8.8"). Replaced with a comma, repeatedly, so
// chains ("1.1.1.1.8.8.8.8.9.9.9.9") split at every dot.
private val IPV4_DOT_IPV4 = Regex("""((?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?)\.((?:\d{1,3}\.){3}\d{1,3})""")

private fun splitDotSeparatedIps(raw: String): String {
    var out = raw
    while (true) {
        val replaced = IPV4_DOT_IPV4.replace(out) { m -> "${m.groupValues[1]},${m.groupValues[2]}" }
        if (replaced == out) return out
        out = replaced
    }
}

private fun splitResolverTokens(raw: String): List<String> {
    // (1.0.2): Persian/Arabic digits and separators become their
    // ASCII forms first, and dash ranges ("a.b.c.d-a.b.c.e") turn
    // into the exact CIDR blocks that cover them, so typed text and
    // imported files read the same way.
    val prepared = expandDashRanges(asciiResolverText(raw))
    return splitDotSeparatedIps(prepared).split(',', ';', '\n', '\r', '\t', ' ')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

// (1.0.2): Persian (U+06F0..06F9) and Arabic-Indic (U+0660..0669)
// digits -> ASCII; Persian comma / semicolon / full stop and the
// zero-width joiners Persian keyboards insert -> ASCII or removed.
internal fun asciiResolverText(raw: String): String {
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        when (ch) {
            in '\u06F0'..'\u06F9' -> sb.append('0' + (ch - '\u06F0'))
            in '\u0660'..'\u0669' -> sb.append('0' + (ch - '\u0660'))
            '\u060C' -> sb.append(',')
            '\u061B' -> sb.append(';')
            '\u06D4' -> sb.append('.')
            '\u066B' -> sb.append('.')
            '\u200C', '\u200D', '\u200E', '\u200F', '\uFEFF' -> Unit
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

private val DASH_RANGE = Regex("""(?<![\d.])(\d{1,3}(?:\.\d{1,3}){3})\s*[-\u2013\u2014]\s*(\d{1,3}(?:\.\d{1,3}){3})(?![\d.])""")

// (1.0.2): "2.188.21.1-2.188.21.254" -> the minimal CIDR blocks
// covering exactly that range ("2.188.21.1/32,2.188.21.2/31,...").
// A reversed range is swapped; an invalid address leaves the text
// as-is so it is reported as ignored.
internal fun expandDashRanges(raw: String): String {
    if (!raw.contains('-') && !raw.contains('\u2013') && !raw.contains('\u2014')) return raw
    return DASH_RANGE.replace(raw) { m ->
        val a = canonicalIpv4(m.groupValues[1])?.let { ipv4ToLong(it) }
        val b = canonicalIpv4(m.groupValues[2])?.let { ipv4ToLong(it) }
        if (a == null || b == null) m.value
        else rangeToCidrs(minOf(a, b), maxOf(a, b)).joinToString(",")
    }
}

// (1.0.2): an IPv4 address in canonical form, or null. Leading
// zeros are dropped ("010.001.2.3" -> "10.1.2.3") instead of the
// whole entry being rejected.
internal fun canonicalIpv4(ip: String): String? {
    val octets = ip.split('.')
    if (octets.size != 4) return null
    val out = ArrayList<Int>(4)
    for (o in octets) {
        if (o.isEmpty() || o.length > 3 || !o.all { it in '0'..'9' }) return null
        val n = o.toInt()
        if (n !in 0..255) return null
        out.add(n)
    }
    return out.joinToString(".")
}

internal fun ipv4ToLong(ip: String): Long {
    val p = ip.split('.')
    return (p[0].toLong() shl 24) or (p[1].toLong() shl 16) or (p[2].toLong() shl 8) or p[3].toLong()
}

internal fun longToIpv4(v: Long): String =
    "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"

internal fun rangeToCidrs(start: Long, end: Long): List<String> {
    val out = ArrayList<String>()
    var cur = start
    while (cur <= end) {
        var size = if (cur == 0L) 32 else java.lang.Long.numberOfTrailingZeros(cur).coerceAtMost(32)
        while (size > 0 && cur + (1L shl size) - 1 > end) size--
        out.add("${longToIpv4(cur)}/${32 - size}")
        cur += 1L shl size
        if (out.size > 64) break // pathological input; never expected
    }
    return out
}

// One token -> "ip:port", or a CIDR range "ip/prefix" passed
// through unchanged, or null when it is neither a valid IPv4 with
// an optional port nor a valid CIDR range. Plain IPs keep only
// digits, dots and colons — strips spaces, symbols and stray
// letters — and drop a stray dot at either end ("1.1.1.1." ->
// "1.1.1.1"). A CIDR range ("2.188.21.0/24", 1.0.32) is validated
// (IPv4 + prefix 0-32, no leading zeros, no port) and returned
// as-is — the Go core expands it to every address in the range
// (each with :53) when scanning/connecting.
private fun cleanResolverToken(token: String): String? {
    val trimmed = token.trim()
    if (trimmed.contains('/')) {
        val cidrParts = trimmed.split('/')
        if (cidrParts.size != 2) return null
        val ip = canonicalIpv4(cidrParts[0].filter { it in '0'..'9' || it == '.' }.trim('.')) ?: return null
        val prefix = cidrParts[1].trim()
        // Prefix must be a plain 0-32 number, no port.
        if (prefix.isEmpty() || prefix.length > 2 || !prefix.all { it in '0'..'9' }) return null
        val prefixNum = prefix.toIntOrNull() ?: return null
        if (prefixNum !in 0..32) return null
        // (1.0.2): host bits set ("5.200.14.7/24") -> the range's
        // network address ("5.200.14.0/24"), the range the user meant.
        return "${cidrNetwork(ip, prefixNum)}/$prefixNum"
    }
    val cleaned = token.filter { it in '0'..'9' || it == '.' || it == ':' }.trim('.')
    if (cleaned.isBlank()) return null
    val parts = cleaned.split(':')
    val ip = canonicalIpv4(parts.getOrNull(0).orEmpty()) ?: return null
    val port = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "53"
    val portNum = port.toIntOrNull() ?: return null
    if (portNum !in 1..65535) return null
    return "$ip:$portNum"
}

internal fun cidrNetwork(ip: String, prefix: Int): String {
    val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
    return longToIpv4(ipv4ToLong(ip) and mask)
}

/**
 * The resolver entries the user typed that normalization DROPS
 * (B5, 1.0.15): IPv6 addresses and hostnames are not valid
 * resolvers for this app (IPv4 only), so they are ignored. Returns
 * the ORIGINAL tokens (what the user typed), so the Settings screen
 * can show them as a warning instead of dropping them silently.
 */
fun droppedResolverTokens(raw: String): List<String> {
    return splitResolverTokens(raw)
        .filter { cleanResolverToken(it) == null }
        .distinct()
}

// (1.0.3) DNS answer-size cap normalization, shared by the read
// path, the setter and the one-time migration. Mirrors the core's
// normalizeMaxAnswer except that 1232 maps to Auto here (the manual
// 1232 option was removed: it equals Auto).
val MANUAL_MAX_ANSWER_OPTIONS = listOf(512, 752, 992)

fun normalizeMaxAnswer(value: Int): Int = when {
    value == 0 -> 0
    value == 768 -> 752
    value == 1024 -> 992
    value >= 1232 -> 0
    value >= 512 && (value - 512) % 48 == 0 -> value
    else -> 0
}
