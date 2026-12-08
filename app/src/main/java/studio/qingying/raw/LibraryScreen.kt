package studio.qingying.raw

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PhotoLibrary(model: EditorModel, modifier: Modifier = Modifier) {
    val active = model.catalog.albums.find { it.id == model.libraryAlbum }
    var selected by remember(active?.id) { mutableStateOf<Set<String>>(emptySet()) }
    var albumPicker by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(false) }
    var nameDialog by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var rateUri by remember { mutableStateOf<String?>(null) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.importPhotos(uris, model.libraryAlbum)
    }
    val photos = model.visiblePhotos
    fun openFiles() = import.launch(arrayOf("*/*"))
    fun toggle(uri: String) { selected = if (uri in selected) selected - uri else selected + uri }

    BackHandler(selected.isNotEmpty() || model.libraryAlbum != null) {
        if (selected.isNotEmpty()) selected = emptySet() else model.libraryAlbum = null
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text("清影图库", style = MaterialTheme.typography.titleLarge)
                Text("${photos.size} 张照片", style = MaterialTheme.typography.bodySmall)
            }
            val recent = model.recentPhoto
            if (recent != null && selected.isEmpty())
                TextButton(enabled = !model.busy, onClick = { model.open(Uri.parse(recent.uri), restore = true) }) { Text("继续编辑") }
            Button(onClick = ::openFiles, enabled = !model.busy) { Text("导入") }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { albumPicker = true }) {
                    Text(active?.name ?: "全部照片", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("  ▾")
                }
                DropdownMenu(albumPicker, { albumPicker = false }, Modifier.heightIn(max = 300.dp)) {
                    DropdownMenuItem(text = { Text("全部照片 · ${model.catalog.photos.size}") }, onClick = {
                        model.libraryAlbum = null; albumPicker = false
                    })
                    for (album in model.catalog.albums) DropdownMenuItem(
                        text = { Text("${album.name} · ${album.members.size}") },
                        onClick = { model.libraryAlbum = album.id; albumPicker = false })
                }
            }
            TextButton(onClick = { rename = false; nameDialog = true }) { Text("新建相册") }
            if (active != null) Box {
                TextButton(onClick = { manage = true }) { Text("管理") }
                DropdownMenu(manage, { manage = false }) {
                    DropdownMenuItem(text = { Text("重命名相册") }, onClick = { manage = false; rename = true; nameDialog = true })
                    DropdownMenuItem(text = { Text("删除相册") }, onClick = { manage = false; delete = true })
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(model.libraryQuery, { model.libraryQuery = it }, Modifier.weight(1f),
                placeholder = { Text("搜索文件名") }, singleLine = true)
            Box {
                val label = when {
                    model.libraryRating < 0 -> "星级"
                    model.libraryRating == 0 -> "未评分"
                    model.libraryExact -> "${model.libraryRating}★"
                    else -> "≥${model.libraryRating}★"
                }
                TextButton(onClick = { filter = true }) { Text(label) }
                DropdownMenu(filter, { filter = false }) {
                    Column(Modifier.width(248.dp).padding(horizontal = 10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextButton(onClick = { model.libraryRating = -1; filter = false }) { Text("全部星级") }
                            TextButton(onClick = { model.libraryRating = 0; filter = false }) { Text("未评分") }
                        }
                        HorizontalDivider()
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(!model.libraryExact, { model.libraryExact = false }, { Text("至少") })
                            FilterChip(model.libraryExact, { model.libraryExact = true }, { Text("仅") })
                        }
                        Row(Modifier.fillMaxWidth()) {
                            for (stars in 1..5) TextButton(onClick = {
                                model.libraryRating = stars
                                filter = false
                            }, modifier = Modifier.weight(1f).semantics { contentDescription = "筛选 ${stars} 星" },
                                contentPadding = PaddingValues(0.dp)) {
                                Text("${stars}★")
                            }
                        }
                    }
                }
            }
            Box {
                TextButton(onClick = { sort = true }) { Text("排序") }
                DropdownMenu(sort, { sort = false }) {
                    for (choice in LibrarySort.entries) DropdownMenuItem(text = { Text(choice.label) },
                        onClick = { model.librarySort = choice; sort = false })
                }
            }
        }
        if (selected.isNotEmpty()) {
            var arrange by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = emptySet() }) { Text("取消") }
                Text("已选 ${selected.size} 张", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { arrange = true }) { Text("加入相册") }
                if (active != null) TextButton(onClick = {
                    model.setAlbumMembership(active.id, selected, false); selected = emptySet()
                }) { Text("移出此相册") }
            }
            if (arrange) AlbumMembershipDialog(model, selected) { arrange = false }
        }
        if (photos.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                    Text(if (model.catalog.photos.isEmpty()) "导入照片开始编辑" else "当前没有匹配照片",
                        style = MaterialTheme.typography.titleMedium)
                    if (model.catalog.photos.isEmpty()) Text("普通照片与相机 RAW")
                    if (active != null && model.catalog.photos.isNotEmpty()) TextButton(onClick = { model.libraryAlbum = null }) {
                        Text("去全部照片选择")
                    }
                }
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(136.dp), Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(photos, key = LibraryPhoto::uri, contentType = { "photo" }) { photo ->
                    LibraryCard(model, photo, photo.uri in selected, {
                        if (selected.isNotEmpty()) toggle(photo.uri)
                        else model.open(Uri.parse(photo.uri), restore = true)
                    }, { toggle(photo.uri) }, { rateUri = photo.uri })
                }
            }
        }
    }
    if (nameDialog) {
        var name by remember { mutableStateOf(if (rename) active?.name.orEmpty() else "") }
        var error by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { nameDialog = false }, title = { Text(if (rename) "重命名相册" else "新建相册") },
            text = {
                OutlinedTextField(name, { name = it.take(60); error = false }, label = { Text("相册名称") },
                    singleLine = true, isError = error, supportingText = if (error) ({ Text("相册名称已存在") }) else null)
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val saved = if (rename && active != null) model.renameAlbum(active.id, name) else model.createAlbum(name)
                    if (saved) nameDialog = false else error = true
                }) { Text("保存") }
            }, dismissButton = { TextButton(onClick = { nameDialog = false }) { Text("取消") } })
    }
    if (delete && active != null) AlertDialog(onDismissRequest = { delete = false },
        title = { Text("删除相册「${active.name}」？") },
        text = { Text("相册中的照片仍可在全部照片中查看。") },
        confirmButton = { TextButton(onClick = { model.deleteAlbum(active.id); delete = false }) { Text("删除相册") } },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("取消") } })
    rateUri?.let { uri -> model.catalog.photos.find { it.uri == uri }?.let {
        RatingDialog(it, { rating -> model.rate(uri, rating) }, { rateUri = null })
    } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryCard(model: EditorModel, photo: LibraryPhoto, selected: Boolean, open: () -> Unit,
                        select: () -> Unit, rate: () -> Unit) {
    val thumbnail by produceState<Bitmap?>(null, photo.uri, model.thumbnailRevision(photo.uri)) { value = model.thumbnail(photo) }
    Surface(color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.24f)
                .combinedClickable(onClick = open, onLongClick = select, onLongClickLabel = "选择照片")
                .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                thumbnail?.let {
                    Image(it.asImageBitmap(), photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } ?: Text(photo.format.ifBlank { "照片" }, style = MaterialTheme.typography.labelLarge)
                if (selected) Surface(Modifier.align(Alignment.TopEnd).padding(5.dp), shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primary) {
                    Text("✓", Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    if (photo.format.isNotBlank()) Text(photo.format + if (photo.edited) " · 已编辑" else "",
                        maxLines = 1, style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = rate, modifier = Modifier.width(50.dp).semantics {
                    contentDescription = "${photo.name} · 评分 ${photo.rating} 星"
                }, contentPadding = PaddingValues(0.dp)) { Text(if (photo.rating == 0) "☆" else "${photo.rating}★") }
            }
        }
    }
}

@Composable
internal fun RatingDialog(photo: LibraryPhoto, rate: (Int) -> Unit, close: () -> Unit, albums: (() -> Unit)? = null) {
    AlertDialog(onDismissRequest = close, title = { Text("评分", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text(photo.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (stars in 1..5) TextButton(onClick = { rate(stars) }, modifier = Modifier.weight(1f).semantics {
                        contentDescription = "${stars} 星"
                    }, contentPadding = PaddingValues(0.dp)) {
                        Text(if (stars <= photo.rating) "★" else "☆", style = MaterialTheme.typography.headlineSmall)
                    }
                }
                TextButton(onClick = { rate(0) }) { Text("清除评分") }
                if (albums != null) TextButton(onClick = albums) { Text("加入相册") }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}

@Composable
internal fun AlbumMembershipDialog(model: EditorModel, photos: Set<String>, close: () -> Unit) {
    var newName by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text("加入相册") }, text = {
        Column {
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                for (album in model.catalog.albums) {
                    val included = photos.all { it in album.members }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(included, { model.setAlbumMembership(album.id, photos, it) })
                        Text(album.name)
                    }
                }
            }
            OutlinedTextField(newName, { newName = it.take(60); error = false }, label = { Text("新相册名称") },
                isError = error, singleLine = true)
            if (error) Text("相册名称已存在", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = newName.isNotBlank(), onClick = {
            if (model.createAlbum(newName)) {
                model.libraryAlbum?.let { model.setAlbumMembership(it, photos, true) }
                newName = ""
            } else error = true
        }) { Text("创建并加入") }
        TextButton(onClick = close) { Text("完成") }
    })
}
