package com.downvid.downvid.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.downvid.downvid.core.Settings
import com.downvid.downvid.extract.LinkParser

fun groupColor(g: TabGroup) = Color(GROUP_COLORS[g.color.coerceIn(GROUP_COLORS.indices)])

/** The name a group shows: its own, or "N tabs". */
fun groupLabel(g: TabGroup, count: Int) = g.title.ifBlank { if (count == 1) "1 tab" else "$count tabs" }

/** One card of the switcher's grid. */
private sealed interface Entry {
    val key: String

    data class One(val tab: BrowserTab) : Entry {
        override val key get() = "t${tab.id}"
    }

    data class Group(val group: TabGroup, val tabs: List<BrowserTab>) : Entry {
        override val key get() = "g${group.id}"
    }
}

/**
 * The tab switcher, as in Brave/Chrome: a grid of the tabs with their
 * pictures (normal or private), groups as one card of their tabs, a group's
 * own grid, and a selection mode to group or close several tabs.
 */
@Composable
internal fun TabSwitcher(model: BrowserModel) {
    val scheme = MaterialTheme.colorScheme
    var private by remember { mutableStateOf(model.current?.incognito == true) }
    var openGroupId by remember { mutableStateOf(model.switcherGroup) }
    var editing by remember { mutableStateOf<TabGroup?>(null) }
    var picking by remember { mutableStateOf<BrowserTab?>(null) }
    var selecting by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<Long>() }
    val group = openGroupId?.let { id -> model.groups.firstOrNull { it.id == id } }
    val hasPrivate = model.incognitoSupported || model.tabs.any { it.incognito }

    fun pick(t: BrowserTab) {
        model.select(t)
        model.hideSwitcher()
    }

    BackHandler {
        when {
            selecting -> { selecting = false; selected.clear() }
            group != null -> openGroupId = null
            else -> model.hideSwitcher()
        }
    }

    @Composable
    fun Grid(entries: List<Entry>, inGroup: Boolean, modifier: Modifier) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 156.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = modifier,
        ) {
            items(entries, key = { it.key }) { e ->
                when (e) {
                    is Entry.One -> TabCard(
                        model, e.tab,
                        current = e.tab === model.current,
                        selecting = selecting,
                        checked = e.tab.id in selected,
                        inGroupView = inGroup,
                        onClick = {
                            if (selecting) {
                                if (!selected.remove(e.tab.id)) selected += e.tab.id
                            } else {
                                pick(e.tab)
                            }
                        },
                        onPickGroup = { picking = e.tab },
                    )
                    is Entry.Group -> GroupCard(
                        model, e.group, e.tabs,
                        current = model.current?.groupId == e.group.id,
                        selecting = selecting,
                        checked = e.tabs.all { it.id in selected },
                        onClick = {
                            if (selecting) {
                                val ids = e.tabs.map { it.id }
                                if (ids.all { it in selected }) selected.removeAll(ids) else selected.addAll(ids - selected.toSet())
                            } else {
                                openGroupId = e.group.id
                            }
                        },
                        onEdit = { editing = e.group },
                    )
                }
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = scheme.surface) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            if (selecting) {
                SelectBar(
                    count = selected.size,
                    onDone = { selecting = false; selected.clear() },
                    onGroup = {
                        val tabs = model.tabs.filter { it.id in selected }
                        if (tabs.isNotEmpty()) {
                            val existing = tabs.firstNotNullOfOrNull { model.groupOf(it) }
                            if (existing != null) tabs.forEach { model.moveToGroup(it, existing) } else editing = model.newGroup(tabs)
                        }
                        selecting = false
                        selected.clear()
                    },
                    onClose = {
                        model.tabs.filter { it.id in selected }.forEach(model::close)
                        selecting = false
                        selected.clear()
                    },
                )
            } else {
                MainBar(
                    model, private, hasPrivate,
                    onMode = { private = it },
                    onNewGroup = {
                        val t = model.open(Settings.current.homePage.ifEmpty { null }, incognito = private, inNewTab = true)
                        editing = model.newGroup(listOf(t))
                        model.hideSwitcher()
                    },
                    onSelect = { selecting = true },
                    onClose = {
                        model.closeAll(incognito = private)
                        if (private) model.hideSwitcher()
                    },
                )
            }
            val entries: List<Entry> = buildList {
                val seen = HashSet<Long>()
                for (t in model.tabs) {
                    if (t.incognito != private) continue
                    val g = model.groupOf(t)
                    if (g == null) add(Entry.One(t)) else if (seen.add(g.id)) add(Entry.Group(g, model.tabsOf(g)))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (entries.isEmpty()) {
                    Text(
                        if (private) "No private tabs" else "No open tabs",
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    Grid(entries, inGroup = false, modifier = Modifier.fillMaxSize())
                }
            }
            // Brave's bottom bar in the switcher: the new tab button.
            Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                Surface(
                    onClick = {
                        model.open(Settings.current.homePage.ifEmpty { null }, incognito = private, inNewTab = true)
                        model.hideSwitcher()
                    },
                    shape = CircleShape,
                    color = scheme.primary,
                    shadowElevation = 3.dp,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = if (private) "New private tab" else "New tab" },
                ) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = scheme.onPrimary) }
                }
            }
        }

        // A group opens as a panel over the grid (Brave/Chrome's group dialog).
        if (group != null && !selecting) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(interactionSource = null, indication = null) { openGroupId = null }
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = if (group.incognito) Color(0xFF221F26) else scheme.surfaceContainerLow,
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null) {},
                ) {
                    Column {
                        GroupBar(
                            model, group,
                            onBack = { openGroupId = null },
                            onEdit = { editing = group },
                            onAdd = { model.newTabIn(group); model.hideSwitcher() },
                        )
                        Grid(model.tabsOf(group).map { Entry.One(it) }, inGroup = true, modifier = Modifier.heightIn(max = 560.dp))
                    }
                }
            }
        }
    }

    // A group emptied while shown (its tabs closed): back to the grid.
    LaunchedEffect(group == null) { if (group == null) openGroupId = null }

    editing?.let { g -> GroupDialog(model, g, onDismiss = { editing = null }) }
    picking?.let { t ->
        PickGroupDialog(
            model, t,
            onNew = {
                picking = null
                editing = model.newGroup(listOf(t))
            },
            onDismiss = { picking = null },
        )
    }
}

/** The tab-count square of the toolbars (Brave's tab switcher button). */
@Composable
internal fun TabCountIcon(count: Int, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Box(
        Modifier.size(22.dp).border(1.8.dp, tint, RoundedCornerShape(5.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) ":D" else "$count",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = tint,
        )
    }
}

@Composable
private fun MainBar(
    model: BrowserModel,
    private: Boolean,
    hasPrivate: Boolean,
    onMode: (Boolean) -> Unit,
    onNewGroup: () -> Unit,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = model::hideSwitcher) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to the page") }
        // Normal / private tabs, as icons over an indicator.
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
            @Composable
            fun ModeTab(on: Boolean, label: String, onClick: () -> Unit, icon: @Composable (Color) -> Unit) {
                val tint = if (on) scheme.primary else scheme.onSurfaceVariant
                Column(
                    Modifier
                        .width(72.dp)
                        .height(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClick)
                        .semantics { contentDescription = label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    icon(tint)
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.width(40.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (on) scheme.primary else Color.Transparent))
                }
            }
            ModeTab(!private, "Tabs", { onMode(false) }) { TabCountIcon(model.tabs.count { !it.incognito }, it) }
            if (hasPrivate) {
                ModeTab(private, "Private tabs", { onMode(true) }) { Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(24.dp), tint = it) }
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Menu") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                Item(Icons.Rounded.Workspaces, "New tab group") { menu = false; onNewGroup() }
                Item(Icons.Rounded.CheckCircle, "Select tabs") { menu = false; onSelect() }
                HorizontalDivider()
                Item(Icons.Rounded.Close, if (private) "Close all private tabs" else "Close all tabs") { menu = false; onClose() }
            }
        }
    }
}

@Composable
private fun GroupBar(model: BrowserModel, group: TabGroup, onBack: () -> Unit, onEdit: () -> Unit, onAdd: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val n = model.tabs.count { it.groupId == group.id }
    Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Rounded.Close, "Close the group") }
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(onClick = onEdit).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(groupColor(group)))
            Spacer(Modifier.width(10.dp))
            Text(groupLabel(group, n), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onAdd) { Icon(Icons.Rounded.Add, "New tab in group") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Group menu") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                Item(Icons.Rounded.Edit, "Edit group") { menu = false; onEdit() }
                Item(Icons.Rounded.LinkOff, "Ungroup") { menu = false; model.ungroup(group) }
                Item(Icons.Rounded.Close, "Close group") { menu = false; model.closeGroup(group) }
            }
        }
    }
}

@Composable
private fun SelectBar(count: Int, onDone: () -> Unit, onGroup: () -> Unit, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onDone) { Icon(Icons.Rounded.Close, "Cancel") }
        Text(
            if (count == 0) "Select tabs" else "$count selected",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
        TextButton(onClick = onGroup, enabled = count > 0) {
            Icon(Icons.Rounded.Workspaces, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Group")
        }
        TextButton(onClick = onClose, enabled = count > 0) { Text("Close") }
    }
}

@Composable
private fun TabCard(
    model: BrowserModel,
    tab: BrowserTab,
    current: Boolean,
    selecting: Boolean,
    checked: Boolean,
    inGroupView: Boolean,
    onClick: () -> Unit,
    onPickGroup: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val border = when {
        selecting && checked -> BorderStroke(3.dp, scheme.primary)
        current && !selecting -> BorderStroke(3.dp, scheme.primary)
        else -> BorderStroke(1.dp, scheme.outlineVariant)
    }
    Box {
        Column(
            Modifier
                .clip(shape)
                .border(border, shape)
                .background(if (tab.incognito) Color(0xFF2B2930) else scheme.surfaceContainerHigh)
                .combinedClickable(onClick = onClick, onLongClick = { if (!selecting) menu = true })
                .semantics { contentDescription = tab.label },
        ) {
            Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                TabIcon(tab, 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    tab.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (tab.incognito) Color.White else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selecting) {
                    Icon(
                        if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        if (checked) "Selected" else "Not selected",
                        tint = if (checked) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 10.dp).size(20.dp),
                    )
                } else {
                    IconButton(onClick = { model.close(tab) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Close, "Close tab", Modifier.size(18.dp), tint = if (tab.incognito) Color.White else scheme.onSurfaceVariant)
                    }
                }
            }
            Thumbnail(tab, Modifier.fillMaxWidth().aspectRatio(BrowserModel.THUMB_W / BrowserModel.THUMB_H.toFloat()))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            val g = model.groupOf(tab)
            val others = model.groups.any { it.incognito == tab.incognito && it.id != tab.groupId }
            if (g == null) {
                Item(Icons.Rounded.Workspaces, "Add to group…") { menu = false; onPickGroup() }
            } else {
                if (others) Item(Icons.Rounded.Workspaces, "Move to another group…") { menu = false; onPickGroup() }
                Item(Icons.Rounded.LinkOff, "Remove from group") { menu = false; model.moveToGroup(tab, null) }
            }
            if (!inGroupView || g != null) HorizontalDivider()
            Item(Icons.Rounded.Close, "Close tab") { menu = false; model.close(tab) }
        }
    }
}

@Composable
private fun GroupCard(
    model: BrowserModel,
    group: TabGroup,
    tabs: List<BrowserTab>,
    current: Boolean,
    selecting: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val color = groupColor(group)
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val border = when {
        selecting && checked -> BorderStroke(3.dp, scheme.primary)
        current && !selecting -> BorderStroke(3.dp, color)
        else -> BorderStroke(1.5.dp, color.copy(alpha = 0.6f))
    }
    Box {
        Column(
            Modifier
                .clip(shape)
                .border(border, shape)
                .background(if (group.incognito) Color(0xFF2B2930) else scheme.surfaceContainerHigh)
                .combinedClickable(onClick = onClick, onLongClick = { if (!selecting) menu = true }),
        ) {
            Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(8.dp))
                Text(
                    groupLabel(group, tabs.size),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (group.incognito) Color.White else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selecting) {
                    Icon(
                        if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        null,
                        tint = if (checked) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 10.dp).size(20.dp),
                    )
                } else {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.MoreVert, "Group menu", Modifier.size(18.dp), tint = if (group.incognito) Color.White else scheme.onSurfaceVariant)
                    }
                }
            }
            // Up to four of its tabs; "+N" for the rest.
            Column(
                Modifier.fillMaxWidth().aspectRatio(BrowserModel.THUMB_W / BrowserModel.THUMB_H.toFloat()).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (row in 0..1) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (col in 0..1) {
                            val i = row * 2 + col
                            val cell = Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(8.dp))
                            when {
                                i == 3 && tabs.size > 4 -> Box(cell.background(scheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                                    Text("+${tabs.size - 3}", style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant)
                                }
                                i < tabs.size -> Thumbnail(tabs[i], cell, small = true)
                                else -> Box(cell.background(scheme.surfaceContainer))
                            }
                        }
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            Item(Icons.Rounded.Edit, "Edit group") { menu = false; onEdit() }
            Item(Icons.Rounded.Add, "New tab in group") { menu = false; model.newTabIn(group); model.hideSwitcher() }
            Item(Icons.Rounded.LinkOff, "Ungroup") { menu = false; model.ungroup(group) }
            HorizontalDivider()
            Item(Icons.Rounded.Close, "Close group") { menu = false; model.closeGroup(group) }
        }
    }
}

/** The tab's picture, or its icon on a plain background. */
@Composable
private fun Thumbnail(tab: BrowserTab, modifier: Modifier, small: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val pic = tab.thumbnail
    if (pic != null) {
        Image(pic, null, modifier, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
    } else {
        Box(modifier.background(if (tab.incognito) Color(0xFF3A3740) else scheme.surfaceContainerLowest), contentAlignment = Alignment.Center) {
            val icon = tab.favicon
            if (icon != null) {
                Image(icon, null, Modifier.size(if (small) 20.dp else 36.dp).clip(RoundedCornerShape(6.dp)))
            } else {
                Icon(
                    if (tab.incognito) Icons.Rounded.VisibilityOff else Icons.Rounded.Public,
                    null,
                    Modifier.size(if (small) 20.dp else 36.dp),
                    tint = if (tab.incognito) Color.White.copy(alpha = 0.7f) else scheme.outline,
                )
            }
        }
    }
}

/** The site's icon, or a globe (a mask for private tabs). */
@Composable
internal fun TabIcon(tab: BrowserTab, size: Dp) {
    val icon = tab.favicon
    if (icon != null) {
        Image(icon, null, Modifier.size(size).clip(RoundedCornerShape(3.dp)))
    } else {
        Icon(
            if (tab.incognito) Icons.Rounded.VisibilityOff else Icons.Rounded.Public,
            null,
            Modifier.size(size),
            tint = if (tab.incognito) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Item(icon: ImageVector, text: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

/** Name and color of a group. */
@Composable
internal fun GroupDialog(model: BrowserModel, group: TabGroup, onDismiss: () -> Unit) {
    var name by remember(group.id) { mutableStateOf(group.title) }
    var color by remember(group.id) { mutableStateOf(group.color) }
    AlertDialog(
        onDismissRequest = { model.editGroup(group, name, color); onDismiss() },
        title = { Text("Tab group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    name, { name = it },
                    label = { Text("Group name") },
                    placeholder = { Text(groupLabel(group, model.tabsOf(group).size)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                // Nine colors in two rows.
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (row in GROUP_COLORS.indices.chunked(5)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (i in row) {
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(Color(GROUP_COLORS[i]))
                                        .clickable { color = i }
                                        .semantics { contentDescription = "Color ${i + 1}" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (i == color) Icon(Icons.Rounded.Check, "Selected", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { model.editGroup(group, name, color); onDismiss() }) { Text("Done") } },
    )
}

/** "Add to group…": the groups of the tab's mode, or a new one. */
@Composable
private fun PickGroupDialog(model: BrowserModel, tab: BrowserTab, onNew: () -> Unit, onDismiss: () -> Unit) {
    val groups = model.groups.filter { it.incognito == tab.incognito && it.id != tab.groupId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (tab.groupId == null) "Add to group" else "Move to group") },
        text = {
            LazyColumn {
                items(groups, key = { it.id }) { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { model.moveToGroup(tab, g); onDismiss() }
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(groupColor(g)))
                        Spacer(Modifier.width(14.dp))
                        Text(groupLabel(g, model.tabsOf(g).size), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onNew)
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("New group", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * The bar of the current tab's group, above the toolbar (Brave/Chrome's
 * group bar): its tabs' icons to switch, the group's grid, a new tab in it.
 */
@Composable
internal fun GroupStrip(model: BrowserModel, tab: BrowserTab, group: TabGroup) {
    val scheme = MaterialTheme.colorScheme
    val color = groupColor(group)
    val tabs = model.tabsOf(group)
    Surface(color = if (tab.incognito) Color(0xFF2B2930) else scheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { model.showSwitcher(group) }) {
                Icon(Icons.Rounded.GridView, "Group tabs", tint = color)
            }
            LazyRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(tabs, key = { it.id }) { t ->
                    val here = t === tab
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .then(if (here) Modifier.border(2.dp, color, CircleShape) else Modifier)
                            .background(if (here) color.copy(alpha = 0.18f) else Color.Transparent)
                            .clickable { model.select(t) }
                            .semantics { contentDescription = t.label },
                        contentAlignment = Alignment.Center,
                    ) { TabIcon(t, 18.dp) }
                }
            }
            IconButton(onClick = { model.newTabIn(group) }) { Icon(Icons.Rounded.Add, "New tab in group") }
        }
    }
}

/** What a long-pressed link or image offers (Brave's context menu). */
@Composable
internal fun LinkMenuContent(
    model: BrowserModel,
    target: LinkTarget,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onDownload: (String) -> Unit,
    close: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tab = target.tab
    val url = target.url
    val image = target.image
    val group = model.groupOf(tab)
    Column(Modifier.padding(bottom = 16.dp)) {
        Text(
            url ?: image.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp).widthIn(max = 560.dp),
        )
        HorizontalDivider()
        @Composable
        fun Row(icon: ImageVector, text: String, onClick: () -> Unit) {
            Row(
                Modifier.fillMaxWidth().clickable { onClick(); close() }.padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, Modifier.size(22.dp), tint = scheme.onSurfaceVariant)
                Spacer(Modifier.width(20.dp))
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (url != null) {
            Row(Icons.Rounded.OpenInNew, "Open in new tab") { model.openFrom(tab, url, show = false) }
            Row(Icons.Rounded.Workspaces, if (group != null) "Open in new tab in group" else "Open in new tab group") {
                model.openFrom(tab, url, show = false, inGroup = true)
            }
            if (model.incognitoSupported && !tab.incognito) {
                Row(Icons.Rounded.VisibilityOff, "Open in private tab") { model.openFrom(tab, url, show = true, incognito = true) }
            }
            Row(Icons.Rounded.ContentCopy, "Copy link address") { onCopy(url) }
            Row(Icons.Rounded.Share, "Share link") { onShare(url) }
            Row(Icons.Rounded.Download, "Download link") { onDownload(url) }
        }
        if (image != null) {
            if (url != null) HorizontalDivider()
            Row(Icons.Rounded.Image, "Open image in new tab") { model.openFrom(tab, image, show = false) }
            Row(Icons.Rounded.ContentCopy, "Copy image address") { onCopy(image) }
        }
    }
}

/** "Opened in a new tab" with a way to go there (Brave's snackbar). */
@Composable
internal fun OpenedNotice(model: BrowserModel, modifier: Modifier) {
    val t = model.opened ?: return
    LaunchedEffect(t) {
        kotlinx.coroutines.delay(4000)
        if (model.opened === t) model.opened = null
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        shadowElevation = 6.dp,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Tab, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.inverseOnSurface)
            Spacer(Modifier.width(10.dp))
            Text(
                if (t.incognito) "Opened in a private tab" else if (t.groupId != null) "Opened in a new tab in the group" else "Opened in a new tab",
                color = MaterialTheme.colorScheme.inverseOnSurface,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                model.opened = null
                if (t in model.tabs) model.select(t)
            }) { Text("Switch", color = MaterialTheme.colorScheme.inversePrimary) }
        }
    }
}
