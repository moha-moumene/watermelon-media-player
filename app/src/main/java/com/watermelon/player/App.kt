package com.watermelon.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.zIndex
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

/** Multi-select state shared by the song lists. */
class Sel {
    var on by mutableStateOf(false)
    val keys = mutableStateListOf<String>()
    var pool by mutableStateOf<List<Song>>(emptyList())
    var onDelete: (List<Song>) -> Unit = {}
    fun start(s: Song) { on = true; keys.clear(); keys.add(s.key) }
    fun toggle(s: Song) { if (s.key in keys) keys.remove(s.key) else keys.add(s.key); if (keys.isEmpty()) on = false }
    fun clear() { on = false; keys.clear() }
    fun selectAll() { on = true; keys.clear(); keys.addAll(pool.map { it.key }) }
    fun chosen() = pool.filter { it.key in keys }
}

/** State of a row being dragged by its ☰ handle. */
class DragState { var id by mutableStateOf<String?>(null); var dy by mutableFloatStateOf(0f) }

@Composable
fun WatermelonApp(vm: AppVm, requestAccess: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(vm.lastTab) }
    LaunchedEffect(tab) { vm.saveTab(tab) }
    var openPl by rememberSaveable { mutableStateOf<String?>(null) }
    var showNow by rememberSaveable { mutableStateOf(false) }
    var addTarget by remember { mutableStateOf<List<Song>?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showBoost by remember { mutableStateOf(false) }
    var openFolder by rememberSaveable { mutableStateOf<String?>(null) }
    val sel = remember { Sel() }
    sel.onDelete = { vm.bulkDelete = it }
    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val act = LocalContext.current as? Activity
    LaunchedEffect(vm.autoRotate) {
        act?.requestedOrientation = if (vm.autoRotate) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    BackHandler(showNow || openPl != null || openFolder != null || tab >= 4 || sel.on) {
        if (sel.on) sel.clear() else if (showNow) showNow = false else if (openPl != null) openPl = null else if (openFolder != null) openFolder = null else tab = 0
    }
    fun pick(i: Int) { tab = i; openPl = null; openFolder = null; sel.clear() }
    val navTabs = listOf("🎵" to "Songs", "📁" to "Folders", "📃" to "Lists", "📻" to "Radio")

    @Composable fun Header() {
        if (sel.on) Row(
            Modifier.fillMaxWidth().background(Seed).then(if (land) Modifier else Modifier.statusBarsPadding()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { sel.clear() }) { Text("✕", color = Color.White, fontSize = 18.sp) }
            Text("${sel.keys.size} selected", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { sel.selectAll() }) { Text("Select all", color = Color.White) }
        } else Row(
            Modifier.fillMaxWidth().background(MelonRed.copy(alpha = 0.93f)).then(if (land) Modifier else Modifier.statusBarsPadding()).padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(painterResource(R.drawable.ic_watermelon), null, Modifier.size(26.dp))
            Spacer(Modifier.width(6.dp))
            Text("Watermelon", color = Color.White, fontWeight = FontWeight.Black, fontSize = 17.sp)
            if (vm.style != UiStyle.CAR && !land) Text(" Media Player", color = Color(0xFFFFD6DB), fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { pick(4) }, contentPadding = PaddingValues(2.dp), modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)) { Text("❤️", fontSize = 17.sp) }
            TextButton(onClick = { pick(5) }, contentPadding = PaddingValues(2.dp), modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)) { Text("🎚️", fontSize = 17.sp) }
            TextButton(onClick = { showSettings = true }, contentPadding = PaddingValues(2.dp), modifier = Modifier.defaultMinSize(minWidth = 36.dp, minHeight = 36.dp)) { Text("⚙️", fontSize = 17.sp) }
        }
    }
    @Composable fun SelBar() {
        if (!sel.on) return
        Row(Modifier.fillMaxWidth().background(Surf).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { sel.chosen().reversed().forEach(vm::playNext); vm.message = "Queued ${sel.keys.size} next"; sel.clear() }) { Text("▶ Next") }
            if (vm.style != UiStyle.CAR) OutlinedButton(onClick = { sel.onDelete(sel.chosen()) }) { Text("🗑") }
            Button(onClick = { addTarget = sel.chosen() }) { Text("➕ Add to playlist") }
        }
    }
    @Composable fun Content() {
        when (tab) {
            0 -> SongsTab(vm, vm.songs, true, requestAccess, sel, land, { addTarget = it }) { addTarget = listOf(it) }
            1 -> FoldersTab(vm, openFolder, { openFolder = it }, { addTarget = it }, sel, land) { addTarget = listOf(it) }
            2 -> PlaylistsTab(vm, openPl, { openPl = it }) { addTarget = listOf(it) }
            3 -> RadioTab(vm)
            4 -> SongsTab(vm, vm.favSongs, false, requestAccess, sel, land, { addTarget = it }) { addTarget = listOf(it) }
            5 -> EqScreen()
        }
    }

    Surface(Modifier.fillMaxSize(), color = Cream, contentColor = Seed) { Box(Modifier.fillMaxSize()) {
        // Soft, faded melon behind every screen; bars and cards are semi-transparent and slide over it.
        Image(
            painterResource(R.drawable.bg_melon), null,
            Modifier.align(Alignment.Center).fillMaxWidth(0.95f).aspectRatio(1f).offset(x = 40.dp, y = 20.dp).rotate(-8f),
            contentScale = androidx.compose.ui.layout.ContentScale.Fit, alpha = if (Pal.dark) 0.05f else 0.07f
        )
        if (land) Row(Modifier.fillMaxSize().displayCutoutPadding()) {
            Column(
                Modifier.fillMaxHeight().width(62.dp).background(Surf.copy(alpha = 0.85f)).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                navTabs.forEachIndexed { i, (e, l) ->
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (tab == i) PinkTint else Color.Transparent).clickable { pick(i) }.padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) { Text(e, fontSize = 18.sp); Text(l, fontSize = 10.sp, color = if (tab == i) MelonRed else Seed, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal) }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Header()
                Box(Modifier.weight(1f).fillMaxWidth()) { Content(); SnackbarHost(snack, Modifier.align(Alignment.BottomCenter)) }
                SelBar()
                vm.current?.let { MiniPlayer(vm, { showBoost = true }) { showNow = true } }
            }
        } else Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snack) },
            topBar = { Header() },
            bottomBar = {
                Column {
                    SelBar()
                    vm.current?.let { MiniPlayer(vm, { showBoost = true }) { showNow = true } }
                    NavigationBar(Modifier.height(if (vm.style == UiStyle.CAR) 70.dp else 54.dp), containerColor = Surf.copy(alpha = 0.82f), tonalElevation = 0.dp) {
                        navTabs.forEachIndexed { i, (e, l) ->
                            NavigationBarItem(
                                selected = tab == i, onClick = { pick(i) },
                                icon = { Text(e, fontSize = 17.sp) }, label = { Text(l, fontSize = 10.sp) }, alwaysShowLabel = true,
                                colors = NavigationBarItemDefaults.colors(indicatorColor = PinkTint, selectedTextColor = MelonRed)
                            )
                        }
                    }
                }
            }
        ) { pad -> Box(Modifier.padding(pad).fillMaxSize()) { Content() } }
        if (showNow && vm.current != null) NowPlaying(vm, land, { showNow = false }) { addTarget = listOf(it) }
    } }
    if (showBoost) BoostDialog(vm) { showBoost = false }
    DeleteSongHost(vm)
    BulkDeleteHost(vm) { sel.clear() }
    vm.relink?.let { RelinkDialog(vm, it) }
    if (!vm.setupDone) SetupDialog(vm)
    if (showSettings) SettingsDialog(vm) { showSettings = false }
    addTarget?.let { l -> AddToPlaylistDialog(vm, l, { addTarget = null }, { sel.clear() }) }
}

@Composable
fun SongsTab(vm: AppVm, allSongs: List<Song>, searchable: Boolean, requestAccess: () -> Unit, sel: Sel, land: Boolean, onAddAll: (List<Song>) -> Unit, onAdd: (Song) -> Unit) {
    var q by remember { mutableStateOf("") }
    // Songs tab can be viewed as: 0 all songs, 1 by artist, 2 by album. `sel` = the artist / album opened.
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(searchable && opened != null) { opened = null }
    var saveFavs by remember { mutableStateOf(false) }
    var plName by remember { mutableStateOf("") }
    var minStars by rememberSaveable { mutableIntStateOf(1) }
    val artistGroups = remember(allSongs) { Artists.group(allSongs) }
    val list = remember(allSongs, mode, opened, minStars, vm.ratings) {
        when {
            searchable && mode == 3 -> allSongs.filter { vm.rating(it) >= minStars }.sortedByDescending { vm.rating(it) }
            !searchable || opened == null -> allSongs
            mode == 1 -> artistGroups[opened] ?: emptyList()
            mode == 2 -> allSongs.filter { it.album == opened }
            else -> allSongs
        }
    }
    val shown = remember(list, q) { Search.filter(list, q) }
    SideEffect { if (!(searchable && (mode == 1 || mode == 2) && opened == null)) sel.pool = shown }
    if (searchable && (mode == 1 || mode == 2) && opened == null) {
        // Group list: artists, or albums with their artist.
        val groups = remember(allSongs, mode, artistGroups) {
            if (mode == 1) artistGroups.map { (k, v) -> Triple(k, k, "${v.size} songs") }
            else allSongs.filter { it.album.isNotBlank() }.groupBy { it.album }.map { (k, v) ->
                val artists = v.map { it.artist }.distinct()
                val by = if (artists.size == 1) artists[0] else "Various artists"
                Triple(k, k, "$by  ·  ${v.size} songs")
            }
        }.sortedBy { it.first.lowercase() }.filter { q.isBlank() || it.first.contains(q, true) || it.third.contains(q, true) }
        Column(Modifier.fillMaxSize()) {
            SongsModeChips(mode) { mode = it; opened = null }
            OutlinedTextField(
                q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), singleLine = true,
                placeholder = { Text(if (mode == 1) "🔍 Search artists" else "🔍 Search albums or artists", fontSize = 14.sp) }, shape = RoundedCornerShape(20.dp), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp)
            )
            if (groups.isEmpty()) Text("Nothing to show.", Modifier.padding(16.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(groups, key = { it.first }) { (key, title, sub) ->
                    Row(Modifier.fillMaxWidth().clickable { opened = key }.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MintTint), Alignment.Center) { Text(if (mode == 1) "🎤" else "💿", fontSize = 16.sp) }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = Muted)
                        }
                        Text("›", color = Seed, fontSize = 20.sp)
                    }
                }
            }
        }
        return
    }
    val head: @Composable () -> Unit = {
        if (searchable) SongsModeChips(mode) { mode = it; opened = null }
        if (searchable && opened != null) Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { opened = null }) { Text("←", color = Seed, fontSize = 20.sp) }
            Column(Modifier.weight(1f)) {
                Text(opened!!, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (mode == 2) {
                    val artists = list.map { it.artist }.distinct()
                    Text("🎤 " + (if (artists.size == 1) artists[0] else "Various artists"), fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (searchable && mode == 3) Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Show", fontSize = 12.sp, color = Muted)
            listOf(1 to "★ all", 3 to "★3+", 4 to "★4+", 5 to "★5").forEach { (n, l) -> FilterChip(selected = minStars == n, onClick = { minStars = n }, label = { Text(l, fontSize = 12.sp) }) }
        }
        if (searchable) OutlinedTextField(
            q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), singleLine = true,
            placeholder = { Text("🔍 Search songs", fontSize = 14.sp) }, shape = RoundedCornerShape(20.dp), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp)
        )
    }
    val wideList = land && searchable && shown.isNotEmpty()
    Column(Modifier.fillMaxSize()) {
        if (!wideList) head()
        if (shown.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Text(if (!searchable) "❤️" else "🍉", fontSize = 56.sp)
                Text(
                    when {
                        !searchable -> "No favourites yet. Tap the heart next to a song!"
                        mode == 3 -> "No rated songs yet. Use ⋮ → ⭐ Rate on a song."
                        !vm.loaded -> "Allow audio access to see your music."
                        else -> "No songs found."
                    }, color = Seed
                )
                if (!vm.loaded && searchable) Button(onClick = requestAccess, Modifier.padding(top = 12.dp)) { Text("Grant access") }
            }
        } else {
            val buttons: @Composable () -> Unit = {
            if (!searchable || q.isBlank()) Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.play(shown, 0) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) { Text("▶ Play all", fontSize = 13.sp) }
                if (searchable && mode == 3) OutlinedButton(onClick = { vm.player.shuffleModeEnabled = false; vm.play(vm.smartShuffle(shown), 0) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) { Text("⭐ Play by stars", fontSize = 13.sp) }
                else OutlinedButton(onClick = { vm.player.shuffleModeEnabled = true; vm.play(shown, (shown.indices).random()) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) { Text("🔀 Shuffle", fontSize = 13.sp) }
                if (!searchable) OutlinedButton(onClick = { saveFavs = true }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) { Text("📃 Save as playlist", fontSize = 13.sp) }
            }
            if (!sel.on) Row(Modifier.padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onAddAll(shown) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(30.dp)) { Text("➕ Add all ${shown.size} to playlist", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                OutlinedButton(onClick = { sel.selectAll() }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(width = 38.dp, height = 30.dp)) { Text("☑", fontSize = 16.sp, maxLines = 1, softWrap = false) }
            }
            if (!sel.on && q.isNotBlank()) Text("${shown.size} results, artist matches first", Modifier.padding(start = 16.dp), fontSize = 11.sp, color = Muted)
            }
            if (!wideList) buttons()
            val listState = rememberLazyListState()
            val focus = rememberReorderFocus(listState, shown.map { it.key })
            val drag = remember { DragState() }
            val shownKeys = shown.map { it.key }
            if (wideList) LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize()) {
                // In landscape the controls scroll away with the list so the songs get the whole height.
                item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { Column { head(); buttons() } }
                gridItemsIndexed(shown, key = { _, s -> s.key }) { i, s ->
                    SongRow(vm, s, onPlay = { vm.play(shown, i) }, onAdd = { onAdd(s) }, sel = sel)
                }
            } else LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(shown, key = { _, s -> s.key }) { i, s ->
                    val last = shown.size - 1
                    SongRow(vm, s, onPlay = { vm.play(shown, i) }, onAdd = { onAdd(s) }, highlight = !searchable && focus.key == s.key, sel = sel,
                        modifier = if (drag.id == s.key) Modifier.zIndex(1f).graphicsLayer { translationY = drag.dy } else Modifier,
                        leading = if (!searchable) ({ DragHandle(s.key, shownKeys, listState, focus, drag) { from, d -> vm.moveFav(shownKeys[from], d) } }) else null,
                        menuExtra = if (!searchable) ({ close ->
                            DropdownMenuItem(text = { Text("⤒ Move to top") }, enabled = i > 0, onClick = { close(); focus.mark(s.key, top = true); vm.moveFav(s.key, -i) })
                            DropdownMenuItem(text = { Text("⤓ Move to bottom") }, enabled = i < last, onClick = { close(); focus.mark(s.key, bottom = true); vm.moveFav(s.key, last - i) })
                        }) else null)
                }
            }
        }
    }
    if (saveFavs) AlertDialog(
        onDismissRequest = { saveFavs = false },
        title = { Text("Save favourites as a playlist") },
        text = { OutlinedTextField(plName, { plName = it }, singleLine = true, label = { Text("Playlist name") }) },
        confirmButton = { TextButton(enabled = plName.isNotBlank(), onClick = { vm.saveFavsAsPlaylist(plName); plName = ""; saveFavs = false }) { Text("Create") } },
        dismissButton = { TextButton(onClick = { saveFavs = false }) { Text("Cancel") } }
    )
}

/** ☰ handle: press and drag to move the row; neighbours swap as you pass over them. */
@Composable
fun DragHandle(itemKey: String, keys: List<String>, lazy: LazyListState, focus: ReorderFocus, st: DragState, move: (from: Int, delta: Int) -> Unit) {
    val keysNow by rememberUpdatedState(keys)
    val moveNow by rememberUpdatedState(move)
    Box(
        Modifier.size(width = 28.dp, height = 36.dp).pointerInput(itemKey) {
            detectDragGestures(
                onDragStart = { st.id = itemKey; st.dy = 0f; focus.clear() },
                onDragEnd = { st.id = null; st.dy = 0f },
                onDragCancel = { st.id = null; st.dy = 0f },
                onDrag = { change, amt ->
                    change.consume(); st.dy += amt.y
                    val cur = keysNow.indexOf(itemKey)
                    val infos = lazy.layoutInfo.visibleItemsInfo
                    val me = infos.firstOrNull { it.key == itemKey } ?: return@detectDragGestures
                    val nb = if (st.dy > 0) cur + 1 else cur - 1
                    val other = infos.firstOrNull { it.index == nb && it.key != itemKey } ?: return@detectDragGestures
                    val center = me.offset + me.size / 2f + st.dy
                    val mid = other.offset + other.size / 2f
                    if ((st.dy > 0 && center > mid) || (st.dy < 0 && center < mid)) {
                        moveNow(cur, nb - cur)
                        st.dy += if (nb > cur) -other.size.toFloat() else other.size.toFloat()
                    }
                }
            )
        }, Alignment.Center
    ) { Text("☰", fontSize = 18.sp, color = Muted) }
}

@Composable
fun SongsModeChips(mode: Int, set: (Int) -> Unit) {
    Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("🎵 All", "🎤 Artists", "💿 Albums", "⭐ Stars").forEachIndexed { i, l ->
            FilterChip(selected = mode == i, onClick = { set(i) }, label = { Text(l, fontSize = 12.sp) })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    vm: AppVm, s: Song, onPlay: () -> Unit, onAdd: () -> Unit, highlight: Boolean = false, sel: Sel? = null, modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null, menuExtra: (@Composable (() -> Unit) -> Unit)? = null, trailing: @Composable RowScope.() -> Unit = {}
) {
    var menu by remember { mutableStateOf(false) }
    var rate by remember { mutableStateOf(false) }
    if (rate) AlertDialog(
        onDismissRequest = { rate = false },
        title = { Text("Rate \"${s.title}\"") },
        text = { Column {
            (5 downTo 1).forEach { n -> TextButton(onClick = { vm.setRating(s, n); rate = false }) { Text("★".repeat(n) + "☆".repeat(5 - n) + if (vm.rating(s) == n) "  ✓" else "", fontSize = 18.sp) } }
            TextButton(onClick = { vm.setRating(s, 0); rate = false }) { Text("No rating", color = Muted) }
        } },
        confirmButton = { TextButton(onClick = { rate = false }) { Text("Close") } }
    )
    val playing = vm.current?.key == s.key
    val selecting = sel?.on == true
    val picked = selecting && s.key in sel!!.keys
    Row(
        modifier.fillMaxWidth()
            .combinedClickable(onClick = { if (selecting) sel!!.toggle(s) else onPlay() }, onLongClick = { sel?.let { if (it.on) it.toggle(s) else it.start(s) } })
            .padding(horizontal = 6.dp, vertical = 1.dp).clip(RoundedCornerShape(14.dp))
            .background(if (picked) PinkTint else if (highlight) MelonRed.copy(alpha = 0.22f) else if (playing && !selecting) PinkTint else Color.Transparent).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!selecting) leading?.invoke()
        if (selecting) Box(Modifier.size(32.dp), Alignment.Center) {
            Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(if (picked) MelonRed else Color.Transparent).border(2.dp, if (picked) MelonRed else Muted, RoundedCornerShape(6.dp)), Alignment.Center) {
                if (picked) Text("✓", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black)
            }
        } else Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(if (playing) MelonRed else MintTint), Alignment.Center) {
            Text(if (playing) "♪" else s.title.take(1).uppercase(), color = if (playing) Color.White else RindGreen, fontWeight = FontWeight.Black, fontSize = 15.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            val bad = vm.isBad(s)
            Text((if (bad) "⚠️ " else "") + s.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = if (bad) Muted else Color.Unspecified)
            Text(if (bad) "Damaged or unfinished file" else (vm.rating(s).let { if (it > 0) "★".repeat(it) + "  ·  " else "" }) + s.artist + if (s.durationMs > 0) "  ·  ${fmt(s.durationMs)}" else "", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = if (bad) MelonRed else Muted)
        }
        if (!selecting) {
        trailing()
        TextButton(onClick = { vm.toggleFav(s) }, contentPadding = PaddingValues(4.dp), modifier = Modifier.defaultMinSize(minWidth = 34.dp, minHeight = 34.dp)) {
            Text(if (vm.isFav(s)) "❤️" else "🤍", fontSize = 17.sp)
        }
        Box {
            TextButton(onClick = { menu = true }, contentPadding = PaddingValues(4.dp), modifier = Modifier.defaultMinSize(minWidth = 36.dp)) { Text("⋮", fontSize = 20.sp, color = Seed) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Play next") }, onClick = { menu = false; vm.playNext(s) })
                DropdownMenuItem(text = { Text("Add to playlist…") }, onClick = { menu = false; onAdd() })
                DropdownMenuItem(text = { Text("⭐ Rate…") }, onClick = { menu = false; rate = true })
                if (sel != null) DropdownMenuItem(text = { Text("☑ Select several…") }, onClick = { menu = false; sel.start(s) })
                menuExtra?.invoke { menu = false }
                if (vm.canDelete(s)) DropdownMenuItem(text = { Text("🗑 Delete from phone…", color = MelonRed) }, onClick = { menu = false; vm.deleteTarget = s })
            }
        }
        }
    }
}

@Composable
fun MiniPlayer(vm: AppVm, onBoost: () -> Unit, expand: () -> Unit) {
    val s = vm.current ?: return
    val pad = PaddingValues(horizontal = 8.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).shadow(3.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(Surf.copy(alpha = 0.9f)).clickable(onClick = expand).padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(painterResource(R.drawable.ic_watermelon), null, Modifier.size(28.dp))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(if (vm.casting != null) "📡 ${vm.casting!!.name}" else s.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = Muted)
        }
        if (vm.boostAvailable) TextButton(onClick = onBoost, contentPadding = pad, modifier = Modifier.defaultMinSize(minWidth = 36.dp)) {
            Text(if (vm.boostDb > 0) "🔊+${vm.boostDb}" else "🔈", fontSize = if (vm.boostDb > 0) 12.sp else 17.sp, color = if (vm.boostDb > 0) MelonRed else Seed)
        }
        TextButton(onClick = vm::prev, contentPadding = pad, modifier = Modifier.defaultMinSize(minWidth = 36.dp)) { Text("⏮", fontSize = 17.sp) }
        TextButton(onClick = vm::togglePlay, contentPadding = pad, modifier = Modifier.defaultMinSize(minWidth = 36.dp)) { Text(if (vm.playingNow) "⏸" else "▶️", fontSize = 19.sp) }
        if (vm.isRadio) TextButton(onClick = vm::stop, contentPadding = pad, modifier = Modifier.defaultMinSize(minWidth = 36.dp)) { Text("⏹", fontSize = 17.sp) }
        TextButton(onClick = vm::next, contentPadding = pad, modifier = Modifier.defaultMinSize(minWidth = 36.dp)) { Text("⏭", fontSize = 17.sp) }
    }
}

@Composable
fun NowPlaying(vm: AppVm, land: Boolean, close: () -> Unit, onAdd: (Song) -> Unit) {
    val s = vm.current ?: return
    var pos by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var sleepDlg by remember { mutableStateOf(false) }
    var castDlg by remember { mutableStateOf(false) }
    var boostDlg by remember { mutableStateOf(false) }
    LaunchedEffect(s) { while (true) { pos = vm.player.currentPosition; delay(400) } }
    val dur = vm.player.duration.takeIf { it > 0 } ?: s.durationMs
    val wob by rememberInfiniteTransition(label = "w").animateFloat(-6f, 6f, infiniteRepeatable(tween(600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "r")
    val topRow: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = close) { Text("⌄ Back", color = Seed) }
                Spacer(Modifier.weight(1f))
                if (vm.sleepEndsAt > 0) Text("😴 ${((vm.sleepEndsAt - System.currentTimeMillis()) / 60000 + 1)} min", fontSize = 13.sp)
            }
    }
    val info: @Composable () -> Unit = {
            Text(s.title, fontSize = if (land) 18.sp else 22.sp, fontWeight = FontWeight.ExtraBold, maxLines = if (land) 3 else 2, overflow = TextOverflow.Ellipsis)
            Text(s.artist, color = Muted)
            vm.casting?.let { Text("📡 Playing on ${it.name}", color = RindGreen, fontWeight = FontWeight.SemiBold) }
            run {
                Slider(
                    value = dragging ?: if (dur > 0) pos.toFloat() / dur else 0f, onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { vm.seekTo((it * dur).toLong()) }; dragging = null },
                    colors = SliderDefaults.colors(thumbColor = MelonRed, activeTrackColor = MelonRed, inactiveTrackColor = PinkTint)
                )
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(fmt(((dragging ?: 0f) * dur).toLong().takeIf { dragging != null } ?: pos), fontSize = 12.sp); Text(fmt(maxOf(dur, 0)), fontSize = 12.sp)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                ToggleBtn(if (vm.shuffle) "🔀" else "🔀", vm.shuffle, vm::toggleShuffle)
                TextButton(onClick = vm::prev) { Text("⏮", fontSize = 30.sp) }
                Box(Modifier.size(if (land) 56.dp else 72.dp).clip(CircleShape).background(MelonRed).clickable(onClick = vm::togglePlay), Alignment.Center) {
                    Text(if (vm.playingNow) "⏸" else "▶", fontSize = 30.sp, color = Color.White)
                }
                TextButton(onClick = vm::next) { Text("⏭", fontSize = 30.sp) }
                ToggleBtn(if (vm.repeat == Player.REPEAT_MODE_ONE) "🔂" else "🔁", vm.repeat != Player.REPEAT_MODE_OFF, vm::cycleRepeat)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceEvenly) {
                ToggleBtn(if (vm.isFav(s)) "❤️" else "🤍", vm.isFav(s)) { vm.toggleFav(s) }
                ToggleBtn("😴", vm.sleepEndsAt > 0) { sleepDlg = true }
                ToggleBtn("📡", vm.casting != null) { castDlg = true; if (vm.casting == null) vm.scanRenderers() }
                ToggleBtn("➕", false) { onAdd(s) }
                if (vm.canDelete(s)) ToggleBtn("🗑", false) { vm.deleteTarget = s }
                if (vm.boostAvailable) ToggleBtn("🔊", vm.boostDb > 0) { boostDlg = true }
            }
    }
    Surface(Modifier.fillMaxSize(), color = Cream) {
        if (land) Row(Modifier.fillMaxSize().displayCutoutPadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
                Image(painterResource(R.drawable.ic_watermelon), null, Modifier.fillMaxHeight(0.7f).aspectRatio(1f).rotate(if (vm.playingNow) wob else 0f))
            }
            Column(Modifier.weight(1.3f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { topRow(); info() }
        } else Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            topRow()
            Spacer(Modifier.weight(1f))
            Image(painterResource(R.drawable.ic_watermelon), null, Modifier.size(260.dp).rotate(if (vm.playingNow) wob else 0f))
            Spacer(Modifier.weight(1f))
            info()
        }
    }
    if (sleepDlg) AlertDialog(
        onDismissRequest = { sleepDlg = false }, confirmButton = {},
        title = { Text("😴 Sleep timer") },
        text = { Column { listOf(15, 30, 45, 60, 0).forEach { m ->
            TextButton(onClick = { vm.setSleep(m); sleepDlg = false }) { Text(if (m == 0) "Off" else "$m minutes") } } } }
    )
    if (boostDlg) BoostDialog(vm) { boostDlg = false }
    if (castDlg) AlertDialog(
        onDismissRequest = { castDlg = false }, confirmButton = { TextButton(onClick = { castDlg = false }) { Text("Close") } },
        title = { Text("📡 Cast to DLNA / UPnP") },
        text = { Column {
            Text("Play on", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(Output.PHONE to "📱 Phone only", Output.DLNA to "📺 DLNA only", Output.BOTH to "📱+📺 Both").forEach { (m, l) ->
                    FilterChip(selected = vm.outputMode == m, onClick = { vm.setOutput(m) }, label = { Text(l) })
                }
            }
            if (vm.casting != null) TextButton(onClick = { vm.stopCasting(); castDlg = false }) { Text("📱 Back to this phone") }
            if (vm.scanning) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Looking for renderers…") }
            else if (vm.renderers.isEmpty()) Text("No players found. This list shows only DLNA players (TVs, speakers, receivers) on your Wi-Fi. Make sure they are on, then rescan.")
            Text("Your phone's own server \"${Upnp.friendlyName}\" is not listed here: it appears in other devices' media-server lists (Settings → share).", fontSize = 11.sp)
            vm.renderers.forEach { r -> TextButton(onClick = { vm.castTo(r); castDlg = false }) { Text("📺 ${r.name}") } }
            if (!vm.scanning) TextButton(onClick = { vm.scanRenderers() }) { Text("↻ Refresh") }
        } }
    )
}

@Composable
fun ToggleBtn(label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (on) PinkTint else Color.Transparent).clickable(onClick = onClick),
        Alignment.Center
    ) { Text(label, fontSize = 22.sp) }
}

@Composable
fun AddToPlaylistDialog(vm: AppVm, songs: List<Song>, dismiss: () -> Unit, onAdded: () -> Unit = {}) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        title = { Text(if (songs.size > 1) "Add ${songs.size} songs to playlist" else "Add to playlist") },
        text = { Column {
            vm.playlists.forEach { p -> TextButton(onClick = { vm.addAllToPlaylist(p, songs); onAdded(); dismiss() }) { Text("📃 $p") } }
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("New playlist name") })
            TextButton(enabled = name.isNotBlank(), onClick = { vm.addAllToPlaylist(vm.createPlaylist(name), songs); onAdded(); dismiss() }) { Text("➕ Create and add") }
        } }
    )
}

@Composable
fun PlaylistsTab(vm: AppVm, open: String?, setOpen: (String?) -> Unit, onAdd: (Song) -> Unit) {
    var newDlg by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importPlaylist) }
    if (open != null && open in vm.playlists) { PlaylistDetail(vm, open, { setOpen(null) }, onAdd); return }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { newDlg = true }) { Text("➕ New") }
            OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("📥 Import M3U") }
        }
        if (vm.playlists.isEmpty()) Text("No playlists yet. Create one, or add songs from the ⋮ menu.", Modifier.padding(top = 24.dp))
        LazyColumn {
            itemsIndexed(vm.playlists) { _, p ->
                Card(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { setOpen(p) }, colors = CardDefaults.cardColors(containerColor = Surf.copy(alpha = 0.85f))) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("📃", fontSize = 24.sp); Spacer(Modifier.width(12.dp))
                        Text(p, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        val n = remember(vm.plVersion, p) { vm.readPlaylist(p).size }
                        Text("$n songs", color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    if (newDlg) AlertDialog(
        onDismissRequest = { newDlg = false },
        title = { Text("New playlist") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { vm.createPlaylist(name); name = ""; newDlg = false }) { Text("Create") } },
        dismissButton = { TextButton(onClick = { newDlg = false }) { Text("Cancel") } }
    )
}

@Composable
fun PlaylistDetail(vm: AppVm, name: String, back: () -> Unit, onAdd: (Song) -> Unit) {
    val entries = remember(vm.plVersion, name) { vm.readPlaylist(name) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { it?.let { u -> vm.exportPlaylist(name, u) } }
    var confirmDel by remember { mutableStateOf(false) }
    val playable = entries.mapNotNull { it.second }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = back) { Text("← ", color = Seed) }
            Text(name, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = playable.isNotEmpty(), onClick = { vm.play(playable, 0) }) { Text("▶ Play") }
            OutlinedButton(onClick = { exporter.launch("$name.m3u") }) { Text("📤 Export") }
            OutlinedButton(onClick = { confirmDel = true }) { Text("🗑") }
        }
        if (entries.isEmpty()) Text("Empty. Add songs with ⋮ → Add to playlist.", Modifier.padding(16.dp))
        val keys = remember(entries) { val seen = HashMap<String, Int>(); entries.map { (e, _) -> val n = seen.merge(e.ref, 1, Int::plus)!!; "${e.ref}#$n" } }
        val listState = rememberLazyListState()
        val focus = rememberReorderFocus(listState, keys)
        val drag = remember { DragState() }
        if (entries.isNotEmpty()) Text("Hold ☰ and drag to reorder. ⋮ has move to top or bottom.", Modifier.padding(start = 16.dp, top = 4.dp), fontSize = 11.sp, color = Muted)
        LazyColumn(state = listState) {
            itemsIndexed(entries, key = { i, _ -> keys[i] }) { i, (e, s) ->
                val last = entries.size - 1
                val k = keys[i]
                val rowMod = if (drag.id == k) Modifier.zIndex(1f).graphicsLayer { translationY = drag.dy } else Modifier
                val handle: @Composable () -> Unit = { DragHandle(k, keys, listState, focus, drag) { from, d -> vm.moveInPlaylist(name, from, d) } }
                val extra: @Composable (() -> Unit) -> Unit = { close ->
                    DropdownMenuItem(text = { Text("⤒ Move to top") }, enabled = i > 0, onClick = { close(); focus.mark(k, top = true); vm.moveInPlaylist(name, i, -i) })
                    DropdownMenuItem(text = { Text("⤓ Move to bottom") }, enabled = i < last, onClick = { close(); focus.mark(k, bottom = true); vm.moveInPlaylist(name, i, last - i) })
                    DropdownMenuItem(text = { Text("✕ Remove from playlist", color = MelonRed) }, onClick = { close(); vm.removeFromPlaylist(name, i) })
                }
                if (s != null) SongRow(vm, s, onPlay = { vm.play(playable, playable.indexOf(s).coerceAtLeast(0)) }, onAdd = { onAdd(s) }, highlight = focus.key == k, modifier = rowMod, leading = handle, menuExtra = extra)
                else Row(rowMod.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    handle()
                    Column(Modifier.weight(1f)) {
                        Text("❓ ${e.title ?: e.ref}", color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text("Not on this device. Settings → Relink can find it.", fontSize = 11.sp, color = Muted)
                    }
                    TextButton(onClick = { vm.removeFromPlaylist(name, i) }, contentPadding = PaddingValues(4.dp)) { Text("✕", color = MelonRed) }
                }
            }
        }
    }
    if (confirmDel) AlertDialog(
        onDismissRequest = { confirmDel = false }, title = { Text("Delete \"$name\"?") },
        confirmButton = { TextButton(onClick = { vm.deletePlaylist(name); confirmDel = false; back() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDel = false }) { Text("Cancel") } }
    )
}

@Composable
fun EqScreen() {
    if (!Eq.available) { Box(Modifier.fillMaxSize(), Alignment.Center) { Text("😢 Equalizer is not supported on this device.") }; return }
    var enabled by remember { mutableStateOf(Eq.enabled) }
    val levels = remember { mutableStateListOf<Int>().apply { addAll(Eq.levels()) } }
    var bass by remember { mutableIntStateOf(Eq.bassStrength) }
    val presets = remember { Eq.presets() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🎚️ Equalizer", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            Switch(enabled, { enabled = it; Eq.enabled = it }, colors = SwitchDefaults.colors(checkedTrackColor = RindGreen))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEachIndexed { i, p ->
                AssistChip(onClick = { Eq.usePreset(i); levels.clear(); levels.addAll(Eq.levels()) }, label = { Text(p) })
            }
        }
        val min = Eq.minLevel.toFloat(); val max = Eq.maxLevel.toFloat()
        for (b in 0 until Eq.bands) {
            val hz = Eq.freqHz(b)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz", Modifier.width(64.dp), fontSize = 13.sp)
                Slider(
                    levels[b].toFloat(), { levels[b] = it.toInt(); Eq.setLevel(b, it.toInt()) }, Modifier.weight(1f), valueRange = min..max, enabled = enabled,
                    colors = SliderDefaults.colors(thumbColor = RindGreen, activeTrackColor = RindGreen, inactiveTrackColor = MintTint)
                )
                Text("%+.1f dB".format(levels[b] / 100f), Modifier.width(62.dp), fontSize = 12.sp)
            }
        }
        if (Eq.bassAvailable) {
            Text("🔊 Bass boost", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Slider(bass.toFloat(), { bass = it.toInt(); Eq.bassStrength = it.toInt() }, valueRange = 0f..1000f, enabled = enabled,
                colors = SliderDefaults.colors(thumbColor = MelonRed, activeTrackColor = MelonRed, inactiveTrackColor = PinkTint))
        }
    }
}


@Composable
fun FoldersTab(vm: AppVm, open: String?, setOpen: (String?) -> Unit, onAddAll: (List<Song>) -> Unit, sel: Sel, land: Boolean, onAdd: (Song) -> Unit) {
    val folders = remember(vm.songs) { vm.folders() }
    val songs = open?.let { o -> folders.firstOrNull { it.first == o }?.second }
    if (open != null && songs != null) {
        SideEffect { sel.pool = songs }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { setOpen(null) }) { Text("←", color = Seed, fontSize = 20.sp) }
                Column(Modifier.weight(1f)) {
                    Text(open.substringAfterLast('/'), fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${songs.size} songs · ${open}", fontSize = 11.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.play(songs, 0) }) { Text("▶ Play folder") }
                OutlinedButton(onClick = { vm.player.shuffleModeEnabled = true; vm.play(songs, songs.indices.random()) }) { Text("🔀") }
                OutlinedButton(onClick = { onAddAll(songs) }) { Text("➕ Add all") }
                OutlinedButton(onClick = { sel.selectAll() }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(width = 38.dp, height = 30.dp)) { Text("☑", fontSize = 16.sp, maxLines = 1, softWrap = false) }
            }
            LazyVerticalGrid(GridCells.Fixed(if (land) 2 else 1), Modifier.fillMaxSize()) {
                gridItemsIndexed(songs, key = { _, s -> s.key }) { i, s -> SongRow(vm, s, onPlay = { vm.play(songs, i) }, onAdd = { onAdd(s) }, sel = sel) }
            }
        }
        return
    }
    if (folders.isEmpty()) { Box(Modifier.fillMaxSize(), Alignment.Center) { Text("No folders with music found.") }; return }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        itemsIndexed(folders, key = { _, f -> f.first }) { _, (path, list) ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Surf.copy(alpha = 0.85f)).clickable { setOpen(path) }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(PinkTint), Alignment.Center) { Text("📁", fontSize = 22.sp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(path.substringAfterLast('/'), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(path.substringBeforeLast('/', "").substringAfterLast('/'), fontSize = 11.sp, color = Muted, maxLines = 1)
                }
                Text("${list.size}", color = RindGreen, fontWeight = FontWeight.Black)
            }
        }
    }
}


/** True when the user allowed "all files access": then we can delete files directly, without Android's delete sheet. */
fun canDeleteDirect(): Boolean = android.os.Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager()

/** Deletes the files themselves and tells the media index. Returns the songs that are really gone. */
fun deleteDirect(ctx: android.content.Context, list: List<Song>): List<Song> {
    val gone = ArrayList<Song>()
    for (s in list) {
        val path = s.path ?: continue
        val f = java.io.File(path)
        if (!f.exists() || f.delete()) { gone += s; runCatching { ctx.contentResolver.delete(s.uri, null, null) }; android.media.MediaScannerConnection.scanFile(ctx, arrayOf(path), null, null) }
    }
    return gone
}

private fun batteryOk(ctx: android.content.Context) =
    (ctx.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

private fun askBattery(ctx: android.content.Context) {
    try {
        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
    } catch (_: Exception) {
        runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}

@Composable
fun SetupDialog(vm: AppVm) {
    val ctx = LocalContext.current
    var share by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("🍉 Keep the music going") },
        text = { Column {
            Text("To keep playing when the screen is off or the app is in the background, Android needs your OK to skip battery optimisation for this app.")
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Share my music on Wi-Fi", fontWeight = FontWeight.Bold)
                    Text("Lets TVs, speakers and other DLNA/UPnP apps on your network browse and stream your library.", fontSize = 12.sp)
                }
                Switch(share, { share = it }, colors = SwitchDefaults.colors(checkedTrackColor = RindGreen))
            }
        } },
        confirmButton = { TextButton(onClick = { vm.finishSetup(share); if (!batteryOk(ctx)) askBattery(ctx) }) { Text("Continue") } }
    )
}

@Composable
fun SettingsDialog(vm: AppVm, dismiss: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        title = { Text("⚙️ Settings") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            var showDup by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Text("🔄 Screen rotation", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = !vm.autoRotate, onClick = { vm.chooseAutoRotate(false) }, label = { Text("Portrait only") })
                    FilterChip(selected = vm.autoRotate, onClick = { vm.chooseAutoRotate(true) }, label = { Text("Auto-rotate") })
                }
                Text("Auto-rotate switches to the landscape layout when you flip the phone.", fontSize = 12.sp, color = Muted)
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var direct by remember { mutableStateOf(canDeleteDirect()) }
                val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                DisposableEffect(lifecycle) {
                    val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) direct = canDeleteDirect() }
                    lifecycle.addObserver(o); onDispose { lifecycle.removeObserver(o) }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                    Text("🗑 Deleting songs", fontWeight = FontWeight.Bold)
                    Text(if (direct) "✅ All-files access is on: songs are deleted directly, without Android's confirmation screen (the app still asks you first)."
                        else "Android's own delete screen can get stuck on some phones. Allow all-files access and the app deletes songs itself after your confirmation.", fontSize = 12.sp, color = Muted)
                    if (!direct) Button(onClick = {
                        try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
                        catch (_: Exception) { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                    }, Modifier.padding(top = 6.dp)) { Text("Allow all-files access") }
                }
            }
            val backupSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(vm::createBackup) }
            var restoreUri by remember { mutableStateOf<Uri?>(null) }
            val backupLoader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoreUri = it }
            restoreUri?.let { u -> AlertDialog(
                onDismissRequest = { restoreUri = null },
                title = { Text("Restore this backup?") },
                text = { Text("Playlists with the same name are replaced by the ones in the file. Favourites are added to the ones you have. Your other playlists stay.") },
                confirmButton = { TextButton(onClick = { vm.restoreBackup(u); restoreUri = null }) { Text("Restore") } },
                dismissButton = { TextButton(onClick = { restoreUri = null }) { Text("Cancel") } }
            ) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Text("💾 Backup & restore", fontWeight = FontWeight.Bold)
                Text("${vm.playlists.size} playlists, ${vm.favs.size} favourites, stars, radio favourites and settings go into one JSON file. Restore also reads older backups and plain .m3u playlists.", fontSize = 12.sp, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Button(onClick = { backupSaver.launch("watermelon-backup-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + ".json") }) { Text("💾 Backup") }
                    OutlinedButton(onClick = { backupLoader.launch(arrayOf("*/*")) }) { Text("📥 Restore") }
                }
                Text("🔎 Relink moved songs", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                Text("Moved or renamed your music? This matches lost playlist and favourite entries by artist, title and duration, and shows what it found before changing anything.", fontSize = 12.sp, color = Muted)
                OutlinedButton(enabled = !vm.relinkBusy && vm.loaded, onClick = { vm.scanRelink() }, modifier = Modifier.padding(top = 6.dp)) { Text(if (vm.relinkBusy) "Scanning…" else "🔎 Scan & relink") }
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Text("👯 Duplicate songs", fontWeight = FontWeight.Bold)
                Text(vm.dupStatus ?: "Finds copies of the same song, shows where each one is stored and lets you delete the extras. Nothing is deleted until you confirm.", fontSize = 12.sp, color = Muted)
                Button(onClick = { vm.findDuplicates(); showDup = true }, Modifier.padding(top = 6.dp)) { Text("🔎 Scan for duplicates") }
            }
            if (showDup) DuplicatesDialog(vm) { showDup = false }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Background playback", fontWeight = FontWeight.Bold)
                    Text(if (batteryOk(ctx)) "✅ Battery optimisation is off for this app" else "⚠️ Android may stop the music in the background", fontSize = 12.sp)
                }
                if (!batteryOk(ctx)) TextButton(onClick = { askBattery(ctx) }) { Text("Allow") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Share music + favourite radio (DLNA)", fontWeight = FontWeight.Bold)
                    Text(if (vm.sharing) "Server \"${Upnp.friendlyName}\": ${Upnp.status}" + (if (vm.shareEnd > 0) "\nStops at " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(vm.shareEnd)) else "\nNo time limit") else "Off", fontSize = 12.sp)
                }
                var askHours by remember { mutableStateOf(false) }
                if (askHours) AlertDialog(
                    onDismissRequest = { askHours = false }, confirmButton = {},
                    title = { Text("📡 Keep sharing on for how long?") },
                    text = { Column {
                        Text("When the time is up the DLNA server stops, streams to other devices end, and music plays on the phone only.", fontSize = 12.sp)
                        listOf(1 to "1 hour", 3 to "3 hours", 6 to "6 hours (recommended)", 12 to "12 hours").forEach { (h, l) ->
                            TextButton(onClick = { vm.enableSharing(true, h); askHours = false }) { Text(l, fontWeight = if (h == 6) FontWeight.Bold else FontWeight.Normal) } }
                        TextButton(onClick = { vm.enableSharing(true, 0); askHours = false }) { Text("♾ Indefinitely") }
                        Text("⚠️ Without a limit the phone keeps streaming and the Wi-Fi awake. Keep it plugged in to avoid draining the battery.", fontSize = 12.sp, color = MelonRed)
                    } }
                )
                Switch(vm.sharing, { if (it) askHours = true else vm.enableSharing(false) }, colors = SwitchDefaults.colors(checkedTrackColor = RindGreen))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Keep music at full volume", fontWeight = FontWeight.Bold)
                    Text(if (vm.ignoreFocus) "Other apps and GPS voice never pause or lower the music" else "Music pauses/ducks like a normal player", fontSize = 12.sp)
                }
                Switch(vm.ignoreFocus, { vm.updateIgnoreFocus(it) }, colors = SwitchDefaults.colors(checkedTrackColor = RindGreen))
            }
            val micAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
                if (ok) vm.setDuck(true) else vm.message = "Microphone access is needed to hear when people talk"
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("🗣 Lower music when people talk", fontWeight = FontWeight.Bold)
                        Text(if (!vm.duckOn) "Off. Uses the microphone to hear passengers talking and lowers the music slightly until they stop. Nothing is recorded."
                            else if (vm.duckTalking) "Hearing talking, music lowered" else "On, listening while music plays", fontSize = 12.sp, color = Muted)
                    }
                    Switch(vm.duckOn, { on ->
                        if (!on) vm.setDuck(false)
                        else if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) vm.setDuck(true)
                        else micAsk.launch(android.Manifest.permission.RECORD_AUDIO)
                    }, colors = SwitchDefaults.colors(checkedTrackColor = RindGreen))
                }
                if (vm.duckOn) {
                    Text("Sensitivity (higher reacts to quieter voices)", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    Slider(vm.duckSens, { vm.updateDuckSens(it) }, colors = SliderDefaults.colors(thumbColor = RindGreen, activeTrackColor = RindGreen, inactiveTrackColor = MintTint))
                    Text("Lower the music by ${(vm.duckDepth * 100).toInt()}%", fontSize = 12.sp)
                    Slider(vm.duckDepth, { vm.updateDuckDepth(it) }, valueRange = 0.1f..0.7f, colors = SliderDefaults.colors(thumbColor = MelonRed, activeTrackColor = MelonRed, inactiveTrackColor = PinkTint))
                }
            }
            val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addLibFolder) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Text("📁 Music folders", fontWeight = FontWeight.Bold)
                Text(if (vm.libFolders.isEmpty()) "None chosen: the player sees all music on the phone. Add folders to limit it to just those (also what DLNA shares)." else "Only these folders are used:", fontSize = 12.sp, color = Muted)
                vm.libFolders.forEach { f -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.removePrefix("/storage/emulated/0/"), Modifier.weight(1f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { vm.removeLibFolder(f) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("✕") }
                } }
                TextButton(onClick = { folderPicker.launch(null) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("➕ Add folder") }
            }
            val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addVideoFolder) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Text("🎬 Share video folders (DLNA)", fontWeight = FontWeight.Bold)
                Text(if (vm.videoFolders.isEmpty()) "No video shared. Add a folder and its videos appear under \"Videos\" in the DLNA server (needs Share on)." else "Videos in these folders are shared:", fontSize = 12.sp, color = Muted)
                vm.videoFolders.forEach { f -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.removePrefix("/storage/emulated/0/"), Modifier.weight(1f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { vm.removeVideoFolder(f) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("✕") }
                } }
                TextButton(onClick = { videoPicker.launch(null) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("➕ Add video folder") }
            }
            var showBad by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PinkTint).padding(12.dp)) {
                Text("⚠️ Damaged songs", fontWeight = FontWeight.Bold)
                Text(vm.scanStatus ?: if (vm.bad.isEmpty()) "No damaged songs flagged" else "${vm.bad.size} unplayable or unfinished song(s) flagged", fontSize = 12.sp, color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.scanDamaged() }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("🔎 Scan now") }
                    TextButton(onClick = { showBad = true }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("📋 View / remove (${vm.bad.size})") }
                }
            }
            if (showBad) DamagedDialog(vm) { showBad = false }
            var pickCountry by remember { mutableStateOf(false) }
            TextButton(onClick = { pickCountry = true }, contentPadding = PaddingValues(0.dp)) {
                Text("📻 Radio countries (${vm.favCountries.size}) ▸", fontWeight = FontWeight.Bold)
            }
            if (pickCountry) CountryPicker(vm) { pickCountry = false }
            Text("Look & feel", fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                UiStyle.values().forEach { st -> FilterChip(selected = vm.style == st, onClick = { vm.updateStyle(st) }, label = { Text(st.label) }) }
            }
            Text(vm.style.blurb, fontSize = 12.sp, color = Muted)
            Text("Version ${vm.versionName}", fontSize = 12.sp, color = Muted)
            Text("Output (when casting)", fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(Output.PHONE to "📱 Phone", Output.DLNA to "📺 DLNA", Output.BOTH to "Both").forEach { (m, l) ->
                    FilterChip(selected = vm.outputMode == m, onClick = { vm.setOutput(m) }, label = { Text(l) })
                }
            }
        } }
    )
}

@Composable
fun RadioTab(vm: AppVm) {
    LaunchedEffect(Unit) { vm.loadStations() }
    var pick by remember { mutableStateOf(false) }
    if (pick) CountryPicker(vm) { pick = false }
    var q by rememberSaveable { mutableStateOf("") }
    var onlyFav by rememberSaveable { mutableStateOf(false) }
    var dlnaFor by remember { mutableStateOf<RadioStation?>(null) }
    dlnaFor?.let { st -> AlertDialog(
        onDismissRequest = { dlnaFor = null }, confirmButton = { TextButton(onClick = { dlnaFor = null }) { Text("Close") } },
        title = { Text("📺 ${st.name} on DLNA") },
        text = { Column {
            Text("Streams this station to the DLNA player only. The phone keeps playing whatever it is playing.", fontSize = 12.sp)
            if (vm.scanning) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Looking for renderers…") }
            else if (vm.renderers.isEmpty()) Text("No players found. Make sure they are on, then refresh.")
            vm.renderers.forEach { r -> TextButton(onClick = { vm.castRadio(st, r); dlnaFor = null }) { Text("📺 ${r.name}") } }
            if (!vm.scanning) TextButton(onClick = { vm.scanRenderers() }) { Text("↻ Refresh") }
        } }
    ) }
    val shown = remember(vm.stations, q, onlyFav, vm.radioFavs) {
        vm.stations.filter { (!onlyFav || it.name in vm.radioFavs) && (q.isBlank() || it.name.contains(q, true)) }
            .let { l -> if (onlyFav) l else l.sortedByDescending { it.name in vm.radioFavs } }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(20.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), placeholder = { Text("Search radio…", fontSize = 14.sp) })
            Spacer(Modifier.width(6.dp))
            ToggleBtn(if (onlyFav) "❤️" else "🤍", onlyFav) { onlyFav = !onlyFav }
        }
        vm.radioOnDlna?.let { n -> Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("📺 ${vm.radioRenderer?.name ?: ""}: $n", Modifier.weight(1f), fontSize = 12.sp, color = RindGreen, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = vm::stopRadioDlna) { Text("⏹ Stop") }
        } }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            vm.favCountries.forEach { cc ->
                FilterChip(selected = cc in vm.activeCountries, onClick = { vm.toggleActiveCountry(cc) }, modifier = Modifier.height(30.dp), label = { Text("${Radio.flag(cc)} ${Radio.countryName(cc)}", fontSize = 12.sp) })
            }
            AssistChip(onClick = { pick = true }, modifier = Modifier.height(30.dp), label = { Text("＋ Countries", fontSize = 12.sp) })
        }
        when {
            vm.radioLoading && shown.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = MelonRed) }
            vm.radioError != null && shown.isEmpty() -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(vm.radioError!!); TextButton(onClick = { vm.loadStations(true) }) { Text("↻ Retry") }
            }
            shown.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { Text("No stations") }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.name }) { st ->
                    val sel = vm.variantIndex(st)
                    Column(Modifier.fillMaxWidth().clickable { vm.playStation(st, shown) }.padding(horizontal = 12.dp, vertical = 3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(st.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("📺", fontSize = 17.sp, modifier = Modifier.clickable {
                                val r = vm.radioRenderer
                                if (r != null) vm.castRadio(st, r) else { dlnaFor = st; vm.scanRenderers() }
                            }.padding(4.dp))
                            Text(if (st.name in vm.radioFavs) "❤️" else "🤍", fontSize = 17.sp, modifier = Modifier.clickable { vm.toggleRadioFav(st) }.padding(4.dp))
                        }
                        if (st.variants.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            st.variants.forEachIndexed { i, v ->
                                FilterChip(selected = i == sel, onClick = { vm.pickVariant(st, i) }, modifier = Modifier.height(28.dp), label = { Text(v.label, fontSize = 11.sp) })
                            }
                        } else Text(st.variants[0].label, fontSize = 11.sp, color = Muted)
                    }
                    HorizontalDivider(color = PinkTint, thickness = 0.5.dp)
                }
            }
        }
    }
}

@Composable
fun CountryPicker(vm: AppVm, dismiss: () -> Unit) {
    var q by remember { mutableStateOf("") }
    val all = remember(q) { Radio.countries.filter { q.isBlank() || it.second.contains(q, true) } }
    AlertDialog(
        onDismissRequest = dismiss, confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
        title = { Text("🌍 Radio countries") },
        text = { LazyColumn(Modifier.heightIn(max = 460.dp)) {
            item {
                Text("Quick add", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Radio.groups.forEach { (l, ccs) -> AssistChip(onClick = { vm.addCountries(ccs) }, label = { Text(l) }) }
                }
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, placeholder = { Text("Search country…") })
                if (q.isBlank() && vm.favCountries.isNotEmpty()) Text("⭐ Favourites", Modifier.padding(top = 10.dp), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            if (q.isBlank()) items(vm.favCountries) { cc -> CountryRow(vm, cc, Radio.countryName(cc)) }
            item { Text("All countries", Modifier.padding(top = 10.dp), fontWeight = FontWeight.Bold, fontSize = 13.sp) }
            items(all) { (cc, name) -> CountryRow(vm, cc, name) }
        } }
    )
}

@Composable
private fun CountryRow(vm: AppVm, cc: String, name: String) {
    val fav = cc in vm.favCountries
    Row(Modifier.fillMaxWidth().clickable { vm.toggleFavCountry(cc) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${Radio.flag(cc)}  $name", Modifier.weight(1f), fontWeight = if (fav) FontWeight.Bold else FontWeight.Normal)
        Text(if (fav) "⭐" else "☆", fontSize = 20.sp)
    }
}

@Composable
fun BoostDialog(vm: AppVm, dismiss: () -> Unit) {
    val s = vm.current
    AlertDialog(
        onDismissRequest = dismiss, confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
        title = { Text("🔊 Volume boost") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (vm.isRadio) "Boost in dB, for quiet stations. Remembered for \"${s?.title}\"." else "Boost in dB, for quiet songs. Applies to your music.", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Boost.steps.forEach { db -> FilterChip(selected = vm.boostDb == db, onClick = { vm.setBoost(db) }, label = { Text(if (db == 0) "Off" else "+$db") }) }
            }
            Text("⚠️ High boost can distort or clip. Turn the phone volume down first, then raise the boost step by step.", fontSize = 12.sp, color = Muted)
        } }
    )
}


@Composable
fun DamagedDialog(vm: AppVm, dismiss: () -> Unit) {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<List<Song>>(emptyList()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) { vm.unflag(pending.map { it.key }); vm.loadLibrary() }
    }
    fun remove(list: List<Song>) {
        if (list.isEmpty()) return
        pending = list
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val pi = android.provider.MediaStore.createDeleteRequest(ctx.contentResolver, list.map { it.uri })
                launcher.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                list.forEach { ctx.contentResolver.delete(it.uri, null, null) }
                vm.unflag(list.map { it.key }); vm.loadLibrary()
            }
        } catch (e: Exception) { vm.message = "Could not remove: ${e.message}" }
    }
    val items = vm.badSongs
    AlertDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { vm.scanDamaged() }) { Text("🔎 Scan again") } },
        title = { Text("⚠️ Damaged songs") },
        text = {
            Column {
                Text("These files are empty, cut short or look like unfinished downloads, so they cannot be played. Re-download them or remove them from the phone. Flagged songs are skipped automatically.", fontSize = 12.sp, color = Muted)
                vm.scanStatus?.let { Text(it, fontSize = 12.sp, color = Muted) }
                if (items.isEmpty()) Text("Nothing flagged 🎉", Modifier.padding(vertical = 12.dp))
                else {
                    TextButton(onClick = { remove(items) }) { Text("🗑 Remove all ${items.size} from the phone", color = MelonRed) }
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(items, key = { it.key }) { s ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text(s.path?.substringBeforeLast('/')?.substringAfterLast('/') ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = Muted)
                                }
                                TextButton(onClick = { vm.unflag(listOf(s.key)) }, contentPadding = PaddingValues(4.dp)) { Text("Ignore", fontSize = 12.sp) }
                                TextButton(onClick = { remove(listOf(s)) }, contentPadding = PaddingValues(4.dp)) { Text("🗑", fontSize = 16.sp) }
                            }
                        }
                    }
                }
            }
        }
    )
}


/** Asks "delete this song from the phone?", then lets Android confirm the deletion (the system always asks once more). */
@Composable
fun DeleteSongHost(vm: AppVm) {
    val ctx = LocalContext.current
    val song = vm.deleteTarget
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val s = vm.deleteTarget
        if (s != null && r.resultCode == android.app.Activity.RESULT_OK) {
            // Android 10 only grants permission; the delete itself still has to be repeated.
            if (android.os.Build.VERSION.SDK_INT == 29) runCatching { ctx.contentResolver.delete(s.uri, null, null) }
            vm.songDeleted(s)
        }
        vm.deleteTarget = null
    }
    if (song == null) return
    var launched by rememberSaveable(song.key) { mutableStateOf(false) }
    if (launched) return
    AlertDialog(
        onDismissRequest = { vm.deleteTarget = null },
        title = { Text("🗑 Delete song?") },
        text = { Text("\"${song.title}\" will be deleted from this phone for good. Use it for songs that are not good.") },
        dismissButton = { TextButton(onClick = { vm.deleteTarget = null }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = {
                vm.releaseForDelete(listOf(song))
                if (canDeleteDirect()) { vm.deleteFilesDirect(listOf(song), true); vm.deleteTarget = null; return@TextButton }
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        val pi = android.provider.MediaStore.createDeleteRequest(ctx.contentResolver, listOf(song.uri))
                        launched = true
                        launcher.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                    } else if (ctx.contentResolver.delete(song.uri, null, null) > 0) {
                        vm.songDeleted(song); vm.deleteTarget = null
                    } else { vm.message = "Could not delete \"${song.title}\""; vm.deleteTarget = null }
                } catch (e: SecurityException) {
                    val rse = if (android.os.Build.VERSION.SDK_INT >= 29) e as? android.app.RecoverableSecurityException else null
                    if (rse != null) {
                        launched = true
                        launcher.launch(androidx.activity.result.IntentSenderRequest.Builder(rse.userAction.actionIntent.intentSender).build())
                    } else { vm.message = "Not allowed to delete this file"; vm.deleteTarget = null }
                } catch (e: Exception) { vm.message = "Could not delete: ${e.message}"; vm.deleteTarget = null }
            }) { Text("Delete", color = MelonRed) }
        }
    )
}


/** Lists groups of duplicate songs with the full location of every copy. The suggested copy to keep is marked; the rest are pre-selected for deletion. */
@Composable
fun DuplicatesDialog(vm: AppVm, dismiss: () -> Unit) {
    val ctx = LocalContext.current
    val groups = vm.duplicates
    var userKeep by remember { mutableStateOf(setOf<String>()) }
    var pending by remember { mutableStateOf<List<Song>>(emptyList()) }
    var confirm by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) vm.songsDeleted(pending)
    }
    fun doDelete(list: List<Song>) {
        if (list.isEmpty()) return
        pending = list
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val pi = android.provider.MediaStore.createDeleteRequest(ctx.contentResolver, list.map { it.uri })
                launcher.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                list.forEach { ctx.contentResolver.delete(it.uri, null, null) }
                vm.songsDeleted(list)
            }
        } catch (e: Exception) { vm.message = "Could not delete: ${e.message}" }
    }
    fun kb(n: Long) = if (n <= 0) "?" else if (n >= 1_048_576) "%.1f MB".format(n / 1_048_576.0) else "${n / 1024} KB"
    val sel = groups.flatMap { g -> g.songs.filter { it.key != g.keep.key && it.key !in userKeep } }
    AlertDialog(
        onDismissRequest = dismiss,
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { vm.findDuplicates() }) { Text("🔎 Search again") } },
        title = { Text("👯 Duplicate songs") },
        text = {
            Column {
                Text("Songs with the same title, artist and length. For each group the best copy (biggest file, clean name) is suggested to keep ✅. Untick any copy you want to keep.", fontSize = 12.sp, color = Muted)
                vm.dupStatus?.let { Text(it, fontSize = 12.sp, color = Muted) }
                if (groups.isNotEmpty()) {
                    TextButton(onClick = { confirm = true }, enabled = sel.isNotEmpty()) {
                        Text("🗑 Delete ${sel.size} selected…", color = if (sel.isNotEmpty()) MelonRed else Muted)
                    }
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(groups, key = { g -> g.keep.key }) { g ->
                            Column(Modifier.padding(vertical = 6.dp)) {
                                Text(g.keep.title + if (g.keep.artist.isNotEmpty()) " — " + g.keep.artist else "", fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                g.songs.forEach { s ->
                                    val isKeep = s.key == g.keep.key
                                    val del = !isKeep && s.key !in userKeep
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = del, onCheckedChange = { c ->
                                            if (!isKeep) userKeep = if (c) userKeep - s.key else userKeep + s.key
                                        }, enabled = !isKeep)
                                        Column(Modifier.weight(1f)) {
                                            Text((if (isKeep) "✅ Keep · " else "Delete · ") + kb(g.sizes[s.key] ?: 0) + (if (s.durationMs > 0) " · ${fmt(s.durationMs)}" else ""), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (isKeep) Color(0xFF2E7D32) else MelonRed)
                                            Text(s.path ?: s.uri.toString(), fontSize = 11.sp, color = Muted)
                                        }
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    )
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete ${sel.size} duplicate file(s)?") },
        text = { Text("The copies marked Delete will be removed from the phone. The suggested copy of each song stays. Android will ask you to confirm once more.") },
        confirmButton = { TextButton(onClick = { confirm = false; doDelete(sel) }) { Text("Delete", color = MelonRed) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}


@Composable
fun RelinkDialog(vm: AppVm, r: RelinkResult) {
    val picked = remember(r) { mutableStateListOf<Int>().apply { addAll(r.items.indices.filter { r.items[it].confident }) } }
    AlertDialog(
        onDismissRequest = { vm.relink = null },
        title = { Text("🔎 Relink results") },
        text = { Column {
            Text("Scanned ${r.scanned} songs: ${r.items.count { it.confident }} clear matches, ${r.items.count { !it.confident }} to check, ${r.notFound} not found.", fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                itemsIndexed(r.items) { i, it ->
                    Row(Modifier.fillMaxWidth().clickable { if (i in picked) picked.remove(i) else picked.add(i) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(i in picked, { c -> if (c) picked.add(i) else picked.remove(i) })
                        Column(Modifier.weight(1f)) {
                            Text(it.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("→ ${it.song.path ?: it.song.title}" + if (it.confident) "" else "  (check artist/duration)", fontSize = 11.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } },
        confirmButton = { TextButton(enabled = picked.isNotEmpty(), onClick = { vm.applyRelink(picked.map { r.items[it] }) }) { Text("Apply ${picked.size}") } },
        dismissButton = { TextButton(onClick = { vm.relink = null }) { Text("Cancel") } }
    )
}

/** Delete several selected songs at once: ask, then let Android confirm. */
@Composable
fun BulkDeleteHost(vm: AppVm, done: () -> Unit) {
    val ctx = LocalContext.current
    val list = vm.bulkDelete
    var pending by remember { mutableStateOf<List<Song>>(emptyList()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) vm.songsDeleted(pending, "song(s)")
        vm.bulkDelete = null; done()
    }
    if (list == null) return
    val ok = list.filter { vm.canDelete(it) }
    AlertDialog(
        onDismissRequest = { vm.bulkDelete = null },
        title = { Text("🗑 Delete ${ok.size} song(s)?") },
        text = { Text(if (ok.isEmpty()) "None of the selected items can be deleted from here." else "They will be deleted from this phone for good. Android will ask you to confirm once more.") },
        dismissButton = { TextButton(onClick = { vm.bulkDelete = null }) { Text("Cancel") } },
        confirmButton = { TextButton(enabled = ok.isNotEmpty(), onClick = {
            pending = ok; vm.releaseForDelete(ok)
            if (canDeleteDirect()) { vm.deleteFilesDirect(ok, false); vm.bulkDelete = null; done(); return@TextButton }
            try {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val pi = android.provider.MediaStore.createDeleteRequest(ctx.contentResolver, ok.map { it.uri })
                    vm.bulkDelete = emptyList() // hides this dialog, result arrives in the launcher
                    launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else { ok.forEach { ctx.contentResolver.delete(it.uri, null, null) }; vm.songsDeleted(ok, "song(s)"); vm.bulkDelete = null; done() }
            } catch (e: Exception) { vm.message = "Could not delete: ${e.message}"; vm.bulkDelete = null }
        }) { Text("Delete", color = MelonRed) } }
    )
}
