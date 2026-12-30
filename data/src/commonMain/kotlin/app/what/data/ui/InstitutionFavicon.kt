package app.what.data.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import app.what.data.generated.resources.Res
import app.what.data.generated.resources.ic_inst_dgtu
import app.what.data.generated.resources.ic_inst_iubip
import app.what.data.generated.resources.ic_inst_rgups
import app.what.data.generated.resources.ic_inst_rgups_tuapse
import app.what.data.generated.resources.ic_inst_rinh
import app.what.data.generated.resources.ic_inst_rkk
import app.what.data.generated.resources.ic_inst_rksi
import app.what.data.generated.resources.ic_inst_sfedu
import app.what.data.generated.resources.ic_inst_tvgu
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

private fun institutionIconResource(institutionId: String): DrawableResource? = when (institutionId.lowercase()) {
    "rksi" -> Res.drawable.ic_inst_rksi
    "dgtu" -> Res.drawable.ic_inst_dgtu
    "rinh" -> Res.drawable.ic_inst_rinh
    "rkk" -> Res.drawable.ic_inst_rkk
    "iubip" -> Res.drawable.ic_inst_iubip
    "sfedu", "sfedu_ifispn" -> Res.drawable.ic_inst_sfedu
    "rgups" -> Res.drawable.ic_inst_rgups
    "rgups_tuapse" -> Res.drawable.ic_inst_rgups_tuapse
    "tvgu" -> Res.drawable.ic_inst_tvgu
    else -> null
}

/**
 * Luminance-preserving monochrome tint matrix that adapts multi-tone favicons
 * into the active Material theme color without flattening internal crest details.
 */
private fun createThemeTintColorFilter(tintColor: Color): ColorFilter {
    val r = tintColor.red
    val g = tintColor.green
    val b = tintColor.blue
    val lr = 0.299f
    val lg = 0.587f
    val lb = 0.114f
    val dynamicWeight = 0.48f
    val baseWeight = 0.52f
    val matrix = ColorMatrix(
        floatArrayOf(
            r * lr * dynamicWeight, r * lg * dynamicWeight, r * lb * dynamicWeight, 0f, 255f * r * baseWeight,
            g * lr * dynamicWeight, g * lg * dynamicWeight, g * lb * dynamicWeight, 0f, 255f * g * baseWeight,
            b * lr * dynamicWeight, b * lg * dynamicWeight, b * lb * dynamicWeight, 0f, 255f * b * baseWeight,
            0f, 0f, 0f, 1f, 0f
        )
    )
    return ColorFilter.colorMatrix(matrix)
}

@Composable
fun InstitutionFavicon(
    institutionId: String,
    fallbackName: String,
    modifier: Modifier = Modifier,
    tintColor: Color = colorScheme.primary
) {
    val res = remember(institutionId) { institutionIconResource(institutionId) }
    val colorFilter = remember(tintColor) { createThemeTintColorFilter(tintColor) }

    if (res != null) {
        Image(
            painter = painterResource(res),
            contentDescription = fallbackName,
            contentScale = ContentScale.Fit,
            colorFilter = colorFilter,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = fallbackName.take(1),
                style = typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = tintColor
            )
        }
    }
}
