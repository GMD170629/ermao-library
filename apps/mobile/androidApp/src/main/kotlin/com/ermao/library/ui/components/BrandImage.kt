package com.ermao.library.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import com.ermao.library.R

/** The shared app mark is decorative. Its enclosing heading identifies the product. */
@Composable
fun BrandImage(modifier: Modifier) {
    Image(
        bitmap = ImageBitmap.imageResource(R.drawable.ermao_library_brand),
        filterQuality = FilterQuality.Medium,
        contentDescription = null,
        modifier = modifier.clip(CircleShape),
    )
}
