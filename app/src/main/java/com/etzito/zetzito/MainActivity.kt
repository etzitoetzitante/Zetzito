package com.etzito.zetzito

import android.app.Activity
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.content.ContextCompat
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import android.widget.ImageView
import android.widget.VideoView
import android.media.MediaMetadataRetriever
import com.etzito.zetzito.security.DeviceIdentityManager
import com.etzito.zetzito.security.EncryptedLocalChatStore
import com.etzito.zetzito.discovery.NsdLocalDiscoveryDataSource
import com.etzito.zetzito.discovery.GlobalDirectoryClient
import com.etzito.zetzito.discovery.PublicDiscoveryProfile
import com.etzito.zetzito.discovery.PresenceState
import com.etzito.zetzito.networking.PeerConnectionCoordinator
import org.webrtc.DataChannel
import org.webrtc.PeerConnection
import kotlinx.coroutines.launch

private val Ink = Color(0xFF100D18)
private val Panel = Color(0xFF1D1828)
private val Violet = Color(0xFFB78AFF)
private val Pink = Color(0xFFFF78B7)
private val Muted = Color(0xFFB8AEC5)

private val ZetzitoColors = darkColorScheme(
    primary = Violet,
    secondary = Pink,
    background = Ink,
    surface = Panel,
    onPrimary = Ink,
    onBackground = Color(0xFFF8F4FF),
    onSurface = Color(0xFFF8F4FF)
)

private enum class AppTab(val symbol: String) {
    Discover("⌕"), Likes("♡"), Chats("▤"), Profile("●")
}

private data class UserProfile(
    val name: String = "",
    val age: String = "",
    val identity: String = "",
    val orientation: String = "",
    val city: String = "",
    val bio: String = ""
)

private const val PROFILE_PREFS = "zetzito_profile"
private const val ALBUM_PREFS = "zetzito_albums"
private const val DISCOVERY_PREFS = "zetzito_discovery"
private const val ACTIVITY_PREFS = "zetzito_activity"
private data class AlbumMedia(val uri: String, val name: String)
private fun loadAlbumMedia(context: Context, album: String): List<AlbumMedia> {
    val prefs = context.getSharedPreferences(ALBUM_PREFS, Context.MODE_PRIVATE)
    val key = if (album == "public") "public_media" else "private_media"
    // Migrate the previous single album into the private album, never into public.
    if (!prefs.contains("private_media") && !prefs.contains("public_media") && prefs.contains("media")) {
        prefs.edit().putStringSet("private_media", prefs.getStringSet("media", emptySet())?.toSet() ?: emptySet())
            .remove("media").apply()
    }
    return prefs.getStringSet(key, emptySet()).orEmpty()
        .mapNotNull { entry -> val p = entry.split("|", limit = 2); if (p.size == 2) AlbumMedia(p[0], p[1]) else null }
}
private fun saveAlbumMedia(context: Context, album: String, media: List<AlbumMedia>) {
    val key = if (album == "public") "public_media" else "private_media"
    context.getSharedPreferences(ALBUM_PREFS, Context.MODE_PRIVATE).edit()
        .putStringSet(key, media.map { it.uri + "|" + it.name }.toSet()).apply()
}
private fun mediaDisplayName(context: Context, uri: Uri): String {
    var name = context.getString(R.string.media_file)
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) { val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0) name = c.getString(i) ?: name }
    }
    return name
}

private fun loadProfile(context: Context): UserProfile {
    val prefs = context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
    return UserProfile(
        name = prefs.getString("name", "") ?: "",
        age = prefs.getString("age", "") ?: "",
        identity = prefs.getString("identity", "") ?: "",
        orientation = prefs.getString("orientation", "") ?: "",
        city = prefs.getString("city", "") ?: "",
        bio = prefs.getString("bio", "") ?: ""
    )
}

private fun saveProfile(context: Context, profile: UserProfile) {
    context.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE).edit()
        .putString("name", profile.name)
        .putString("age", profile.age)
        .putString("identity", profile.identity)
        .putString("orientation", profile.orientation)
        .putString("city", profile.city)
        .putString("bio", profile.bio)
        .apply()
}

private data class SamplePerson(
    val name: String,
    val age: Int,
    val identity: String,
    val distance: String,
    val initials: String,
    val bio: String,
    val accent: Color,
    val userId: String? = null
)

private val samplePeople = listOf(
    SamplePerson("Alex", 26, "Hombre gay", "A 2 km", "A",
        "Fan de la música, los cafés y las buenas conversaciones.", Color(0xFF7656A8)),
    SamplePerson("Sam", 24, "Persona trans", "A 5 km", "S",
        "Me encanta conocer lugares nuevos y hacer amistades.", Color(0xFF9B557C)),
    SamplePerson("Dani", 29, "Hombre bisexual", "A 8 km", "D",
        "Cine, videojuegos y planes espontáneos.", Color(0xFF456F83))
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ZetzitoApp() }
    }
}

@Composable
private fun ZetzitoApp() {
    var selectedTab by remember { mutableStateOf(AppTab.Discover) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? Activity
    val appScope = rememberCoroutineScope()
    var profile by remember { mutableStateOf(loadProfile(context)) }
    var editingProfile by remember { mutableStateOf(false) }
    var managingAlbums by remember { mutableStateOf(false) }
    var preferencesOpen by remember { mutableStateOf(false) }
    var privacyOpen by remember { mutableStateOf(false) }
    var administrationOpen by remember { mutableStateOf(false) }
    var isAdministrator by remember { mutableStateOf(false) }
    val activityPrefs = remember { context.getSharedPreferences(ACTIVITY_PREFS, Context.MODE_PRIVATE) }
    var lastActive by remember { mutableLongStateOf(activityPrefs.getLong("last_active", 0L)) }
    var showActivityStatus by remember { mutableStateOf(activityPrefs.getBoolean("show_activity", true)) }
    var notifyLikes by remember { mutableStateOf(activityPrefs.getBoolean("notify_likes", true)) }
    var notifyMessages by remember { mutableStateOf(activityPrefs.getBoolean("notify_messages", true)) }
    LaunchedEffect(Unit) {
        lastActive = System.currentTimeMillis()
        activityPrefs.edit().putLong("last_active", lastActive).apply()
    }
    val privacyPrefs = remember { context.getSharedPreferences("zetzito_privacy", Context.MODE_PRIVATE) }
    var blockedPeople by remember { mutableStateOf(privacyPrefs.getStringSet("blocked_people", emptySet())?.toSet() ?: emptySet()) }
    var profileVisible by remember { mutableStateOf(privacyPrefs.getBoolean("profile_visible", true)) }
    var allowMessages by remember { mutableStateOf(privacyPrefs.getBoolean("allow_messages", true)) }
    var showDistance by remember { mutableStateOf(privacyPrefs.getBoolean("show_distance", false)) }
    val directoryPrefs = remember { context.getSharedPreferences("zetzito_directory", Context.MODE_PRIVATE) }
    var directoryServerUrl by remember { mutableStateOf(directoryPrefs.getString("server_url", "") ?: "") }
    fun withdrawDirectoryListing() {
        val serverUrl = directoryServerUrl
        if (serverUrl.startsWith("https://", true)) {
            appScope.launch {
                val identity = runCatching { DeviceIdentityManager().getOrCreateIdentity() }.getOrNull()
                if (identity != null) {
                    val client = runCatching { GlobalDirectoryClient(serverUrl) }.getOrNull()
                    if (client != null) {
                        runCatching { client.stopPublishing(identity.userId) }
                        client.close()
                    }
                }
            }
        }
    }
    var likedPeople by remember { mutableStateOf(context.getSharedPreferences(DISCOVERY_PREFS, Context.MODE_PRIVATE).getStringSet("liked_people", emptySet())?.toSet() ?: emptySet()) }
    LaunchedEffect(selectedTab, directoryServerUrl, preferencesOpen) {
        if (selectedTab == AppTab.Profile && !preferencesOpen) {
            isAdministrator = false
            if (directoryServerUrl.startsWith("https://", true)) {
                val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                if (client != null) {
                    isAdministrator = client.checkAdministratorAccess()
                    client.close()
                }
            }
        }
    }
    LaunchedEffect(directoryServerUrl) {
        val shouldRefreshDirectoryPresence =
            directoryServerUrl.startsWith("https://", true) &&
                (directoryPrefs.getBoolean("publish_country", false) || directoryPrefs.getBoolean("publish_nearby", false)) &&
                privacyPrefs.getBoolean("profile_visible", true) &&
                activityPrefs.getBoolean("show_activity", true)
        if (shouldRefreshDirectoryPresence) {
            val identity = runCatching { DeviceIdentityManager().getOrCreateIdentity() }.getOrNull()
            if (identity != null) {
                val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                if (client != null) {
                    runCatching { client.publishActivity(identity.userId, System.currentTimeMillis()) }
                    client.close()
                }
            }
        }
    }
    var selectedAlbum by remember { mutableStateOf("private") }
    var privateMedia by remember { mutableStateOf(loadAlbumMedia(context, "private")) }
    var publicMedia by remember { mutableStateOf(loadAlbumMedia(context, "public")) }
    val albumPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        val additions = uris.map { uri ->
            try { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            AlbumMedia(uri.toString(), mediaDisplayName(context, uri))
        }
        if (selectedAlbum == "public") {
            val updated = (publicMedia + additions).distinctBy { it.uri }
            publicMedia = updated
            saveAlbumMedia(context, "public", updated)
        } else {
            val updated = (privateMedia + additions).distinctBy { it.uri }
            privateMedia = updated
            saveAlbumMedia(context, "private", updated)
        }
    }

    SideEffect {
        val protectPrivateAlbum = selectedTab == AppTab.Profile && managingAlbums && selectedAlbum == "private"
        activity?.window?.setFlags(
            if (protectPrivateAlbum) android.view.WindowManager.LayoutParams.FLAG_SECURE else 0,
            android.view.WindowManager.LayoutParams.FLAG_SECURE
        )
    }

    MaterialTheme(colorScheme = ZetzitoColors) {
        Scaffold(
            containerColor = Ink,
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = Color.White) {
                    AppTab.values().forEach { tab ->
                        NavigationBarItem(
                            selected = selectedTab == tab,
                            onClick = {
                                selectedTab = tab
                                editingProfile = false
                                managingAlbums = false
                                preferencesOpen = false
                                privacyOpen = false
                                administrationOpen = false
                            },
                            icon = { Text(tab.symbol, fontSize = 23.sp) },
                            label = { Text(stringResource(when (tab) { AppTab.Discover -> R.string.tab_discover; AppTab.Likes -> R.string.tab_likes; AppTab.Chats -> R.string.tab_chats; AppTab.Profile -> R.string.tab_profile })) }
                        )
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (selectedTab) {
                    AppTab.Discover -> DiscoverScreen(
                        likedPeople = likedPeople,
                        blockedPeople = blockedPeople,
                        directoryServerUrl = directoryServerUrl,
                        onBlock = { userId, displayName ->
                            blockedPeople = blockedPeople + userId
                            privacyPrefs.edit().putStringSet("blocked_people", blockedPeople).apply()
                            likedPeople = likedPeople - userId
                            context.getSharedPreferences(DISCOVERY_PREFS, Context.MODE_PRIVATE).edit()
                                .putStringSet("liked_people", likedPeople).apply()
                            if (directoryServerUrl.startsWith("https://", true) && userId.matches(Regex("^[a-f0-9]{64}$"))) {
                                appScope.launch {
                                    val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                                    if (client != null) {
                                        runCatching { client.blockProfile(userId) }
                                        client.close()
                                    }
                                }
                            }
                        },
                        onLike = { person ->
                            val likeKey = person.userId ?: person.name
                            val isAlreadyLiked = likeKey in likedPeople
                            val updated = if (isAlreadyLiked) likedPeople - likeKey else likedPeople + likeKey
                            likedPeople = updated
                            context.getSharedPreferences(DISCOVERY_PREFS, Context.MODE_PRIVATE).edit().putStringSet("liked_people", updated).apply()
                        }
                    )
                    AppTab.Likes -> LikesScreen(
                        people = samplePeople.filter { it.name in likedPeople && it.name !in blockedPeople },
                        onUnlike = { person ->
                            val updated = likedPeople - person.name
                            likedPeople = updated
                            context.getSharedPreferences(DISCOVERY_PREFS, Context.MODE_PRIVATE).edit().putStringSet("liked_people", updated).apply()
                        }
                    )
                    AppTab.Chats -> ChatsScreen(context, blockedPeople, directoryServerUrl)
                    AppTab.Profile -> {
                        if (administrationOpen && isAdministrator) {
                            AdministrationScreen(directoryServerUrl = directoryServerUrl, onBack = { administrationOpen = false })
                        } else if (privacyOpen) {
                            PrivacyScreen(
                                blockedPeople = blockedPeople,
                                profileVisible = profileVisible,
                                allowMessages = allowMessages,
                                showDistance = showDistance,
                                onBack = { privacyOpen = false },
                                onProfileVisibleChange = {
                                    profileVisible = it
                                    privacyPrefs.edit().putBoolean("profile_visible", it).apply()
                                    if (!it) withdrawDirectoryListing()
                                },
                                onAllowMessagesChange = {
                                    allowMessages = it
                                    privacyPrefs.edit().putBoolean("allow_messages", it).apply()
                                },
                                onShowDistanceChange = {
                                    showDistance = it
                                    privacyPrefs.edit().putBoolean("show_distance", it).apply()
                                },
                                onBlock = { person ->
                                    blockedPeople = blockedPeople + person
                                    privacyPrefs.edit().putStringSet("blocked_people", blockedPeople).apply()
                                    likedPeople = likedPeople - person
                                    context.getSharedPreferences(DISCOVERY_PREFS, Context.MODE_PRIVATE)
                                        .edit().putStringSet("liked_people", likedPeople).apply()
                                },
                                onUnblock = { person ->
                                    blockedPeople = blockedPeople - person
                                    privacyPrefs.edit().putStringSet("blocked_people", blockedPeople).apply()
                                    if (directoryServerUrl.startsWith("https://", true) && person.matches(Regex("^[a-f0-9]{64}$"))) {
                                        appScope.launch {
                                            val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                                            if (client != null) {
                                                runCatching { client.unblockProfile(person) }
                                                client.close()
                                            }
                                        }
                                    }
                                },
                                onReport = { person, reason ->
                                    val reports = privacyPrefs.getStringSet("local_reports", emptySet())?.toMutableSet() ?: mutableSetOf()
                                    reports.add(person + "|" + reason + "|" + System.currentTimeMillis())
                                    privacyPrefs.edit().putStringSet("local_reports", reports).apply()
                                }
                            )
                        } else if (managingAlbums) {
                            AlbumScreen(
                                privateMedia = privateMedia,
                                publicMedia = publicMedia,
                                selectedAlbum = selectedAlbum,
                                onSelectAlbum = { selectedAlbum = it },
                                onAdd = { albumPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                                onRemove = { item ->
                                    try { context.contentResolver.releasePersistableUriPermission(Uri.parse(item.uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
                                    if (selectedAlbum == "public") {
                                        val updated = publicMedia.filterNot { it.uri == item.uri }
                                        publicMedia = updated
                                        saveAlbumMedia(context, "public", updated)
                                    } else {
                                        val updated = privateMedia.filterNot { it.uri == item.uri }
                                        privateMedia = updated
                                        saveAlbumMedia(context, "private", updated)
                                    }
                                },
                                onBack = { managingAlbums = false }
                            )
                        } else if (preferencesOpen) {
                            PreferencesScreen(
                                onBack = { preferencesOpen = false },
                                lastActive = lastActive,
                                directoryServerUrl = directoryServerUrl,
                                onDirectoryServerUrlChange = { value ->
                                    if (value.isBlank()) withdrawDirectoryListing()
                                    directoryServerUrl = value
                                    directoryPrefs.edit().putString("server_url", value.trim()).apply()
                                },
                                onDirectoryOptOut = { withdrawDirectoryListing() },
                                showActivityStatus = showActivityStatus,
                                notifyLikes = notifyLikes,
                                notifyMessages = notifyMessages,
                                onShowActivityChange = {
                                    showActivityStatus = it
                                    activityPrefs.edit().putBoolean("show_activity", it).apply()
                                    if (!it) withdrawDirectoryListing()
                                },
                                onNotifyLikesChange = {
                                    notifyLikes = it
                                    activityPrefs.edit().putBoolean("notify_likes", it).apply()
                                },
                                onNotifyMessagesChange = {
                                    notifyMessages = it
                                    activityPrefs.edit().putBoolean("notify_messages", it).apply()
                                }
                            )
                        } else if (editingProfile) {
                            EditProfileScreen(
                                initialProfile = profile,
                                onCancel = { editingProfile = false },
                                onSave = { updated ->
                                    profile = updated
                                    saveProfile(context, updated)
                                    editingProfile = false
                                }
                            )
                        } else {
                            ProfileScreen(
                                profile = profile,
                                onEdit = { editingProfile = true },
                                onAlbums = { managingAlbums = true },
                                onPreferences = { preferencesOpen = true },
                                onPrivacy = { privacyOpen = true },
                                showAdministration = isAdministrator,
                                onAdministration = { administrationOpen = true }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverScreen(
    likedPeople: Set<String>,
    blockedPeople: Set<String>,
    directoryServerUrl: String,
    onBlock: (String, String) -> Unit,
    onLike: (SamplePerson) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var remoteProfiles by remember { mutableStateOf<List<PublicDiscoveryProfile>>(emptyList()) }
    var directoryStatus by remember { mutableStateOf("Configura un servidor HTTPS en Preferencias para consultar usuarios reales.") }
    var directoryLoading by remember { mutableStateOf(false) }
    var directoryMode by remember { mutableStateOf("country") }
    var hasCoarseLocation by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCoarseLocation = granted
        directoryStatus = if (granted) "Permiso de ubicación aproximada concedido. Pulsa de nuevo «Cerca de mí»." else "Sin permiso de ubicación no se puede buscar por distancia."
    }
    val directoryClient = remember(directoryServerUrl) {
        if (directoryServerUrl.startsWith("https://", ignoreCase = true)) {
            runCatching {
                GlobalDirectoryClient(
                    serverBaseUrl = directoryServerUrl.trim(),
                    locationProvider = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) null
                        else {
                            val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER).firstNotNullOfOrNull { provider ->
                                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let { it.latitude to it.longitude }
                            }
                        }
                    }
                )
            }.getOrNull()
        } else null
    }
    DisposableEffect(directoryClient) { onDispose { directoryClient?.close() } }
    var showFilters by remember { mutableStateOf(false) }
    var selectedIdentity by remember { mutableStateOf("all") }
    var maxDistance by remember { mutableFloatStateOf(25f) }
    var selectedPerson by remember { mutableStateOf<SamplePerson?>(null) }
    var reportTarget by remember { mutableStateOf<PublicDiscoveryProfile?>(null) }
    var reportReason by remember { mutableStateOf("HARASSMENT") }
    var reportStatus by remember { mutableStateOf("") }
    val identities = listOf(
        "all" to stringResource(R.string.filter_all),
        "Hombre gay" to stringResource(R.string.identity_gay_man),
        "Persona trans" to stringResource(R.string.identity_trans_person),
        "Hombre bisexual" to stringResource(R.string.identity_bisexual_man)
    )
    val filteredPeople = samplePeople.filter { person -> person.name !in blockedPeople &&
        (selectedIdentity == "all" || person.identity == selectedIdentity) &&
            (person.distance.filter { it.isDigit() }.toIntOrNull() ?: 0) <= maxDistance.toInt()
    }
    val visibleRemoteProfiles = remoteProfiles.filter {
        it.displayName !in blockedPeople && it.userId !in blockedPeople &&
            com.etzito.zetzito.discovery.PresencePolicy.isDiscoverable(it.lastActiveAtEpochMillis, System.currentTimeMillis())
    }
    fun searchDirectory(mode: String) {
        val client = directoryClient
        if (client == null) {
            directoryStatus = "Configura una dirección HTTPS válida del directorio en Perfil > Preferencias."
            return
        }
        directoryMode = mode
        coroutineScope.launch {
            directoryLoading = true
            directoryStatus = "Buscando perfiles activos…"
            try {
                remoteProfiles = if (mode == "country") {
                    val country = java.util.Locale.getDefault().country.uppercase(java.util.Locale.ROOT).ifBlank { "MX" }
                    client.discoverByCountry(country, 100)
                } else {
                    client.discoverNearbyByDistance(maxDistance.toInt().coerceIn(1, 500), 50)
                }
                directoryStatus = if (remoteProfiles.isEmpty()) "No hay perfiles públicos activos en este alcance por ahora." else "Encontramos ${remoteProfiles.size} perfil(es) público(s)."
            } catch (error: Exception) {
                directoryStatus = "No se pudo consultar el directorio: " + (error.message ?: "error desconocido")
            } finally {
                directoryLoading = false
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(Modifier.padding(top = 24.dp)) {
                Text("Zetzito", color = Violet, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                Text(stringResource(R.string.tagline), color = Muted, fontSize = 14.sp)
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF26382F))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF69D99A)))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.active_last_24h),
                        color = Color(0xFFB8F0CE), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.near_you), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { showFilters = true }) { Text(stringResource(R.string.filters)) }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Directorio Zetzito", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Busca personas reales activas durante las últimas 24 horas. La búsqueda por país no necesita ubicación; la búsqueda cercana utiliza solo ubicación aproximada.", color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { searchDirectory("country") }, enabled = !directoryLoading, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Violet)) {
                            Text(if (directoryLoading && directoryMode == "country") "Buscando…" else "Mi país")
                        }
                        OutlinedButton(onClick = {
                            if (directoryClient == null) searchDirectory("nearby")
                            else if (!hasCoarseLocation) locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                            else searchDirectory("nearby")
                        }, enabled = !directoryLoading, modifier = Modifier.weight(1f)) {
                            Text(if (directoryLoading && directoryMode == "nearby") "Buscando…" else "Cerca de mí")
                        }
                    }
                    Text(directoryStatus, color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
                    if (directoryServerUrl.isBlank()) {
                        Text("El servidor aún no está desplegado. Mientras tanto puedes seguir usando los perfiles de demostración.", color = Pink, fontSize = 11.sp)
                    }
                }
            }
        }
        if (visibleRemoteProfiles.isNotEmpty()) {
            item { Text("Personas del directorio", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            items(visibleRemoteProfiles, key = { "directory-" + it.userId }) { remote ->
                val distanceText = remote.approximateDistanceKm?.let { "Aproximadamente $it km" } ?: (remote.city ?: remote.countryCode)
                val cardPerson = SamplePerson(
                    name = remote.displayName,
                    age = remote.age,
                    identity = "Usuario Zetzito",
                    distance = distanceText,
                    initials = remote.displayName.take(1).uppercase(),
                    bio = when (remote.presenceState) {
                        PresenceState.ONLINE -> "En línea ahora · Perfil público"
                        PresenceState.RECENTLY_ACTIVE -> "Activo recientemente · Perfil público"
                        PresenceState.OFFLINE -> "Actividad no disponible"
                    },
                    accent = Color(0xFF7656A8),
                    userId = remote.userId
                )
                Column(Modifier.fillMaxWidth()) {
                    PersonCard(
                        person = cardPerson,
                        isLiked = (remote.userId in likedPeople) || (remote.displayName in likedPeople),
                        onView = { selectedPerson = cardPerson },
                        onLike = { onLike(cardPerson) }
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { reportTarget = remote; reportReason = "HARASSMENT" }) {
                            Text("Denunciar", color = Pink, fontSize = 11.sp)
                        }
                        TextButton(onClick = { onBlock(remote.userId, remote.displayName) }) {
                            Text("Bloquear perfil", color = Pink, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        if (filteredPeople.isEmpty()) {
            item { EmptyState(stringResource(R.string.no_results_title), stringResource(R.string.no_results_message), "⌕") }
        } else {
            items(filteredPeople, key = { it.name }) { person ->
                PersonCard(
                    person = person,
                    isLiked = (person.userId ?: person.name) in likedPeople || person.name in likedPeople,
                    onView = { selectedPerson = person },
                    onLike = { onLike(person) }
                )
            }
        }
        item {
            Text(stringResource(R.string.demo_profiles),
                color = Muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 18.dp))
        }
        if (reportStatus.isNotBlank()) {
            item {
                Text(
                    reportStatus,
                    color = if (reportStatus.startsWith("Denuncia enviada")) Color(0xFF8BD5A5) else Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                )
            }
        }
    }
    if (showFilters) {
        AlertDialog(
            onDismissRequest = { showFilters = false },
            title = { Text(stringResource(R.string.discovery_filters)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.filter_identity), fontWeight = FontWeight.SemiBold)
                    identities.forEach { (key, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { selectedIdentity = key }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selectedIdentity == key, onClick = { selectedIdentity = key })
                            Text(label)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.filter_distance, maxDistance.toInt()), fontWeight = FontWeight.SemiBold)
                    Slider(value = maxDistance, onValueChange = { maxDistance = it }, valueRange = 2f..25f, steps = 22)
                    Text(stringResource(R.string.filter_demo_notice), color = Muted, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { showFilters = false }) { Text(stringResource(R.string.apply_filters)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    selectedIdentity = "all"
                    maxDistance = 25f
                }) { Text(stringResource(R.string.clear_filters)) }
            },
            containerColor = Panel
        )
    }
    reportTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { reportTarget = null },
            title = { Text("Denunciar a ${target.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Selecciona la causa de la denuncia:")
                    listOf(
                        "HARASSMENT" to "Acoso o amenazas",
                        "SPAM" to "Spam",
                        "UNDERAGE" to "Posible menor de edad",
                        "IMPERSONATION" to "Suplantación de identidad",
                        "EXPLICIT_CONTENT" to "Contenido sexual o inapropiado",
                        "OTHER" to "Otro"
                    ).forEach { (code, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { reportReason = code }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = reportReason == code, onClick = { reportReason = code })
                            Text(label, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val client = directoryClient
                    if (client == null) {
                        reportStatus = "No se pudo enviar: configura el servidor HTTPS del directorio."
                        reportTarget = null
                    } else {
                        coroutineScope.launch {
                            reportStatus = "Enviando denuncia…"
                            try {
                                val emailSent = client.submitReport(target.userId, reportReason)
                                reportStatus = if (emailSent) {
                                    "Denuncia enviada. Se notificó al equipo de Zetzito por correo."
                                } else {
                                    "Denuncia recibida y guardada; el correo está pendiente de configuración."
                                }
                            } catch (error: Exception) {
                                reportStatus = "No se pudo enviar la denuncia: ${error.message ?: "error desconocido"}"
                            }
                        }
                        reportTarget = null
                    }
                }) { Text("Enviar denuncia") }
            },
            dismissButton = { TextButton(onClick = { reportTarget = null }) { Text("Cancelar") } },
            containerColor = Panel
        )
    }
    selectedPerson?.let { person ->
        PersonDetailDialog(
            person = person,
            isLiked = (person.userId ?: person.name) in likedPeople || person.name in likedPeople,
            onLike = { onLike(person) },
            onDismiss = { selectedPerson = null }
        )
    }
}

@Composable
private fun PersonCard(
    person: SamplePerson,
    isLiked: Boolean,
    onView: () -> Unit,
    onLike: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column {
            Box(
                Modifier.fillMaxWidth().height(150.dp).background(
                    Brush.linearGradient(listOf(person.accent, Color(0xFF30243E), Color(0xFF201A2B)))
                ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(86.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(person.initials, color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    stringResource(R.string.active),
                    modifier = Modifier.align(Alignment.TopEnd).padding(14.dp)
                        .clip(RoundedCornerShape(50)).background(Color(0xFF26382F))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = Color(0xFFB8F0CE), fontSize = 10.sp, fontWeight = FontWeight.Bold
                )
            }
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.name + ", " + person.age, fontSize = 21.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(person.distance, color = Muted, fontSize = 12.sp)
                }
                Text(person.identity, color = Violet, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text(person.bio, color = Muted, fontSize = 13.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onView, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.view_profile)) }
                    Button(
                        onClick = onLike,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = if (isLiked) Pink else Violet)
                    ) { Text(if (isLiked) stringResource(R.string.liked) else stringResource(R.string.like)) }
                }
            }
        }
    }
}

@Composable
private fun PersonDetailDialog(
    person: SamplePerson,
    isLiked: Boolean,
    onLike: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = Panel)
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(person.accent, Color(0xFF30243E)))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(person.initials, color = Color.White, fontSize = 42.sp, fontWeight = FontWeight.Bold)
                }
                Text("${person.name}, ${person.age}", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(person.identity, color = Violet)
                Text(person.distance, color = Muted, fontSize = 12.sp)
                Divider(color = Color(0xFF51465F))
                Text(stringResource(R.string.about_person), fontWeight = FontWeight.SemiBold)
                Text(person.bio, color = Muted, lineHeight = 20.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.close))
                    }
                    Button(onClick = onLike, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = if (isLiked) Pink else Violet)) {
                        Text(if (isLiked) stringResource(R.string.liked) else stringResource(R.string.like))
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, message: String, symbol: String) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(symbol, fontSize = 48.sp, color = Violet)
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(message, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun LikesScreen(people: List<SamplePerson>, onUnlike: (SamplePerson) -> Unit) {
    if (people.isEmpty()) {
        EmptyState(
            stringResource(R.string.likes_empty_title),
            stringResource(R.string.likes_empty_message),
            "♡"
        )
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(vertical = 20.dp)
        ) {
            item {
                Text(stringResource(R.string.tab_likes), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.likes_saved_notice), color = Muted, fontSize = 12.sp)
            }
            items(people, key = { it.name }) { person ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).clip(CircleShape).background(person.accent), contentAlignment = Alignment.Center) {
                            Text(person.initials, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${person.name}, ${person.age}", fontWeight = FontWeight.Bold)
                            Text(person.identity, color = Muted, fontSize = 12.sp)
                        }
                        TextButton(onClick = { onUnlike(person) }) { Text(stringResource(R.string.remove), color = Pink) }
                    }
                }
            }
        }
    }
}

private data class LocalChatMessage(val text: String, val fromMe: Boolean, val time: Long)
private data class LocalConversation(val person: String, val messages: List<LocalChatMessage>)
private const val CHAT_PREFS = "zetzito_local_chats"
private const val CHAT_DATA_KEY = "conversations_json"

private fun loadLocalChats(context: Context): List<LocalConversation> {
    val legacyPrefs = context.getSharedPreferences(CHAT_PREFS, Context.MODE_PRIVATE)
    val secureStore = EncryptedLocalChatStore(context)
    return try {
        val encryptedRaw = secureStore.read()
        val raw = encryptedRaw ?: (legacyPrefs.getString(CHAT_DATA_KEY, "[]") ?: "[]")
        val array = org.json.JSONArray(raw)
        val conversations = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val data = item.optJSONArray("messages") ?: org.json.JSONArray()
            val messages = (0 until data.length()).mapNotNull { j ->
                val msg = data.optJSONObject(j) ?: return@mapNotNull null
                LocalChatMessage(msg.optString("text"), msg.optBoolean("fromMe"), msg.optLong("time"))
            }
            LocalConversation(item.optString("person"), messages)
        }.filter { it.person.isNotBlank() }
        if (encryptedRaw == null && legacyPrefs.contains(CHAT_DATA_KEY)) {
            secureStore.write(raw)
            legacyPrefs.edit().remove(CHAT_DATA_KEY).apply()
        }
        conversations
    } catch (_: Exception) { emptyList() }
}

private fun saveLocalChats(context: Context, chats: List<LocalConversation>) {
    val array = org.json.JSONArray()
    chats.forEach { chat ->
        val messages = org.json.JSONArray()
        chat.messages.forEach { message ->
            messages.put(org.json.JSONObject().put("text", message.text).put("fromMe", message.fromMe).put("time", message.time))
        }
        array.put(org.json.JSONObject().put("person", chat.person).put("messages", messages))
    }
    EncryptedLocalChatStore(context).write(array.toString())
    context.getSharedPreferences(CHAT_PREFS, Context.MODE_PRIVATE).edit().remove(CHAT_DATA_KEY).apply()
}

@Composable
private fun ChatsScreen(context: Context, blockedPeople: Set<String>, directoryServerUrl: String) {
    var chats by remember { mutableStateOf(loadLocalChats(context)) }
    var selectedPerson by remember { mutableStateOf<String?>(null) }
    var showNewChat by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var remoteDeviceId by remember { mutableStateOf("") }
    var remotePublicKey by remember { mutableStateOf("") }
    var myDeviceId by remember { mutableStateOf("") }
    var myPublicKey by remember { mutableStateOf("") }
    var peerStatus by remember { mutableStateOf("Configura el servidor y los datos del otro dispositivo.") }
    var peerAuthenticated by remember { mutableStateOf(false) }
    var dataChannelOpen by remember { mutableStateOf(false) }
    var pendingIncoming by remember { mutableStateOf(false) }
    var peerCoordinator by remember { mutableStateOf<PeerConnectionCoordinator?>(null) }
    val scope = rememberCoroutineScope()
    val currentChat = chats.firstOrNull { it.person == selectedPerson }
    val signalingUrl = remember(directoryServerUrl) {
        val base = directoryServerUrl.trim().trimEnd('/')
        if (base.startsWith("https://", true)) {
            base.replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "wss://") + "/v1/signaling"
        } else ""
    }

    fun persist(updated: List<LocalConversation>) {
        chats = updated
        saveLocalChats(context, updated)
    }

    LaunchedEffect(Unit) {
        runCatching { DeviceIdentityManager().getOrCreateIdentity() }.onSuccess {
            myDeviceId = it.userId
            myPublicKey = it.publicKeyBase64
        }
    }

    DisposableEffect(peerCoordinator) {
        onDispose { peerCoordinator?.close() }
    }

    LaunchedEffect(blockedPeople, peerCoordinator) {
        peerCoordinator?.enforceBlockList(blockedPeople)
        if (remoteDeviceId in blockedPeople) {
            peerAuthenticated = false
            dataChannelOpen = false
        }
    }

    fun startPeerSession(outgoing: Boolean) {
        val target = remoteDeviceId.trim()
        val targetKey = remotePublicKey.trim()
        val coordinator = runCatching {
            PeerConnectionCoordinator(
                context = context,
                serverUrl = signalingUrl,
                remoteUserId = target,
                remotePublicKeyBase64 = targetKey,
                iceServers = PeerConnectionCoordinator.defaultIceServers(),
                scope = scope,
                listener = object : PeerConnectionCoordinator.Listener {
                    override fun onIncomingConnectionRequest(sessionId: String) {
                        scope.launch { pendingIncoming = true; peerStatus = "Solicitud entrante recibida." }
                    }
                    override fun onConnectionAccepted() {
                        scope.launch { peerStatus = "Solicitud aceptada; negociando conexión segura…" }
                    }
                    override fun onConnectionRejected() {
                        scope.launch { peerStatus = "La otra persona rechazó la conexión." }
                    }
                    override fun onPeerAuthenticated() {
                        scope.launch {
                            peerAuthenticated = true
                            if (chats.none { it.person == target }) persist(chats + LocalConversation(target, emptyList()))
                            selectedPerson = target
                            peerStatus = "Dispositivo verificado; conexión P2P autenticada."
                        }
                    }
                    override fun onPeerConnectionStateChanged(state: PeerConnection.PeerConnectionState) {
                        scope.launch { peerStatus = "WebRTC: ${state.name.lowercase()}" }
                    }
                    override fun onDataChannelStateChanged(state: DataChannel.State) {
                        scope.launch { dataChannelOpen = state == DataChannel.State.OPEN }
                    }
                    override fun onMessageReceived(message: String) {
                        scope.launch {
                            val existing = chats.firstOrNull { it.person == target } ?: LocalConversation(target, emptyList())
                            persist(chats.filterNot { it.person == target } + existing.copy(
                                messages = existing.messages + LocalChatMessage(message, false, System.currentTimeMillis())
                            ))
                            selectedPerson = target
                        }
                    }
                    override fun onPeerDisconnected() {
                        scope.launch { peerAuthenticated = false; dataChannelOpen = false; peerStatus = "La otra persona se desconectó." }
                    }
                    override fun onError(message: String) {
                        scope.launch { peerStatus = "Error: $message" }
                    }
                    override fun onClosed() {
                        scope.launch {
                            peerAuthenticated = false
                            dataChannelOpen = false
                            peerStatus = "Conexión cerrada."
                        }
                    }
                }
            )
        }.getOrElse {
            peerStatus = "Datos del dispositivo inválidos: ${it.message ?: "revisa el ID y la clave pública"}"
            return
        }
        peerCoordinator?.close()
        peerCoordinator = coordinator
        peerAuthenticated = false
        dataChannelOpen = false
        pendingIncoming = false
        scope.launch {
            runCatching {
                if (outgoing) coordinator.startOutgoing() else coordinator.startListening()
            }.onFailure {
                peerStatus = "No se pudo abrir la conexión: ${it.message ?: "error desconocido"}"
                coordinator.close()
            }.onSuccess {
                peerStatus = if (outgoing) "Solicitud enviada. Esperando aceptación…" else "Listo. Esperando una solicitud entrante…"
            }
        }
    }

    if (selectedPerson == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.messages), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Button(onClick = { showNewChat = true }, colors = ButtonDefaults.buttonColors(containerColor = Violet)) { Text("Nuevo chat") }
            }
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Conexión entre dispositivos", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("Comparte tu ID y clave pública. En un teléfono pulsa «Esperar conexión» y en el otro «Conectar ahora». Ambos deben usar el mismo servidor y mantener Zetzito abierto en Chats.", color = Muted, fontSize = 12.sp)
                    Text("Tu ID de dispositivo", color = Violet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    SelectionContainer { Text(if (myDeviceId.isBlank()) "Generando…" else myDeviceId, fontSize = 10.sp) }
                    Text("Tu clave pública", color = Violet, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    SelectionContainer { Text(if (myPublicKey.isBlank()) "Generando…" else myPublicKey, fontSize = 10.sp) }
                    OutlinedTextField(
                        value = remoteDeviceId,
                        onValueChange = { remoteDeviceId = it.trim().lowercase().take(64) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("ID del otro dispositivo (64 caracteres)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = remotePublicKey,
                        onValueChange = { remotePublicKey = it.trim().take(4096) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Clave pública del otro dispositivo") },
                        singleLine = true
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { startPeerSession(outgoing = false) },
                            enabled = signalingUrl.isNotBlank() && myDeviceId.isNotBlank() &&
                                remoteDeviceId.matches(Regex("^[a-f0-9]{64}$")) &&
                                remotePublicKey.isNotBlank() && remoteDeviceId != myDeviceId &&
                                remoteDeviceId !in blockedPeople,
                            modifier = Modifier.weight(1f)
                        ) { Text("Esperar conexión") }
                        Button(
                            onClick = { startPeerSession(outgoing = true) },
                            enabled = signalingUrl.isNotBlank() && myDeviceId.isNotBlank() &&
                                remoteDeviceId.matches(Regex("^[a-f0-9]{64}$")) &&
                                remotePublicKey.isNotBlank() && remoteDeviceId != myDeviceId &&
                                remoteDeviceId !in blockedPeople,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Violet)
                        ) { Text("Conectar ahora") }
                    }
                    Text(peerStatus, color = if (peerAuthenticated) Violet else Muted, fontSize = 12.sp)
                    if (peerAuthenticated) {
                        Text(if (dataChannelOpen) "Canal P2P abierto y ambos dispositivos autenticados." else "Identidad verificada; abriendo canal de datos…",
                            color = if (dataChannelOpen) Violet else Muted, fontSize = 12.sp)
                    }
                    if (directoryServerUrl.isBlank()) {
                        Text("Primero configura la URL HTTPS del directorio en Perfil → Preferencias.", color = Pink, fontSize = 12.sp)
                    }
                    Text("La conexión directa puede fallar en algunas redes sin TURN. El servidor de señalización no guarda los mensajes.", color = Muted, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.chats_local_notice), color = Muted, fontSize = 12.sp)
            if (chats.isEmpty()) {
                Spacer(Modifier.weight(1f))
                EmptyState("Todavía no hay conversaciones", "Espera una conexión, conecta otro dispositivo o inicia un chat de demostración.", "▤")
                Spacer(Modifier.weight(1f))
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 16.dp)) {
                    items(chats.filterNot { it.person in blockedPeople }.sortedByDescending { it.messages.lastOrNull()?.time ?: 0L }, key = { it.person }) { chat ->
                        Card(Modifier.fillMaxWidth().clickable { selectedPerson = chat.person },
                            colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(48.dp).clip(CircleShape).background(Violet), contentAlignment = Alignment.Center) {
                                    Text(if (chat.person.length == 64) "P2P" else chat.person.take(1).uppercase(), color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(if (chat.person.length == 64) "Dispositivo ${chat.person.take(8)}…" else chat.person, fontWeight = FontWeight.Bold)
                                    Text(chat.messages.lastOrNull()?.text ?: "Conversación nueva", color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("›", color = Violet, fontSize = 24.sp)
                            }
                        }
                    }
                }
            }
        }
        if (showNewChat) {
            AlertDialog(onDismissRequest = { showNewChat = false }, title = { Text("Iniciar conversación") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Perfiles de demostración", color = Muted, fontSize = 12.sp)
                        samplePeople.forEach { person ->
                            TextButton(onClick = {
                                if (chats.none { it.person == person.name }) persist(chats + LocalConversation(person.name, emptyList()))
                                selectedPerson = person.name
                                showNewChat = false
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text("${person.name}, ${person.age}", modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showNewChat = false }) { Text("Cerrar") } }, containerColor = Panel)
        }
        if (pendingIncoming) {
            AlertDialog(
                onDismissRequest = { pendingIncoming = false },
                title = { Text("Solicitud de conexión") },
                text = { Text("El dispositivo ${remoteDeviceId.take(8)}… quiere conectarse contigo. ¿Aceptas?") },
                confirmButton = {
                    TextButton(onClick = {
                        pendingIncoming = false
                        scope.launch {
                            runCatching { peerCoordinator?.acceptIncoming() }
                                .onFailure { peerStatus = it.message ?: "No se pudo aceptar la solicitud" }
                        }
                    }) { Text("Aceptar") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pendingIncoming = false
                        scope.launch { runCatching { peerCoordinator?.rejectIncoming() } }
                    }) { Text("Rechazar") }
                },
                containerColor = Panel
            )
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selectedPerson = null; draft = "" }) { Text("‹ Volver") }
                Spacer(Modifier.width(8.dp))
                Text(if (selectedPerson?.length == 64) "Dispositivo ${selectedPerson?.take(8)}…" else selectedPerson ?: "",
                    fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                if (selectedPerson?.matches(Regex("^[a-f0-9]{64}$")) == true) {
                    TextButton(onClick = {
                        scope.launch { runCatching { peerCoordinator?.disconnect() } }
                        peerCoordinator = null
                        peerAuthenticated = false
                        dataChannelOpen = false
                        peerStatus = "Conexión cerrada."
                    }) { Text("Desconectar") }
                }
            }
            Text(
                if (selectedPerson?.matches(Regex("^[a-f0-9]{64}$")) == true)
                    if (peerAuthenticated && dataChannelOpen) "Conexión P2P verificada · historial cifrado local" else peerStatus
                else "Chat de demostración · historial cifrado y guardado solo en este dispositivo",
                color = Muted, fontSize = 10.sp, modifier = Modifier.fillMaxWidth().padding(10.dp)
            )
            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                items(currentChat?.messages ?: emptyList()) { message ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.fromMe) Arrangement.End else Arrangement.Start) {
                        Box(Modifier.widthIn(max = 290.dp).clip(RoundedCornerShape(16.dp))
                            .background(if (message.fromMe) Color(0xFF493568) else Panel).padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(message.text, color = Color.White)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(Panel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = draft, onValueChange = { draft = it.take(8192) }, modifier = Modifier.weight(1f),
                    placeholder = { Text("Escribe un mensaje…") }, maxLines = 4, shape = RoundedCornerShape(22.dp))
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val body = draft.trim()
                    val target = selectedPerson
                    if (body.isNotEmpty() && body.length <= 8192 && target != null && target !in blockedPeople) {
                        val isRemoteDevice = target.matches(Regex("^[a-f0-9]{64}$"))
                        val sent = if (isRemoteDevice) peerCoordinator?.sendMessage(body) == true else true
                        if (sent) {
                            val existing = chats.firstOrNull { it.person == target } ?: LocalConversation(target, emptyList())
                            val updated = existing.copy(messages = existing.messages + LocalChatMessage(body, true, System.currentTimeMillis()))
                            persist(chats.filterNot { it.person == target } + updated)
                            draft = ""
                        } else {
                            peerStatus = "El canal P2P no está abierto o el dispositivo no está autenticado."
                        }
                    }
                }, enabled = draft.isNotBlank() && draft.length <= 8192 && selectedPerson !in blockedPeople &&
                    (selectedPerson?.matches(Regex("^[a-f0-9]{64}$")) != true || (peerAuthenticated && dataChannelOpen)),
                    colors = ButtonDefaults.buttonColors(containerColor = Violet)) { Text("Enviar") }
            }
        }
    }
}
@Composable
private fun PrivacyScreen(
    blockedPeople: Set<String>,
    profileVisible: Boolean,
    allowMessages: Boolean,
    showDistance: Boolean,
    onBack: () -> Unit,
    onProfileVisibleChange: (Boolean) -> Unit,
    onAllowMessagesChange: (Boolean) -> Unit,
    onShowDistanceChange: (Boolean) -> Unit,
    onBlock: (String) -> Unit,
    onUnblock: (String) -> Unit,
    onReport: (String, String) -> Unit
) {
    var selectedReportPerson by remember { mutableStateOf<String?>(null) }
    var reportReason by remember { mutableStateOf("Contenido inapropiado") }
    var selectedBlockPerson by remember { mutableStateOf("Alex") }
    val reportReasons = listOf("Contenido inapropiado", "Acoso o amenazas", "Suplantación de identidad", "Perfil falso", "Otro")
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Volver") }
            Spacer(Modifier.width(8.dp))
            Text("Privacidad y seguridad", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text("Controla tu privacidad", color = Violet, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Estos ajustes se guardan localmente en este teléfono. Su aplicación a otros usuarios requiere conectar el sistema de cuentas y presencia.", color = Muted, fontSize = 12.sp)
            }
            item {
                PrivacySwitchCard("Perfil visible", "Desactívalo para ocultar tu perfil cuando exista el descubrimiento conectado.", profileVisible, onProfileVisibleChange)
                PrivacySwitchCard("Permitir mensajes", "Control para futuras solicitudes de conversación.", allowMessages, onAllowMessagesChange)
                PrivacySwitchCard("Mostrar distancia", "Desactivado por defecto para reducir la exposición de tu ubicación.", showDistance, onShowDistanceChange)
            }
            item {
                Text("Bloquear perfil de demostración", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("Los perfiles bloqueados se ocultan de Descubrir y Likes en esta versión.", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { expanded = true }) { Text(selectedBlockPerson) }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            samplePeople.forEach { person ->
                                DropdownMenuItem(text = { Text(person.name) }, onClick = { selectedBlockPerson = person.name; expanded = false })
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onBlock(selectedBlockPerson) }, enabled = selectedBlockPerson !in blockedPeople,
                        colors = ButtonDefaults.buttonColors(containerColor = Pink)) { Text("Bloquear") }
                }
            }
            item {
                Text("Perfiles bloqueados", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                if (blockedPeople.isEmpty()) {
                    Text("Todavía no has bloqueado perfiles.", color = Muted, fontSize = 12.sp)
                } else {
                    blockedPeople.sorted().forEach { person ->
                        Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(person, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { onUnblock(person) }) { Text("Desbloquear", color = Violet) }
                        }
                    }
                }
            }
            item {
                Divider(color = Color(0xFF51465F))
                Text("Denunciar perfil", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("Para denunciar usuarios reales, abre su perfil en Descubrir y pulsa Denunciar. Los perfiles de demostración solo generan registros locales.", color = Muted, fontSize = 12.sp)
                samplePeople.forEach { person ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(person.name, modifier = Modifier.weight(1f))
                        TextButton(onClick = { selectedReportPerson = person.name }) { Text("Denunciar", color = Pink) }
                    }
                }
            }
            item {
                Text("Consejos de seguridad", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("• No compartas contraseñas ni datos bancarios.\n• Comparte tu ubicación exacta solo si es necesario.\n• Recuerda que una persona puede guardar archivos que reciba.\n• Bloquear en esta versión solo afecta los datos locales.", color = Muted, fontSize = 12.sp, lineHeight = 19.sp)
            }
        }
    }
    selectedReportPerson?.let { person ->
        AlertDialog(
            onDismissRequest = { selectedReportPerson = null },
            title = { Text("Denunciar a $person") },
            text = {
                Column {
                    Text("Selecciona el motivo:")
                    reportReasons.forEach { reason ->
                        Row(Modifier.fillMaxWidth().clickable { reportReason = reason }.padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = reportReason == reason, onClick = { reportReason = reason })
                            Text(reason, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onReport(person, reportReason); selectedReportPerson = null }) { Text("Guardar denuncia") }
            },
            dismissButton = { TextButton(onClick = { selectedReportPerson = null }) { Text("Cancelar") } },
            containerColor = Panel
        )
    }
}

@Composable
private fun PrivacySwitchCard(title: String, description: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(description, color = Muted, fontSize = 11.sp)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun ProfileScreen(
    profile: UserProfile,
    onEdit: () -> Unit,
    onAlbums: () -> Unit,
    onPreferences: () -> Unit,
    onPrivacy: () -> Unit,
    showAdministration: Boolean,
    onAdministration: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(30.dp))
        Box(
            Modifier.size(104.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(Violet, Pink))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (profile.name.isBlank()) "Z" else profile.name.trim().take(1).uppercase(),
                fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Ink
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            if (profile.name.isBlank()) stringResource(R.string.your_profile) else profile.name,
            fontSize = 26.sp, fontWeight = FontWeight.Bold
        )
        if (profile.age.isNotBlank()) {
            Text(stringResource(R.string.age_years, profile.age), color = Muted, fontSize = 14.sp)
        }
        Text(stringResource(R.string.profile_intro), color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        if (profile.identity.isNotBlank()) Text(profile.identity, color = Violet)
        if (profile.orientation.isNotBlank()) Text(profile.orientation, color = Muted, fontSize = 13.sp)
        if (profile.city.isNotBlank()) Text(profile.city, color = Muted, fontSize = 13.sp)
        if (profile.bio.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(profile.bio, color = Color.White, fontSize = 14.sp)
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onEdit,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Violet)
        ) { Text(stringResource(R.string.edit_my_info)) }
        Spacer(Modifier.height(12.dp))
        ProfileOption(stringResource(R.string.my_albums_title), stringResource(R.string.manage_shared_photos), onClick = onAlbums)
        ProfileOption(stringResource(R.string.privacy_security), stringResource(R.string.control_content_visibility), onClick = onPrivacy)
        ProfileOption(stringResource(R.string.preferences), stringResource(R.string.discovery_notifications), onClick = onPreferences)
        if (showAdministration) {
            ProfileOption("Administración", "Revisar denuncias y moderar la comunidad", onClick = onAdministration)
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.profile_local_notice),
            color = Muted, fontSize = 11.sp)
        Text("Zetzito · Versión 0.1.0", color = Muted, fontSize = 11.sp)
    }
}


@Composable
private fun AdministrationScreen(directoryServerUrl: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reports by remember { mutableStateOf<List<org.json.JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Cargando denuncias…") }
    var selectedFilter by remember { mutableStateOf("PENDING") }
    var isOwner by remember { mutableStateOf(false) }
    var moderators by remember { mutableStateOf<List<org.json.JSONObject>>(emptyList()) }
    var activeSanctions by remember { mutableStateOf<List<org.json.JSONObject>>(emptyList()) }
    var inviteCode by remember { mutableStateOf("") }
    var staffStatus by remember { mutableStateOf("") }

    fun refreshStaff() {
        scope.launch {
            val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull() ?: return@launch
            try {
                isOwner = client.checkOwnerAccess()
                if (isOwner) moderators = client.fetchModerators()
                activeSanctions = client.fetchActiveSanctions()
            } finally {
                client.close()
            }
        }
    }

    fun refresh() {
        scope.launch {
            loading = true
            status = "Consultando el servidor…"
            val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
            if (client == null) {
                status = "No se pudo crear la conexión segura."
                loading = false
                return@launch
            }
            try {
                reports = client.fetchModerationReports(selectedFilter)
                status = if (reports.isEmpty()) "No hay denuncias en esta categoría." else "${reports.size} denuncia(s)"
            } catch (error: Exception) {
                status = "Error al consultar: ${error.message ?: "acceso no disponible"}"
            } finally {
                client.close()
                loading = false
            }
        }
    }

    LaunchedEffect(directoryServerUrl, selectedFilter) {
        refresh()
        refreshStaff()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Volver") }
            Spacer(Modifier.width(8.dp))
            Text("Administración", fontSize = 23.sp, fontWeight = FontWeight.Bold)
        }
        Text("Panel privado de moderación", color = Violet, fontWeight = FontWeight.SemiBold)
        Text("Las decisiones quedan registradas en el servidor y asociadas a tu identidad de administrador.", color = Muted, fontSize = 12.sp)
        if (isOwner) {
            Spacer(Modifier.height(14.dp))
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Equipo de moderación", fontWeight = FontWeight.Bold)
                    Text("Solo tú, como propietario, puedes invitar o retirar moderadores. Ellos podrán revisar denuncias, pero no administrar al equipo.", color = Muted, fontSize = 12.sp)
                    Button(
                        onClick = {
                            scope.launch {
                                val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                                if (client != null) {
                                    try {
                                        val created = client.createModeratorInvite()
                                        inviteCode = created.first
                                        staffStatus = "Invitación válida durante 24 horas. Compártela en privado y una sola vez."
                                    } catch (error: Exception) {
                                        staffStatus = "No se pudo crear la invitación: ${error.message}"
                                    } finally { client.close() }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Violet)
                    ) { Text("Crear invitación") }
                    if (inviteCode.isNotBlank()) {
                        Text("Código de invitación", color = Muted, fontSize = 11.sp)
                        SelectionContainer { Text(inviteCode, fontWeight = FontWeight.Bold) }
                    }
                    if (staffStatus.isNotBlank()) Text(staffStatus, color = Muted, fontSize = 11.sp)
                    Text("Moderadores autorizados: ${moderators.size}", fontWeight = FontWeight.SemiBold)
                    moderators.forEach { moderator ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(moderator.optString("userId").take(16) + "…", fontSize = 12.sp)
                                Text("Moderador · desde ${moderator.optLong("addedAt")}", color = Muted, fontSize = 10.sp)
                            }
                            TextButton(onClick = {
                                val userId = moderator.optString("userId")
                                scope.launch {
                                    val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                                    if (client != null) {
                                        try {
                                            client.revokeModerator(userId)
                                            moderators = moderators.filterNot { it.optString("userId") == userId }
                                            staffStatus = "Permisos de moderador revocados."
                                        } catch (error: Exception) {
                                            staffStatus = "No se pudo revocar: ${error.message}"
                                        } finally { client.close() }
                                    }
                                }
                            }) { Text("Revocar") }
                        }
                    }
                }
            }
        }
        if (activeSanctions.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Sanciones activas", fontWeight = FontWeight.Bold)
                    activeSanctions.forEach { sanction ->
                        val targetId = sanction.optString("targetUserId")
                        val sanctionType = sanction.optString("type")
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                when (sanctionType) {
                                    "BAN" -> "Expulsión permanente"
                                    "SUSPENSION" -> "Suspensión temporal"
                                    else -> "Advertencia"
                                },
                                fontWeight = FontWeight.SemiBold
                            )
                            Text("Usuario: ${targetId.take(16)}…", color = Muted, fontSize = 11.sp)
                            Text(sanction.optString("reason"), color = Muted, fontSize = 11.sp)
                            if (sanction.has("expiresAt")) Text("Vence: ${sanction.optLong("expiresAt")}", color = Muted, fontSize = 10.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = {
                                    scope.launch {
                                        val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull() ?: return@launch
                                        try {
                                            client.liftSanction(targetId)
                                            activeSanctions = activeSanctions.filterNot { it.optString("targetUserId") == targetId }
                                            staffStatus = "Sanción retirada. El usuario podrá volver a conectarse."
                                        } catch (error: Exception) {
                                            staffStatus = "No se pudo retirar la sanción: ${error.message}"
                                        } finally { client.close() }
                                    }
                                }) { Text("Levantar sanción", color = Pink) }
                            }
                        }
                        Divider(color = Muted.copy(alpha = 0.2f))
                    }
                }
            }
        }
        if (staffStatus.isNotBlank()) Text(staffStatus, color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("PENDING" to "Pendientes", "REVIEWED" to "Revisadas").forEach { (key, label) ->
                    FilterChip(selected = selectedFilter == key, onClick = { selectedFilter = key }, label = { Text(label, fontSize = 11.sp) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("DISMISSED" to "Descartadas", "ALL" to "Todas").forEach { (key, label) ->
                    FilterChip(selected = selectedFilter == key, onClick = { selectedFilter = key }, label = { Text(label, fontSize = 11.sp) })
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(status, color = Muted, fontSize = 12.sp)
            TextButton(onClick = { refresh() }, enabled = !loading) { Text("Actualizar") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(reports, key = { it.optString("reportId") }) { report ->
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Motivo: ${report.optString("reason", "OTHER")}", fontWeight = FontWeight.Bold)
                        Text("Folio: ${report.optString("reportId")}", color = Muted, fontSize = 10.sp)
                        Text("Perfil: ${report.optString("targetUserId").take(12)}…", color = Muted, fontSize = 11.sp)
                        Text("Reportó: ${report.optString("reporterUserId").take(12)}…", color = Muted, fontSize = 11.sp)
                        Text("Fecha: ${report.optLong("submittedAt")}", color = Muted, fontSize = 11.sp)
                        val details = report.optString("details")
                        if (details.isNotBlank()) Text("Detalles: $details", fontSize = 12.sp)
                        Text("Estado: ${report.optString("status", "PENDING")}", color = Violet, fontSize = 12.sp)
                        if (report.optString("status", "PENDING") == "PENDING") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        scope.launch {
                                            val actionClient = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                                            if (actionClient != null) {
                                                runCatching { actionClient.reviewModerationReport(report.optString("reportId"), "REVIEWED") }
                                                    .onSuccess { refresh() }
                                                    .onFailure { status = "No se pudo guardar: ${it.message}" }
                                                actionClient.close()
                                            }
                                        }
                                    }, colors = ButtonDefaults.buttonColors(containerColor = Violet)) { Text("Revisada") }
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            val actionClient = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull()
                                            if (actionClient != null) {
                                                runCatching { actionClient.reviewModerationReport(report.optString("reportId"), "DISMISSED") }
                                                    .onSuccess { refresh() }
                                                    .onFailure { status = "No se pudo descartar: ${it.message}" }
                                                actionClient.close()
                                            }
                                        }
                                    }) { Text("Descartar") }
                                }
                                Text("Acciones de moderación", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull() ?: return@launch
                                            try {
                                                client.applySanction(report.optString("targetUserId"), "WARNING", "Advertencia por denuncia ${report.optString("reportId")}: ${report.optString("reason")}", reportId = report.optString("reportId"))
                                                client.reviewModerationReport(report.optString("reportId"), "REVIEWED", "Se emitió una advertencia.")
                                                staffStatus = "Advertencia registrada."
                                                refreshStaff()
                                            } catch (error: Exception) { status = "No se pudo advertir: ${error.message}" }
                                            finally { client.close() }
                                        }
                                    }) { Text("Advertir", fontSize = 11.sp) }
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull() ?: return@launch
                                            try {
                                                client.applySanction(report.optString("targetUserId"), "SUSPENSION", "Suspensión por denuncia ${report.optString("reportId")}: ${report.optString("reason")}", 24, report.optString("reportId"))
                                                client.reviewModerationReport(report.optString("reportId"), "REVIEWED", "Se aplicó una suspensión de 24 horas.")
                                                staffStatus = "Suspensión de 24 horas aplicada."
                                                refreshStaff()
                                            } catch (error: Exception) { status = "No se pudo suspender: ${error.message}" }
                                            finally { client.close() }
                                        }
                                    }) { Text("Suspender 24 h", fontSize = 11.sp) }
                                }
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val client = runCatching { GlobalDirectoryClient(directoryServerUrl) }.getOrNull() ?: return@launch
                                        try {
                                            client.applySanction(report.optString("targetUserId"), "BAN", "Expulsión permanente por denuncia ${report.optString("reportId")}: ${report.optString("reason")}", reportId = report.optString("reportId"))
                                            client.reviewModerationReport(report.optString("reportId"), "REVIEWED", "Se aplicó una expulsión permanente.")
                                            staffStatus = "Expulsión permanente aplicada."
                                            refreshStaff()
                                        } catch (error: Exception) { status = "No se pudo expulsar: ${error.message}" }
                                        finally { client.close() }
                                    }
                                }, modifier = Modifier.fillMaxWidth()) { Text("Expulsar permanentemente") }
                            }
                        } else {
                            Text("Moderador: ${report.optString("moderatorUserId").take(12)}…", color = Muted, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferencesScreen(
    onBack: () -> Unit,
    lastActive: Long,
    directoryServerUrl: String,
    onDirectoryServerUrlChange: (String) -> Unit,
    onDirectoryOptOut: () -> Unit,
    showActivityStatus: Boolean,
    notifyLikes: Boolean,
    notifyMessages: Boolean,
    onShowActivityChange: (Boolean) -> Unit,
    onNotifyLikesChange: (Boolean) -> Unit,
    onNotifyMessagesChange: (Boolean) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val identityManager = remember { DeviceIdentityManager() }
    val localDiscovery = remember { NsdLocalDiscoveryDataSource(context) }
    val coroutineScope = rememberCoroutineScope()
    var localPeers by remember { mutableStateOf<List<PublicDiscoveryProfile>>(emptyList()) }
    var localDiscoveryStatus by remember { mutableStateOf("El descubrimiento local está apagado hasta que lo inicies.") }
    var deviceIdentity by remember { mutableStateOf<DeviceIdentityManager.Identity?>(null) }
    var identityStatus by remember { mutableStateOf("La identidad se crea y permanece en este teléfono.") }
    val directoryPrefs = remember { context.getSharedPreferences("zetzito_directory", Context.MODE_PRIVATE) }
    var publishCountry by remember { mutableStateOf(directoryPrefs.getBoolean("publish_country", false)) }
    var publishNearby by remember { mutableStateOf(directoryPrefs.getBoolean("publish_nearby", false)) }
    var directoryPublishStatus by remember { mutableStateOf("Tu perfil no se publica hasta que actives una opción y pulses Publicar.") }
    var moderatorInviteDraft by remember { mutableStateOf("") }
    var moderatorInviteStatus by remember { mutableStateOf("") }
    val directoryLocationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        directoryPublishStatus = if (granted) "Permiso de ubicación aproximada concedido. Pulsa Publicar mi perfil otra vez." else "No se concedió ubicación; puedes publicar solo por país."
    }
    DisposableEffect(localDiscovery) {
        onDispose { localDiscovery.close() }
    }
    val currentTag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
    val selectedTag = currentTag
    val languages = listOf(
        "" to stringResource(R.string.language_system_default),
        "es" to stringResource(R.string.language_spanish),
        "en" to stringResource(R.string.language_english),
        "fr" to stringResource(R.string.language_french),
        "pt" to stringResource(R.string.language_portuguese),
        "de" to stringResource(R.string.language_german),
        "it" to stringResource(R.string.language_italian)
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.preferences), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.language_title), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.language_description), color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        languages.forEach { (tag, label) ->
            val isSelected = if (tag.isEmpty()) currentTag.isBlank() else selectedTag.startsWith(tag)
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable {
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                },
                colors = CardDefaults.cardColors(containerColor = if (isSelected) Color(0xFF332747) else Panel),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.weight(1f), fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal)
                    if (isSelected) Text("✓", color = Violet, fontSize = 18.sp)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.language_restart_note), color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(24.dp))
        HorizontalDivider(color = Panel)
        Spacer(Modifier.height(18.dp))
        Text("Directorio global", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text("Dirección HTTPS del servidor de descubrimiento. El servicio todavía es experimental y no está desplegado públicamente.", color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        var directoryUrlDraft by remember(directoryServerUrl) { mutableStateOf(directoryServerUrl) }
        OutlinedTextField(
            value = directoryUrlDraft,
            onValueChange = { directoryUrlDraft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("URL HTTPS del directorio") },
            placeholder = { Text("https://directorio.tudominio.com") }
        )
        Button(
            onClick = {
                onDirectoryServerUrlChange(directoryUrlDraft.trim())
                localDiscoveryStatus = if (directoryUrlDraft.isBlank() || directoryUrlDraft.startsWith("https://", true)) {
                    "Dirección del directorio guardada en este teléfono."
                } else {
                    "La dirección se guardó, pero debe comenzar con https:// para poder conectarse."
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Violet)
        ) { Text("Guardar dirección") }
        Text("No introduzcas una URL hasta que el servidor oficial de Zetzito esté desplegado y verificado. Nunca se aceptan conexiones HTTP sin cifrar.", color = Muted, fontSize = 11.sp)
        if (directoryServerUrl.startsWith("https://", true)) {
            Spacer(Modifier.height(10.dp))
            Text("Invitación de moderador", fontWeight = FontWeight.SemiBold)
            Text("Si el propietario de Zetzito te compartió un código, introdúcelo aquí para aceptar el rol de moderador en este dispositivo.", color = Muted, fontSize = 11.sp)
            OutlinedTextField(
                value = moderatorInviteDraft,
                onValueChange = { moderatorInviteDraft = it.trim() },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Código de invitación") }
            )
            Button(
                onClick = {
                    coroutineScope.launch {
                        val client = runCatching { GlobalDirectoryClient(directoryServerUrl, identityManager) }.getOrNull()
                        if (client != null) {
                            try {
                                client.acceptModeratorInvite(moderatorInviteDraft)
                                moderatorInviteDraft = ""
                                moderatorInviteStatus = "¡Listo! Este dispositivo ya tiene permisos de moderador. Vuelve a Perfil para actualizar el acceso."
                            } catch (error: Exception) {
                                moderatorInviteStatus = "No se pudo aceptar la invitación: ${error.message}"
                            } finally { client.close() }
                        }
                    }
                },
                enabled = moderatorInviteDraft.length in 20..80,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Violet)
            ) { Text("Aceptar invitación") }
            if (moderatorInviteStatus.isNotBlank()) Text(moderatorInviteStatus, color = Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.height(12.dp))
        PrivacySwitchCard(
            "Aparecer en mi país",
            "Permite que otros usuarios encuentren tu ficha pública por país.",
            publishCountry
        ) {
            publishCountry = it
            directoryPrefs.edit().putBoolean("publish_country", it).apply()
            onDirectoryOptOut()
        }
        PrivacySwitchCard(
            "Aparecer cerca de mí",
            "Comparte una celda geográfica aproximada, nunca tus coordenadas exactas.",
            publishNearby
        ) {
            publishNearby = it
            directoryPrefs.edit().putBoolean("publish_nearby", it).apply()
            onDirectoryOptOut()
        }
        Text("Cuando cambies cualquiera de estas opciones, se retira la ficha anterior por privacidad. Pulsa Publicar mi perfil para aplicar la nueva configuración.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        Button(
            onClick = {
                if (publishNearby && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    directoryLocationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                } else {
                    coroutineScope.launch {
                        var client: GlobalDirectoryClient? = null
                        try {
                            val saved = loadProfile(context)
                            val age = saved.age.toIntOrNull()
                            val privacy = context.getSharedPreferences("zetzito_privacy", Context.MODE_PRIVATE)
                            val activitySettings = context.getSharedPreferences(ACTIVITY_PREFS, Context.MODE_PRIVATE)
                            if (!directoryServerUrl.startsWith("https://", true)) {
                                directoryPublishStatus = "Primero configura una URL HTTPS válida del directorio."
                            } else if (!privacy.getBoolean("profile_visible", true) || !activitySettings.getBoolean("show_activity", true)) {
                                directoryPublishStatus = "Activa la visibilidad del perfil y mostrar mi actividad antes de publicar."
                            } else if (saved.name.isBlank() || age == null || age !in 18..99) {
                                directoryPublishStatus = "Completa tu nombre y una edad válida de 18 años o más en Editar perfil."
                            } else if (!publishCountry && !publishNearby) {
                                directoryPublishStatus = "Activa al menos una opción de visibilidad para publicar."
                            } else {
                                val identity = identityManager.getOrCreateIdentity()
                                val country = java.util.Locale.getDefault().country.uppercase(java.util.Locale.ROOT).ifBlank { "MX" }
                                val location = if (publishNearby && ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                                    val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                                    listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER).firstNotNullOfOrNull { provider ->
                                        runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let { it.latitude to it.longitude }
                                    }
                                } else null
                                if (publishNearby && location == null && !publishCountry) {
                                    directoryPublishStatus = "No se encontró ubicación aproximada. Activa la visibilidad por país o concede ubicación aproximada e inténtalo de nuevo."
                                } else {
                                    val publicProfile = PublicDiscoveryProfile(
                                        userId = identity.userId,
                                        displayName = saved.name.take(40),
                                        age = age,
                                        city = saved.city.takeIf { it.isNotBlank() }?.take(80),
                                        countryCode = country,
                                        approximateDistanceKm = null,
                                        lastActiveAtEpochMillis = System.currentTimeMillis(),
                                        presenceState = PresenceState.RECENTLY_ACTIVE,
                                        publicKeyBase64 = identity.publicKeyBase64
                                    )
                                    client = GlobalDirectoryClient(directoryServerUrl, identityManager)
                                    client.publishProfile(
                                        profile = publicProfile,
                                        showNearby = publishNearby && location != null,
                                        showCountry = publishCountry,
                                        latitude = location?.first,
                                        longitude = location?.second
                                    )
                                    directoryPublishStatus = if (publishNearby && location == null) {
                                        "Perfil publicado con visibilidad por país. La búsqueda cercana quedó apagada porque no se encontró ubicación aproximada."
                                    } else "Tu perfil público quedó registrado en el directorio."
                                }
                            }
                        } catch (error: Exception) {
                            directoryPublishStatus = "No se pudo publicar: " + (error.message ?: "error desconocido")
                        } finally {
                            client?.close()
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = directoryServerUrl.startsWith("https://", true),
            colors = ButtonDefaults.buttonColors(containerColor = Violet)
        ) { Text("Publicar mi perfil") }
        Text(directoryPublishStatus, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(12.dp))
        Text("Identidad de este dispositivo", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Zetzito usa una clave criptográfica guardada en Android Keystore. La clave privada no se comparte ni sale del teléfono.",
            color = Muted, fontSize = 12.sp
        )
        Button(
            onClick = {
                try {
                    val identity = identityManager.getOrCreateIdentity()
                    val challenge = ("zetzito-local-check:" + System.currentTimeMillis()).toByteArray(Charsets.UTF_8)
                    val signature = identityManager.sign(challenge)
                    val valid = DeviceIdentityManager.verify(identity.publicKeyBase64, challenge, signature)
                    deviceIdentity = identity
                    identityStatus = if (valid) {
                        "Prueba correcta: la firma se generó y verificó en este teléfono."
                    } else {
                        "No se pudo verificar la firma. Vuelve a intentarlo."
                    }
                } catch (error: Exception) {
                    identityStatus = "No se pudo crear la identidad: " + (error.message ?: "error desconocido")
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Violet)
        ) { Text("Crear y probar identidad") }
        deviceIdentity?.let { identity ->
            Text("ID del dispositivo", color = Muted, fontSize = 11.sp)
            Text(identity.userId, color = Color.White, fontSize = 11.sp)
        }
        Text(identityStatus, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        Text(
            "Este ID identifica esta instalación, no una cuenta personal. No se publica ni se envía a ningún servidor en esta etapa.",
            color = Muted, fontSize = 11.sp, lineHeight = 16.sp
        )
        Spacer(Modifier.height(20.dp))
        HorizontalDivider(color = Panel)
        Spacer(Modifier.height(18.dp))
        Text("Prueba entre teléfonos (misma Wi-Fi)", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Anuncia una ficha pública básica para que otro Zetzito en la misma red pueda encontrar este dispositivo. No comparte álbumes ni conversaciones.",
            color = Muted, fontSize = 12.sp, lineHeight = 17.sp
        )
        Button(
            onClick = {
                coroutineScope.launch {
                    try {
                        val saved = loadProfile(context)
                        val age = saved.age.toIntOrNull()
                        val privacy = context.getSharedPreferences("zetzito_privacy", Context.MODE_PRIVATE)
                        val activitySettings = context.getSharedPreferences(ACTIVITY_PREFS, Context.MODE_PRIVATE)
                        val profileIsVisible = privacy.getBoolean("profile_visible", true)
                        val activityIsVisible = activitySettings.getBoolean("show_activity", true)
                        if (!profileIsVisible) {
                            localDiscoveryStatus = "Tu perfil está oculto. Activa la visibilidad del perfil en Privacidad y seguridad para anunciarte."
                        } else if (!activityIsVisible) {
                            localDiscoveryStatus = "Tienes desactivado mostrar tu actividad. Actívalo en Preferencias para usar este descubrimiento de prueba."
                        } else if (saved.name.isBlank() || age == null || age < 18) {
                            localDiscoveryStatus = "Completa tu nombre y confirma una edad de 18 años o más en Editar perfil antes de anunciarte."
                        } else {
                            val identity = identityManager.getOrCreateIdentity()
                            val country = java.util.Locale.getDefault().country.uppercase(java.util.Locale.ROOT).ifBlank { "MX" }
                            val publicProfile = PublicDiscoveryProfile(
                                userId = identity.userId,
                                displayName = saved.name.take(48),
                                age = age,
                                city = saved.city.takeIf { it.isNotBlank() }?.take(48),
                                countryCode = country,
                                approximateDistanceKm = null,
                                lastActiveAtEpochMillis = System.currentTimeMillis(),
                                presenceState = PresenceState.RECENTLY_ACTIVE,
                                publicKeyBase64 = identity.publicKeyBase64
                            )
                            localDiscovery.publishOnLocalNetwork(publicProfile)
                            localDiscoveryStatus = "Tu dispositivo está anunciándose en esta red Wi-Fi."
                        }
                    } catch (error: Exception) {
                        localDiscoveryStatus = "No se pudo anunciar el dispositivo: " + (error.message ?: "error desconocido")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Violet)
        ) { Text("Anunciar mi dispositivo") }
        OutlinedButton(
            onClick = {
                coroutineScope.launch {
                    localDiscoveryStatus = "Buscando otros dispositivos Zetzito en esta Wi-Fi…"
                    try {
                        val ownId = identityManager.getOrCreateIdentity().userId
                        localPeers = localDiscovery.discoverOnLocalNetwork(30).filterNot { it.userId == ownId }
                        localDiscoveryStatus = if (localPeers.isEmpty()) {
                            "No encontramos otros dispositivos. Comprueba que ambos estén en la misma Wi-Fi y anunciándose."
                        } else {
                            "Encontramos " + localPeers.size + " dispositivo(s) Zetzito."
                        }
                    } catch (error: Exception) {
                        localDiscoveryStatus = "Falló la búsqueda local: " + (error.message ?: "error desconocido")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Buscar dispositivos cercanos") }
        OutlinedButton(
            onClick = {
                coroutineScope.launch {
                    try {
                        val identity = identityManager.getOrCreateIdentity()
                        localDiscovery.stopPublishing(identity.userId)
                        localDiscoveryStatus = "Dejaste de anunciar este dispositivo."
                    } catch (error: Exception) {
                        localDiscoveryStatus = "No se pudo detener el anuncio: " + (error.message ?: "error desconocido")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Dejar de anunciarme") }
        Text(localDiscoveryStatus, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
        localPeers.forEach { peer ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Panel),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(peer.displayName + ", " + peer.age, fontWeight = FontWeight.SemiBold)
                    Text(peer.city ?: peer.countryCode, color = Muted, fontSize = 12.sp)
                    Text("ID: " + peer.userId.take(16) + "…", color = Muted, fontSize = 10.sp)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        HorizontalDivider(color = Panel)
        Spacer(Modifier.height(18.dp))
        Text("Actividad", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(
            if (lastActive > 0L) "Última actividad registrada: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(lastActive))
            else "Todavía no hay actividad registrada.",
            color = Muted, fontSize = 12.sp
        )
        Text("Este registro se guarda únicamente en tu teléfono. Todavía no se comparte con otros usuarios.", color = Muted, fontSize = 11.sp)
        PrivacySwitchCard("Mostrar mi actividad", "Preferencia para mostrar cuándo estuviste activo al conectar el descubrimiento.", showActivityStatus, onShowActivityChange)
        Spacer(Modifier.height(12.dp))
        Text("Notificaciones", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text("Configura qué avisos te gustaría recibir cuando estén disponibles las conexiones reales.", color = Muted, fontSize = 12.sp)
        PrivacySwitchCard("Likes", "Avisos cuando alguien indique que le gustas.", notifyLikes, onNotifyLikesChange)
        PrivacySwitchCard("Mensajes", "Avisos cuando recibas un mensaje nuevo.", notifyMessages, onNotifyMessagesChange)
        Text("Estos interruptores guardan tus preferencias; las notificaciones reales y los avisos en segundo plano todavía no están conectados.", color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun EditProfileScreen(
    initialProfile: UserProfile,
    onCancel: () -> Unit,
    onSave: (UserProfile) -> Unit
) {
    var name by remember(initialProfile) { mutableStateOf(initialProfile.name) }
    var age by remember(initialProfile) { mutableStateOf(initialProfile.age) }
    var identity by remember(initialProfile) { mutableStateOf(initialProfile.identity) }
    var orientation by remember(initialProfile) { mutableStateOf(initialProfile.orientation) }
    var city by remember(initialProfile) { mutableStateOf(initialProfile.city) }
    var bio by remember(initialProfile) { mutableStateOf(initialProfile.bio) }
    var error by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            Text(stringResource(R.string.edit_profile), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(64.dp))
        }
        HorizontalDivider(color = Panel)
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
            contentPadding = PaddingValues(vertical = 18.dp)
        ) {
            item {
                Text(stringResource(R.string.profile_prompt),
                    color = Muted, fontSize = 13.sp)
            }
            item {
                ProfileTextField(stringResource(R.string.display_name), name, { name = it },
                    placeholder = stringResource(R.string.name_hint))
            }
            item {
                ProfileTextField(stringResource(R.string.age), age, { age = it.filter(Char::isDigit).take(3) },
                    placeholder = stringResource(R.string.age_hint),
                    keyboardType = KeyboardType.Number)
            }
            item {
                ProfileTextField(stringResource(R.string.gender_identity), identity, { identity = it },
                    placeholder = stringResource(R.string.identity_hint))
            }
            item {
                ProfileTextField(stringResource(R.string.orientation), orientation, { orientation = it },
                    placeholder = stringResource(R.string.orientation_hint))
            }
            item {
                ProfileTextField(stringResource(R.string.city_area), city, { city = it },
                    placeholder = stringResource(R.string.city_hint))
            }
            item {
                ProfileTextField(stringResource(R.string.bio), bio, { bio = it },
                    placeholder = stringResource(R.string.bio_hint), singleLine = false)
            }
            item {
                if (error.isNotEmpty()) {
                    Text(error, color = Pink, fontSize = 13.sp)
                }
                Text(
                    stringResource(R.string.profile_not_published),
                    color = Muted, fontSize = 12.sp, lineHeight = 17.sp
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val parsedAge = age.toIntOrNull()
                        error = when {
                            name.isBlank() -> context.getString(R.string.error_name)
                            parsedAge == null -> context.getString(R.string.error_age)
                            parsedAge < 18 -> context.getString(R.string.error_underage)
                            parsedAge > 120 -> context.getString(R.string.error_age_limit)
                            else -> ""
                        }
                        if (error.isEmpty()) {
                            onSave(UserProfile(name.trim(), age, identity.trim(),
                                orientation.trim(), city.trim(), bio.trim()))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Violet)
                ) { Text(stringResource(R.string.save_profile)) }
            }
        }
    }
}

@Composable
private fun ProfileTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(placeholder, color = Muted.copy(alpha = 0.7f)) },
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            maxLines = if (singleLine) 1 else 5,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Violet,
                unfocusedBorderColor = Color(0xFF51465F),
                focusedLabelColor = Violet,
                cursorColor = Violet
            )
        )
    }
}

@Composable
private fun AlbumScreen(
    privateMedia: List<AlbumMedia>,
    publicMedia: List<AlbumMedia>,
    selectedAlbum: String,
    onSelectAlbum: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (AlbumMedia) -> Unit,
    onBack: () -> Unit
) {
    val media = if (selectedAlbum == "public") publicMedia else privateMedia
    val isPublic = selectedAlbum == "public"
    var previewItem by remember { mutableStateOf<AlbumMedia?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.my_albums_title), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(stringResource(R.string.albums_intro), color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(4.dp)) {
            listOf("private" to stringResource(R.string.private_album), "public" to stringResource(R.string.public_album)).forEach { (key, label) ->
                Button(
                    onClick = { onSelectAlbum(key) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selectedAlbum == key) Violet else Panel,
                        contentColor = if (selectedAlbum == key) Ink else Color.White
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(label, fontSize = 12.sp) }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            if (isPublic) stringResource(R.string.public_album_title) else stringResource(R.string.private_album_title),
            fontSize = 20.sp, fontWeight = FontWeight.Bold
        )
        Text(
            if (isPublic) stringResource(R.string.public_album_description)
            else stringResource(R.string.private_album_description),
            color = Muted, fontSize = 12.sp, lineHeight = 17.sp
        )
        Spacer(Modifier.height(14.dp))
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Violet)) {
            Text(stringResource(R.string.add_media))
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.content), fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(stringResource(R.string.files_count, media.size), color = Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(8.dp))
        if (media.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                EmptyState(
                    if (isPublic) stringResource(R.string.public_empty_title) else stringResource(R.string.private_empty_title),
                    if (isPublic) stringResource(R.string.public_empty_message)
                    else stringResource(R.string.private_empty_message),
                    if (isPublic) "◎" else "🔒"
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(media, key = { it.uri }) { item ->
                    val itemContext = androidx.compose.ui.platform.LocalContext.current
                    val isVideoItem = remember(item.uri) {
                        itemContext.contentResolver.getType(Uri.parse(item.uri)).orEmpty().startsWith("video/")
                    }
                    Column {
                        Card(
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clickable { previewItem = item },
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                MediaThumbnail(item = item, modifier = Modifier.fillMaxSize())
                                if (isVideoItem) {
                                    Box(
                                        Modifier.align(Alignment.Center).size(42.dp)
                                            .clip(CircleShape).background(Color.Black.copy(alpha = 0.65f)),
                                        contentAlignment = Alignment.Center
                                    ) { Text("▶", color = Color.White, fontSize = 18.sp) }
                                }
                                if (!isPublic) {
                                    Text(
                                        "🔒",
                                        modifier = Modifier.align(Alignment.TopEnd).padding(7.dp)
                                            .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.65f))
                                            .padding(horizontal = 7.dp, vertical = 4.dp),
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                        Text(
                            item.name,
                            modifier = Modifier.padding(start = 3.dp, top = 5.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 11.sp
                        )
                        TextButton(
                            onClick = { onRemove(item) },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            modifier = Modifier.height(30.dp)
                        ) { Text(stringResource(R.string.remove), color = Pink, fontSize = 11.sp) }
                    }
                }
            }
        }
        Text(
            if (isPublic) stringResource(R.string.public_album_notice)
            else stringResource(R.string.private_album_notice),
            color = Muted, fontSize = 11.sp, lineHeight = 16.sp, modifier = Modifier.padding(bottom = 12.dp)
        )

        previewItem?.let { item ->
            MediaPreviewDialog(item = item, isPrivate = !isPublic, onDismiss = { previewItem = null })
        }
    }
}

@Composable
private fun MediaThumbnail(item: AlbumMedia, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uri = remember(item.uri) { Uri.parse(item.uri) }
    val mimeType = remember(item.uri) { context.contentResolver.getType(uri).orEmpty() }
    AndroidView(
        factory = { viewContext ->
            ImageView(viewContext).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = item.name
                try {
                    if (mimeType.startsWith("video/")) {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(viewContext, uri)
                            setImageBitmap(retriever.getFrameAtTime(1_000_000))
                        } finally {
                            retriever.release()
                        }
                    } else {
                        setImageURI(uri)
                    }
                } catch (_: Exception) {
                    setImageDrawable(null)
                    setBackgroundColor(android.graphics.Color.DKGRAY)
                }
            }
        },
        modifier = modifier
    )
}

@Composable
private fun MediaPreviewDialog(item: AlbumMedia, isPrivate: Boolean, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uri = remember(item.uri) { Uri.parse(item.uri) }
    val mimeType = remember(item.uri) { context.contentResolver.getType(uri).orEmpty() }
    val isVideo = mimeType.startsWith("video/")
    var activeVideo by remember { mutableStateOf<VideoView?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp, max = 620.dp),
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF08070B)
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(if (isPrivate) stringResource(R.string.private_preview) else stringResource(R.string.media_preview), fontWeight = FontWeight.Bold)
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close), color = Pink) }
                }
                if (isVideo) {
                    AndroidView(
                        factory = { viewContext ->
                            VideoView(viewContext).also { video ->
                                activeVideo = video
                                video.setVideoURI(uri)
                                video.setOnPreparedListener { player ->
                                    player.isLooping = true
                                    video.start()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                } else {
                    AndroidView(
                        factory = { viewContext ->
                            ImageView(viewContext).apply {
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                setImageURI(uri)
                                contentDescription = item.name
                            }
                        },
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                }
                Text(item.name, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                if (isPrivate) {
                    Text(stringResource(R.string.capture_blocked_notice), color = Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
    DisposableEffect(activeVideo) {
        onDispose { activeVideo?.stopPlayback() }
    }
}

@Composable
private fun ProfileOption(title: String, description: String, onClick: () -> Unit = {}) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(description, color = Muted, fontSize = 12.sp)
        }
    }
}
