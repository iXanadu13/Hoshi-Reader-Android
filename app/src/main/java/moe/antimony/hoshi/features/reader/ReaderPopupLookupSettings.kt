package moe.antimony.hoshi.features.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import moe.antimony.hoshi.R

@Composable
internal fun readerPopupLookupMinimumVisibleSecondsText(seconds: Float): String {
    val normalized = normalizeReaderPopupLookupMinimumVisibleSeconds(seconds)
    val number = if (normalized % 1f == 0f) {
        normalized.toInt().toString()
    } else {
        String.format(Locale.US, "%.1f", normalized)
    }
    return stringResource(R.string.reader_popup_lookup_seconds_format, number)
}

@Composable
internal fun ReaderPopupLookupMinimumVisibleSlider(
    seconds: Float,
    onValueChange: (Float) -> Unit,
) {
    val normalized = normalizeReaderPopupLookupMinimumVisibleSeconds(seconds)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.reader_popup_lookup_minimum_visible),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = readerPopupLookupMinimumVisibleSecondsText(normalized),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        Slider(
            value = normalized,
            onValueChange = { onValueChange(normalizeReaderPopupLookupMinimumVisibleSeconds(it)) },
            valueRange = ReaderPopupLookupMinimumVisibleMinSeconds..ReaderPopupLookupMinimumVisibleMaxSeconds,
            steps = ReaderPopupLookupMinimumVisibleSliderSteps,
        )
    }
}
