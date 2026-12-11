package com.skynet.capture.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight subset of Material icons that are not included in `material-icons-core`.
 * Replaces the ~45 MB `material-icons-extended` dependency to dramatically reduce APK DEX size
 * and accelerate ART cold-start class loading.
 */
object SkyNetIcons {

    private fun materialIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }

    private fun ImageVector.Builder.filledPath(block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) {
        path(fill = SolidColor(Color.Black), pathBuilder = block)
    }

    val Apps: ImageVector by lazy {
        materialIcon("Apps") {
            filledPath {
                moveTo(4f, 8f); horizontalLineToRelative(4f); verticalLineTo(4f); horizontalLineTo(4f); verticalLineToRelative(4f); close()
                moveTo(10f, 20f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
                moveTo(4f, 20f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineTo(4f); verticalLineToRelative(4f); close()
                moveTo(4f, 14f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineTo(4f); verticalLineToRelative(4f); close()
                moveTo(10f, 14f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
                moveTo(16f, 4f); verticalLineToRelative(4f); horizontalLineToRelative(4f); verticalLineTo(4f); horizontalLineToRelative(-4f); close()
                moveTo(10f, 8f); horizontalLineToRelative(4f); verticalLineTo(4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
                moveTo(16f, 14f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
                moveTo(16f, 20f); horizontalLineToRelative(4f); verticalLineToRelative(-4f); horizontalLineToRelative(-4f); verticalLineToRelative(4f); close()
            }
        }
    }

    val NetworkCheck: ImageVector by lazy {
        materialIcon("NetworkCheck") {
            filledPath {
                moveTo(15.9f, 5f); lineToRelative(-0.17f, 0f); lineToRelative(0.17f, 0.17f); verticalLineTo(5f); close()
                moveTo(15.9f, 5f); verticalLineToRelative(0.17f); lineToRelative(2.83f, 2.83f); lineTo(20.14f, 6.59f)
                curveTo(17.95f, 4.38f, 15.13f, 3f, 12f, 3f)
                curveTo(5.93f, 3f, 1f, 7.93f, 1f, 14f)
                curveToRelative(0f, 2.4f, 0.77f, 4.62f, 2.08f, 6.43f)
                lineToRelative(1.47f, -1.47f)
                curveTo(3.58f, 17.56f, 3f, 15.85f, 3f, 14f)
                curveToRelative(0f, -4.97f, 4.03f, -9f, 9f, -9f)
                curveToRelative(1.37f, 0f, 2.67f, 0.31f, 3.9f, 0.86f); close()
                moveTo(12f, 7f)
                curveToRelative(-3.87f, 0f, -7f, 3.13f, -7f, 7f)
                curveToRelative(0f, 1.3f, 0.36f, 2.52f, 0.98f, 3.56f)
                lineToRelative(1.48f, -1.48f)
                curveTo(7.17f, 15.45f, 7f, 14.74f, 7f, 14f)
                curveToRelative(0f, -2.76f, 2.24f, -5f, 5f, -5f)
                curveToRelative(0.74f, 0f, 1.45f, 0.17f, 2.08f, 0.46f)
                lineToRelative(1.48f, -1.48f)
                curveTo(14.52f, 7.36f, 13.3f, 7f, 12f, 7f); close()
                moveTo(19.95f, 9.88f)
                lineToRelative(-6.83f, 6.83f)
                lineToRelative(-2.83f, -2.83f)
                lineToRelative(-1.41f, 1.41f)
                lineToRelative(4.24f, 4.24f)
                lineToRelative(8.24f, -8.24f)
                lineToRelative(-1.41f, -1.41f); close()
            }
        }
    }

    val Tune: ImageVector by lazy {
        materialIcon("Tune") {
            filledPath {
                moveTo(3f, 17f); verticalLineToRelative(2f); horizontalLineToRelative(6f); verticalLineToRelative(-2f); horizontalLineTo(3f); close()
                moveTo(3f, 5f); verticalLineToRelative(2f); horizontalLineToRelative(10f); verticalLineTo(5f); horizontalLineTo(3f); close()
                moveTo(13f, 21f); verticalLineToRelative(-2f); horizontalLineToRelative(8f); verticalLineToRelative(-2f); horizontalLineToRelative(-8f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); horizontalLineToRelative(2f); close()
                moveTo(7f, 9f); verticalLineToRelative(2f); horizontalLineTo(3f); verticalLineToRelative(2f); horizontalLineToRelative(4f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineTo(9f); horizontalLineTo(7f); close()
                moveTo(21f, 13f); verticalLineToRelative(-2f); horizontalLineTo(11f); verticalLineToRelative(2f); horizontalLineToRelative(10f); close()
                moveTo(15f, 9f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(4f); verticalLineTo(5f); horizontalLineToRelative(-4f); verticalLineTo(3f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); close()
            }
        }
    }

    val Android: ImageVector by lazy {
        materialIcon("Android") {
            filledPath {
                moveTo(6f, 18f); curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f); horizontalLineToRelative(1f); verticalLineToRelative(3.5f)
                curveToRelative(0f, 0.83f, 0.67f, 1.5f, 1.5f, 1.5f); reflectiveCurveToRelative(1.5f, -0.67f, 1.5f, -1.5f)
                verticalLineTo(19f); horizontalLineToRelative(2f); verticalLineToRelative(3.5f)
                curveToRelative(0f, 0.83f, 0.67f, 1.5f, 1.5f, 1.5f); reflectiveCurveToRelative(1.5f, -0.67f, 1.5f, -1.5f)
                verticalLineTo(19f); horizontalLineToRelative(1f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f)
                verticalLineTo(8f); horizontalLineTo(6f); verticalLineToRelative(10f); close()
                moveTo(3.5f, 8f); curveTo(2.67f, 8f, 2f, 8.67f, 2f, 9.5f); verticalLineToRelative(7f)
                curveToRelative(0f, 0.83f, 0.67f, 1.5f, 1.5f, 1.5f); reflectiveCurveTo(5f, 17.33f, 5f, 16.5f)
                verticalLineToRelative(-7f); curveTo(5f, 8.67f, 4.33f, 8f, 3.5f, 8f); close()
                moveTo(20.5f, 8f); curveToRelative(-0.83f, 0f, -1.5f, 0.67f, -1.5f, 1.5f); verticalLineToRelative(7f)
                curveToRelative(0f, 0.83f, 0.67f, 1.5f, 1.5f, 1.5f); reflectiveCurveToRelative(1.5f, -0.67f, 1.5f, -1.5f)
                verticalLineToRelative(-7f); curveToRelative(0f, -0.83f, -0.67f, -1.5f, -1.5f, -1.5f); close()
                moveTo(15.53f, 2.16f); lineToRelative(1.3f, -1.3f); curveToRelative(0.2f, -0.2f, 0.2f, -0.51f, 0f, -0.71f)
                curveToRelative(-0.2f, -0.2f, -0.51f, -0.2f, -0.71f, 0f); lineToRelative(-1.48f, 1.48f)
                curveTo(13.85f, 1.23f, 12.95f, 1f, 12f, 1f); curveToRelative(-0.96f, 0f, -1.86f, 0.23f, -2.66f, 0.63f)
                lineTo(7.85f, 0.15f); curveToRelative(-0.2f, -0.2f, -0.51f, -0.2f, -0.71f, 0f)
                curveToRelative(-0.2f, 0.2f, -0.2f, 0.51f, 0f, 0.71f); lineToRelative(1.31f, 1.31f)
                curveTo(6.97f, 3.26f, 6f, 5.01f, 6f, 7f); horizontalLineToRelative(12f)
                curveToRelative(0f, -1.99f, -0.97f, -3.75f, -2.47f, -4.84f); close()
                moveTo(10f, 5f); horizontalLineTo(9f); verticalLineTo(4f); horizontalLineToRelative(1f); verticalLineToRelative(1f); close()
                moveTo(15f, 5f); horizontalLineToRelative(-1f); verticalLineTo(4f); horizontalLineToRelative(1f); verticalLineToRelative(1f); close()
            }
        }
    }

    val HelpOutline: ImageVector by lazy {
        materialIcon("HelpOutline") {
            filledPath {
                moveTo(11f, 18f); horizontalLineToRelative(2f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); close()
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f)
                reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(12f, 20f); curveToRelative(-4.41f, 0f, -8f, -3.59f, -8f, -8f); reflectiveCurveToRelative(3.59f, -8f, 8f, -8f)
                reflectiveCurveToRelative(8f, 3.59f, 8f, 8f); reflectiveCurveToRelative(-3.59f, 8f, -8f, 8f); close()
                moveTo(12f, 6f); curveToRelative(-2.21f, 0f, -4f, 1.79f, -4f, 4f); horizontalLineToRelative(2f)
                curveToRelative(0f, -1.1f, 0.9f, -2f, 2f, -2f); reflectiveCurveToRelative(2f, 0.9f, 2f, 2f)
                curveToRelative(0f, 2f, -3f, 1.75f, -3f, 5f); horizontalLineToRelative(2f)
                curveToRelative(0f, -2.25f, 3f, -2.5f, 3f, -5f); curveToRelative(0f, -2.21f, -1.79f, -4f, -4f, -4f); close()
            }
        }
    }

    val BookmarkAdd: ImageVector by lazy {
        materialIcon("BookmarkAdd") {
            filledPath {
                moveTo(21f, 7f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); horizontalLineToRelative(-2f)
                verticalLineTo(7f); horizontalLineToRelative(-2f); verticalLineTo(5f); horizontalLineToRelative(2f)
                verticalLineTo(3f); horizontalLineToRelative(2f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineTo(7f); close()
                moveTo(19f, 21f); lineToRelative(-7f, -3f); lineToRelative(-7f, 3f); verticalLineTo(5f)
                curveToRelative(0f, -1.1f, 0.9f, -2f, 2f, -2f); horizontalLineToRelative(7f)
                curveToRelative(-0.63f, 0.84f, -1f, 1.87f, -1f, 3f)
                curveToRelative(0f, 2.76f, 2.24f, 5f, 5f, 5f)
                curveToRelative(0.34f, 0f, 0.68f, -0.03f, 1f, -0.1f); verticalLineTo(21f); close()
            }
        }
    }

    val CenterFocusStrong: ImageVector by lazy {
        materialIcon("CenterFocusStrong") {
            filledPath {
                moveTo(12f, 8f); curveToRelative(-2.21f, 0f, -4f, 1.79f, -4f, 4f); reflectiveCurveToRelative(1.79f, 4f, 4f, 4f)
                reflectiveCurveToRelative(4f, -1.79f, 4f, -4f); reflectiveCurveToRelative(-1.79f, -4f, -4f, -4f); close()
                moveTo(5f, 15f); horizontalLineTo(3f); verticalLineToRelative(4f)
                curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(4f); verticalLineToRelative(-2f)
                horizontalLineTo(5f); verticalLineToRelative(-4f); close()
                moveTo(5f, 5f); horizontalLineToRelative(4f); verticalLineTo(3f); horizontalLineTo(5f)
                curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(4f); horizontalLineToRelative(2f); verticalLineTo(5f); close()
                moveTo(19f, 3f); horizontalLineToRelative(-4f); verticalLineToRelative(2f); horizontalLineToRelative(4f)
                verticalLineToRelative(4f); horizontalLineToRelative(2f); verticalLineTo(5f)
                curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
                moveTo(19f, 19f); horizontalLineToRelative(-4f); verticalLineToRelative(2f); horizontalLineToRelative(4f)
                curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-4f); horizontalLineToRelative(-2f); verticalLineToRelative(4f); close()
            }
        }
    }

    val ContentCopy: ImageVector by lazy {
        materialIcon("ContentCopy") {
            filledPath {
                moveTo(16f, 1f); horizontalLineTo(4f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                verticalLineToRelative(14f); horizontalLineToRelative(2f); verticalLineTo(3f); horizontalLineToRelative(12f); verticalLineTo(1f); close()
                moveTo(19f, 5f); horizontalLineTo(8f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f)
                verticalLineToRelative(14f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(11f)
                curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(7f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
                moveTo(19f, 21f); horizontalLineTo(8f); verticalLineTo(7f); horizontalLineToRelative(11f); verticalLineToRelative(14f); close()
            }
        }
    }

    val DeleteSweep: ImageVector by lazy {
        materialIcon("DeleteSweep") {
            filledPath {
                moveTo(15f, 16f); horizontalLineToRelative(4f); verticalLineToRelative(2f); horizontalLineToRelative(-4f); close()
                moveTo(15f, 8f); horizontalLineToRelative(7f); verticalLineToRelative(2f); horizontalLineToRelative(-7f); close()
                moveTo(15f, 12f); horizontalLineToRelative(6f); verticalLineToRelative(2f); horizontalLineToRelative(-6f); close()
                moveTo(3f, 18f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(6f)
                curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(8f); horizontalLineTo(3f); verticalLineToRelative(10f); close()
                moveTo(14f, 5f); horizontalLineToRelative(-3f); lineToRelative(-1f, -1f); horizontalLineTo(6f)
                lineTo(5f, 5f); horizontalLineTo(2f); verticalLineToRelative(2f); horizontalLineToRelative(12f); close()
            }
        }
    }

    val Download: ImageVector by lazy {
        materialIcon("Download") {
            filledPath {
                moveTo(5f, 20f); horizontalLineToRelative(14f); verticalLineToRelative(-2f); horizontalLineTo(5f); verticalLineToRelative(2f); close()
                moveTo(19f, 9f); horizontalLineToRelative(-4f); verticalLineTo(3f); horizontalLineTo(9f)
                verticalLineToRelative(6f); horizontalLineTo(5f); lineToRelative(7f, 7f); lineToRelative(7f, -7f); close()
            }
        }
    }

    val FilterList: ImageVector by lazy {
        materialIcon("FilterList") {
            filledPath {
                moveTo(10f, 18f); horizontalLineToRelative(4f); verticalLineToRelative(-2f); horizontalLineToRelative(-4f); verticalLineToRelative(2f); close()
                moveTo(3f, 6f); verticalLineToRelative(2f); horizontalLineToRelative(18f); verticalLineTo(6f); horizontalLineTo(3f); close()
                moveTo(6f, 13f); horizontalLineToRelative(12f); verticalLineToRelative(-2f); horizontalLineTo(6f); verticalLineToRelative(2f); close()
            }
        }
    }

    val PictureInPictureAlt: ImageVector by lazy {
        materialIcon("PictureInPictureAlt") {
            filledPath {
                moveTo(19f, 11f); horizontalLineToRelative(-8f); verticalLineToRelative(6f); horizontalLineToRelative(8f); verticalLineToRelative(-6f); close()
                moveTo(23f, 19f); verticalLineTo(4.98f); curveTo(23f, 3.88f, 22.1f, 3f, 21f, 3f); horizontalLineTo(3f)
                curveToRelative(-1.1f, 0f, -2f, 0.88f, -2f, 1.98f); verticalLineTo(19f)
                curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(18f)
                curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); close()
                moveTo(21f, 19.02f); horizontalLineTo(3f); verticalLineTo(4.97f); horizontalLineToRelative(18f); verticalLineToRelative(14.05f); close()
            }
        }
    }

    val Stop: ImageVector by lazy {
        materialIcon("Stop") {
            filledPath {
                moveTo(6f, 6f); horizontalLineToRelative(12f); verticalLineToRelative(12f); horizontalLineTo(6f); close()
            }
        }
    }

    val VisibilityOff: ImageVector by lazy {
        materialIcon("VisibilityOff") {
            filledPath {
                moveTo(12f, 7f); curveToRelative(2.76f, 0f, 5f, 2.24f, 5f, 5f); curveToRelative(0f, 0.65f, -0.13f, 1.26f, -0.36f, 1.83f)
                lineToRelative(2.92f, 2.92f); curveToRelative(1.51f, -1.26f, 2.7f, -2.89f, 3.43f, -4.75f)
                curveToRelative(-1.73f, -4.39f, -6f, -7.5f, -11f, -7.5f); curveToRelative(-1.4f, 0f, -2.74f, 0.25f, -3.98f, 0.7f)
                lineToRelative(2.16f, 2.16f); curveTo(10.74f, 7.13f, 11.35f, 7f, 12f, 7f); close()
                moveTo(2f, 4.27f); lineToRelative(2.28f, 2.28f); lineToRelative(0.46f, 0.46f)
                curveTo(3.08f, 8.3f, 1.78f, 10.02f, 1f, 12f)
                curveToRelative(1.73f, 4.39f, 6f, 7.5f, 11f, 7.5f); curveToRelative(1.55f, 0f, 3.03f, -0.3f, 4.38f, -0.84f)
                lineToRelative(0.42f, 0.42f); lineTo(19.73f, 22f); lineTo(21f, 20.73f); lineTo(3.27f, 3f); lineTo(2f, 4.27f); close()
                moveTo(7.53f, 9.8f); lineToRelative(1.55f, 1.55f); curveToRelative(-0.05f, 0.21f, -0.08f, 0.43f, -0.08f, 0.65f)
                curveToRelative(0f, 1.66f, 1.34f, 3f, 3f, 3f); curveToRelative(0.22f, 0f, 0.44f, -0.03f, 0.65f, -0.08f)
                lineToRelative(1.55f, 1.55f); curveToRelative(-0.67f, 0.33f, -1.41f, 0.53f, -2.2f, 0.53f)
                curveToRelative(-2.76f, 0f, -5f, -2.24f, -5f, -5f); curveToRelative(0f, -0.79f, 0.2f, -1.53f, 0.53f, -2.2f); close()
                moveTo(11.84f, 9.02f); lineToRelative(3.15f, 3.15f); lineToRelative(0.02f, -0.16f)
                curveToRelative(0f, -1.66f, -1.34f, -3f, -3f, -3f); lineToRelative(-0.17f, 0.01f); close()
            }
        }
    }

    val PauseCircle: ImageVector by lazy {
        materialIcon("PauseCircle") {
            filledPath {
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f)
                reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(11f, 16f); horizontalLineTo(9f); verticalLineTo(8f); horizontalLineToRelative(2f); verticalLineToRelative(8f); close()
                moveTo(15f, 16f); horizontalLineToRelative(-2f); verticalLineTo(8f); horizontalLineToRelative(2f); verticalLineToRelative(8f); close()
            }
        }
    }

    val Error: ImageVector by lazy {
        materialIcon("Error") {
            filledPath {
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f)
                reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(13f, 17f); horizontalLineToRelative(-2f); verticalLineToRelative(-2f); horizontalLineToRelative(2f); verticalLineToRelative(2f); close()
                moveTo(13f, 13f); horizontalLineToRelative(-2f); verticalLineTo(7f); horizontalLineToRelative(2f); verticalLineToRelative(6f); close()
            }
        }
    }

    val Security: ImageVector by lazy {
        materialIcon("Security") {
            filledPath {
                moveTo(12f, 1f); lineTo(3f, 5f); verticalLineToRelative(6f)
                curveToRelative(0f, 5.55f, 3.84f, 10.74f, 9f, 12f)
                curveToRelative(5.16f, -1.26f, 9f, -6.45f, 9f, -12f); verticalLineTo(5f); lineToRelative(-9f, -4f); close()
                moveTo(12f, 11.99f); horizontalLineToRelative(7f)
                curveToRelative(-0.53f, 4.12f, -3.28f, 7.79f, -7f, 8.94f); verticalLineTo(12f)
                horizontalLineTo(5f); verticalLineTo(6.3f); lineToRelative(7f, -3.11f); verticalLineToRelative(8.8f); close()
            }
        }
    }
}
