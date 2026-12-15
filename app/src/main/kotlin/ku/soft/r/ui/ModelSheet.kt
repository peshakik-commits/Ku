package ku.soft.r.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ku.soft.r.Brain
import ku.soft.r.data.Model
import ku.soft.r.tr

fun contextLabel(n: Long) = when {
    n >= 1_000_000 -> "${"%.1f".format(n / 1e6).removeSuffix(".0").removeSuffix(",0")}M"
    n >= 1000 -> "${n / 1000}k"
    n > 0 -> n.toString()
    else -> null
}

fun price(v: Double) = "$" + if (v == v.toLong().toDouble()) v.toLong().toString() else "%.2f".format(v).trimEnd('0').trimEnd('.', ',')

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(brain: Brain, close: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = brain.currentModel()
    val models = brain.models.filter { it.costIn == 0.0 && it.costOut == 0.0 }
    ModalBottomSheet(close, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxHeight(0.92f)) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                if (models.isEmpty()) item {
                    Text(tr("Бесплатных моделей пока нет.", "No free models yet."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                }
                items(models, key = { it.ref }) { ModelRow(brain, it, current, close) }
            }
        }
    }
}

@Composable
private fun ModelRow(brain: Brain, m: Model, current: Model?, close: () -> Unit) {
    val chosen = current?.ref == m.ref
    Row(
        Modifier.fillMaxWidth().clickable { brain.pick(m); close() }.padding(start = 24.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f, fill = false))
                if (chosen) Icon(Icons.Outlined.Check, null, Modifier.padding(start = 6.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
            }
            val bits = listOfNotNull(
                contextLabel(m.context),
                tr("бесплатно", "free"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (m.variants.isNotEmpty()) Icon(Icons.Outlined.Psychology, null, Modifier.size(14.dp).padding(end = 2.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (m.images) Icon(Icons.Outlined.Image, null, Modifier.size(14.dp).padding(end = 2.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(bits.joinToString(" · ").ifEmpty { m.id }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 2.dp))
            }
        }
        val fav = m.ref in brain.prefs.favourites
        IconButton({ brain.favourite(m) }) {
            Icon(if (fav) Icons.Outlined.Star else Icons.Outlined.StarOutline, tr("В избранное", "Favourite"),
                tint = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
        }
    }
}
