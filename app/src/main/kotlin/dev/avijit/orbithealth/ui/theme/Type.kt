package dev.avijit.orbithealth.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle

/**
 * Material roles in Inter, so stock components (Text's default style, dialogs, the system's text selection UI)
 * share the Living Skies voice. Screens use the token roles in [OrbitTypography]; these only cover what Material
 * draws on its own.
 */
val OrbitMaterialTypography: Typography = Typography().run {
    fun TextStyle.inter() = copy(fontFamily = Inter, color = OrbitPalette.Ink)
    copy(
        displayLarge = displayLarge.inter(), displayMedium = displayMedium.inter(), displaySmall = displaySmall.inter(),
        headlineLarge = headlineLarge.inter(), headlineMedium = headlineMedium.inter(), headlineSmall = headlineSmall.inter(),
        titleLarge = titleLarge.inter(), titleMedium = titleMedium.inter(), titleSmall = titleSmall.inter(),
        bodyLarge = bodyLarge.inter(), bodyMedium = OrbitTypography.Body, bodySmall = bodySmall.inter(),
        labelLarge = labelLarge.inter(), labelMedium = labelMedium.inter(), labelSmall = labelSmall.inter(),
    )
}
