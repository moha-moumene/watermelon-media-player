package com.watermelon.desktop

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import javax.swing.JFileChooser

private fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

private val tabs = listOf("🎵" to "Songs", "📁" to "Folders", "❤️" to "Favs", "📻" to "Radio", "⚙️" to "Settings")

@Composable
fun WatermelonApp(st: AppState) {
    var tab by remember { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(st.message) { st.message?.let { snack.showSnackbar(it); st.message = null } }
    LaunchedEffect(st.engine.error) { st.engine.error?.let { snack.showSnackbar(it); st.engine.error = null } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Row(Modifier.fillMaxWidth().background(MelonRed).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource("ic_watermelon.png"), null, Modifier.size(34.dp))
                Spacer(Modifier.width(8.dp))
                Text("Watermelon", color = Color.White, fontWeight = FontWeight.Black, fontSize = 20.sp)
                Text(" Media Player", color = Color(0xFFFFD6DB), fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
        },
        bottomBar = { PlayerBar(st.engine) }
    ) { pad ->
        Row(Modifier.padding(pad).fillMaxSize()) {
            NavigationRail(containerColor = Color.White) {
                tabs.forEachIndexed { i, (e, l) ->
                    NavigationRailItem(
                        selected = tab == i, onClick = { tab = i }, icon = { Text(e, fontSize = 22.sp) }, label = { Text(l) },
                        colors = NavigationRailItemDefaults.colors(indicatorColor = PinkTint, selectedTextColor = MelonRed)
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                when (tab) {
                    0 -> SongsTab(st, st.songs, true)
                    1 -> FoldersTab(st)
                    2 -> SongsTab(st, st.favSongs, false)
                    3 -> RadioTab(st)
                    4 -> SettingsTab(st)
                }
            }
        }
    }
}

@Composable
fun Empty(emoji: String, text: String) = Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Text(emoji, fontSize = 56.sp); Text(text, color = Seed)
}

@Composable
fun SongsTab(st: AppState, list: List<Song>, searchable: Boolean) {
    var q by remember { mutableStateOf("") }
    val shown = remember(list, q) { if (q.isBlank()) list else list.filter { it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true) } }
    Column(Modifier.fillMaxSize()) {
        if (searchable) OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(12.dp), singleLine = true, placeholder = { Text("🔍 Search songs") }, shape = RoundedCornerShape(24.dp))
        when {
            st.scanning && list.isEmpty() -> Empty("🍉", "Scanning your music folders…")
            shown.isEmpty() -> Empty(if (searchable) "🍉" else "❤️", if (searchable) "No songs found. Add a music folder in Settings." else "No favourites yet. Click the heart next to a song!")
            else -> {
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { st.playSongs(shown, 0) }) { Text("▶ Play all") }
                    OutlinedButton(onClick = { st.engine.toggleShuffle().also { if (!st.engine.shuffle) st.engine.toggleShuffle() }; st.playSongs(shown, shown.indices.random()) }) { Text("🔀 Shuffle") }
                    if (st.scanning) Text("Scanning…", Modifier.padding(start = 8.dp).align(Alignment.CenterVertically), color = Color.Gray)
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(shown, key = { _, s -> s.key }) { i, s -> SongRow(st, s) { st.playSongs(shown, i) } }
                }
            }
        }
    }
}

@Composable
fun SongRow(st: AppState, s: Song, onPlay: () -> Unit) {
    val playing = st.engine.current?.id == s.key
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).clip(RoundedCornerShape(18.dp))
            .background(if (playing) PinkTint else Color.Transparent).clickable(onClick = onPlay).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(if (playing) MelonRed else MintTint), Alignment.Center) {
            Text(if (playing) "♪" else s.title.take(1).uppercase(), color = if (playing) Color.White else RindGreen, fontWeight = FontWeight.Black, fontSize = 18.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Text(s.artist + (if (s.album.isNotBlank()) "  ·  ${s.album}" else "") + (if (s.durationMs > 0) "  ·  ${fmt(s.durationMs)}" else ""), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = Color.Gray)
        }
        TextButton(onClick = { st.engine.playNext(s.toTrack()) }, contentPadding = PaddingValues(6.dp)) { Text("⏭ Next", fontSize = 12.sp) }
        TextButton(onClick = { st.toggleFav(s) }, contentPadding = PaddingValues(4.dp)) { Text(if (st.isFav(s)) "❤️" else "🤍", fontSize = 18.sp) }
    }
}

@Composable
fun FoldersTab(st: AppState) {
    var open by remember { mutableStateOf<String?>(null) }
    val groups = remember(st.songs) { st.songs.groupBy { it.folder }.toList().sortedBy { it.first.substringAfterLast('/').lowercase() } }
    val sel = open?.let { o -> groups.firstOrNull { it.first == o } }
    if (sel == null) {
        if (groups.isEmpty()) Empty("📁", "No folders yet. Add a music folder in Settings.")
        else LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(groups, key = { _, g -> g.first }) { _, (path, list) ->
                Row(Modifier.fillMaxWidth().clickable { open = path }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("📁", fontSize = 24.sp); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(path.substringAfterLast('/'), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${list.size} songs  ·  $path", fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    } else {
        val list = remember(sel) { sel.second.sortedBy { it.file.name.lowercase() } }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { open = null }) { Text("← Folders") }
                Button(onClick = { st.playSongs(list, 0) }) { Text("▶ Play folder") }
                Text(sel.first.substringAfterLast('/'), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            LazyColumn(Modifier.fillMaxSize()) { itemsIndexed(list, key = { _, s -> s.key }) { i, s -> SongRow(st, s) { st.playSongs(list, i) } } }
        }
    }
}

@Composable
fun RadioTab(st: AppState) {
    var q by remember { mutableStateOf("") }
    var stations by remember { mutableStateOf<List<Station>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var showFavs by remember { mutableStateOf(false) }
    var countries by remember { mutableStateOf<List<Country>>(emptyList()) }
    var pickCountry by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { countries = Radio.countries() } }
    val code = st.radioCountry
    val cur = countries.firstOrNull { it.iso_3166_1.equals(code, true) }
    LaunchedEffect(q, code) {
        kotlinx.coroutines.delay(if (q.isEmpty()) 0 else 400)
        loading = true; err = null
        try { stations = Radio.search(q, code) } catch (e: Exception) { err = "Couldn't load stations: ${e.message}" }
        loading = false
    }
    val shown = if (showFavs) st.radioFavs else stations
    if (pickCountry) CountryDialog(st, countries) { pickCountry = false }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(q, { q = it; showFavs = false }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Search ${cur?.name ?: if (code.isBlank()) "worldwide" else code} radio…") }, shape = RoundedCornerShape(24.dp))
            OutlinedButton(onClick = { pickCountry = true }) { Text("${cur?.flag ?: "🌍"} ${cur?.name ?: if (code.isBlank()) "All countries" else code} ▾") }
            FilterChip(showFavs, { showFavs = !showFavs }, { Text("❤️ Saved") })
        }
        if (st.favCountries.isNotEmpty()) Row(Modifier.padding(horizontal = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            st.favCountries.forEach { fc ->
                val c = countries.firstOrNull { it.iso_3166_1 == fc }
                FilterChip(code.equals(fc, true), { st.selectCountry(fc); showFavs = false }, { Text("${c?.flag ?: "⭐"} ${c?.name ?: fc}") })
            }
        }
        if (loading && !showFavs) LinearProgressIndicator(Modifier.fillMaxWidth(), color = MelonRed)
        err?.let { if (!showFavs) Text(it, Modifier.padding(16.dp), color = MelonRed) }
        if (shown.isEmpty() && !loading && err == null) Empty("📻", if (showFavs) "No saved stations yet." else "No stations found.")
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(shown, key = { _, s -> s.stationuuid }) { _, s ->
                val playing = st.engine.current?.id == "radio:${s.stationuuid}"
                Row(
                    Modifier.fillMaxWidth().background(if (playing) PinkTint else Color.Transparent).clickable { st.playStation(s) }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name.trim(), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.detail, fontSize = 12.sp, color = Color.Gray)
                    }
                    TextButton(onClick = { st.toggleRadioFav(s) }) { Text(if (st.isRadioFav(s)) "❤️" else "🤍", fontSize = 18.sp) }
                }
                HorizontalDivider(color = PinkTint)
            }
        }
    }
}

@Composable
fun CountryDialog(st: AppState, countries: List<Country>, dismiss: () -> Unit) {
    var f by remember { mutableStateOf("") }
    val shown = remember(countries, f, st.favCountries) {
        countries.filter { it.name.contains(f, true) || it.iso_3166_1.equals(f, true) }
            .sortedWith(compareByDescending<Country> { it.iso_3166_1 in st.favCountries }.thenBy { it.name.lowercase() })
    }
    AlertDialog(
        onDismissRequest = dismiss, confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        title = { Text("Radio country") },
        text = {
            Column(Modifier.width(420.dp)) {
                OutlinedTextField(f, { f = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("🔍 Search countries") })
                Row(Modifier.fillMaxWidth().clickable { st.selectCountry(""); dismiss() }.padding(vertical = 10.dp, horizontal = 4.dp)) {
                    Text("🌍  All countries", fontWeight = if (st.radioCountry.isBlank()) FontWeight.Bold else FontWeight.Normal)
                }
                if (countries.isEmpty()) Text("Loading countries…", color = Color.Gray, modifier = Modifier.padding(8.dp))
                LazyColumn(Modifier.height(380.dp)) {
                    itemsIndexed(shown, key = { _, c -> c.iso_3166_1 }) { _, c ->
                        val sel = c.iso_3166_1.equals(st.radioCountry, true)
                        Row(
                            Modifier.fillMaxWidth().background(if (sel) PinkTint else Color.Transparent).clickable { st.selectCountry(c.iso_3166_1); dismiss() }.padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${c.flag}  ${c.name}", Modifier.weight(1f), fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${c.stationcount}", fontSize = 12.sp, color = Color.Gray)
                            TextButton(onClick = { st.toggleFavCountry(c.iso_3166_1) }) { Text(if (c.iso_3166_1 in st.favCountries) "⭐" else "☆", fontSize = 18.sp) }
                        }
                    }
                }
            }
        }
    )
}

@Composable
fun SettingsTab(st: AppState) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Music folders", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        st.folders.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { st.removeFolder(p) }) { Text("Remove") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val fc = JFileChooser(System.getProperty("user.home")).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Choose a music folder" }
                if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) st.addFolder(fc.selectedFile)
            }) { Text("＋ Add folder") }
            OutlinedButton(onClick = { st.rescan() }) { Text(if (st.scanning) "Scanning…" else "Rescan") }
        }
        Text("${st.songs.size} songs found", color = Color.Gray)
        HorizontalDivider()
        Text("Share on Wi-Fi (DLNA / UPnP)", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(st.sharing, { st.applySharing(it) }); Spacer(Modifier.width(12.dp))
            Text(if (st.sharing) "Sharing as \"${Upnp.friendlyName}\" while the app is open" else "Off. Turn on to let TVs, speakers and other apps browse and play this library.")
        }
        Text("macOS may ask to allow incoming network connections the first time. Choose Allow.", fontSize = 12.sp, color = Color.Gray)
    }
}

@Composable
fun PlayerBar(e: Engine) {
    val t = e.current
    Surface(shadowElevation = 8.dp, color = Color.White) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(240.dp)) {
                Text(t?.title ?: "Nothing playing", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (t == null) "" else if (t.live) "📻 ${t.subtitle}" else t.subtitle, fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { e.toggleShuffle() }) { Text("🔀", fontSize = 18.sp, color = if (e.shuffle) MelonRed else Color.Gray) }
                TextButton(onClick = { e.prev() }) { Text("⏮", fontSize = 22.sp, color = MelonRed) }
                FilledIconButton(onClick = { e.toggle() }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = MelonRed)) { Text(if (e.playing) "⏸" else "▶", fontSize = 20.sp, color = Color.White) }
                TextButton(onClick = { e.next() }) { Text("⏭", fontSize = 22.sp, color = MelonRed) }
                TextButton(onClick = { e.cycleRepeat() }) { Text(if (e.repeat == 2) "🔂" else "🔁", fontSize = 18.sp, color = if (e.repeat == 0) Color.Gray else MelonRed) }
            }
            Spacer(Modifier.width(12.dp))
            if (t?.live == true) Text("LIVE", Modifier.weight(1f), color = MelonRed, fontWeight = FontWeight.Black)
            else {
                Text(fmt(e.positionMs), fontSize = 12.sp)
                var drag by remember { mutableStateOf<Float?>(null) }
                Slider(
                    value = drag ?: if (e.durationMs > 0) (e.positionMs.toFloat() / e.durationMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = { drag = it }, onValueChangeFinished = { drag?.let { e.seek((it * e.durationMs).toLong()) }; drag = null },
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp), enabled = t != null && e.durationMs > 0,
                    colors = SliderDefaults.colors(thumbColor = MelonRed, activeTrackColor = MelonRed, inactiveTrackColor = PinkTint)
                )
                Text(fmt(e.durationMs), fontSize = 12.sp)
            }
            Spacer(Modifier.width(12.dp))
            Text("🔊", fontSize = 16.sp)
            Slider(e.volume, { e.changeVolume(it) }, Modifier.width(110.dp), colors = SliderDefaults.colors(thumbColor = RindGreen, activeTrackColor = RindGreen, inactiveTrackColor = MintTint))
        }
    }
}
