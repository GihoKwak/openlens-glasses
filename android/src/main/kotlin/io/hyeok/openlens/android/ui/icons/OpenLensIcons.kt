package io.hyeok.openlens.android.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Hand-crafted 24dp stroke icons (1.8dp rounded stroke) for a cohesive, native visual language.
 */
object OpenLensIcons {

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.85f,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

    private fun ImageVector.Builder.stroke(
        width: Float = 1.85f,
        pathBuilder: PathBuilder.() -> Unit,
    ) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathFillType = PathFillType.NonZero,
            pathBuilder = pathBuilder,
        )
    }

    /** Minimal smart glasses silhouette */
    val Glasses: ImageVector by lazy {
        strokeIcon("Glasses") {
            stroke {
                // Left lens
                moveTo(3f, 11.5f)
                curveTo(3f, 9.8f, 4.3f, 8.8f, 6.4f, 8.8f)
                curveTo(8.6f, 8.8f, 9.8f, 9.9f, 9.8f, 11.6f)
                curveTo(9.8f, 13.9f, 8.4f, 15.4f, 6.4f, 15.4f)
                curveTo(4.3f, 15.4f, 3f, 13.8f, 3f, 11.5f)
                close()
                // Right lens
                moveTo(14.2f, 11.6f)
                curveTo(14.2f, 9.9f, 15.4f, 8.8f, 17.6f, 8.8f)
                curveTo(19.7f, 8.8f, 21f, 9.8f, 21f, 11.5f)
                curveTo(21f, 13.8f, 19.7f, 15.4f, 17.6f, 15.4f)
                curveTo(15.6f, 15.4f, 14.2f, 13.9f, 14.2f, 11.6f)
                close()
                // Bridge
                moveTo(9.8f, 11.2f)
                quadTo(12f, 10.1f, 14.2f, 11.2f)
            }
        }
    }

    /** Clean microphone icon */
    val Mic: ImageVector by lazy {
        strokeIcon("Mic") {
            stroke {
                // Capsule
                moveTo(12f, 3.5f)
                curveTo(10.3f, 3.5f, 9f, 4.8f, 9f, 6.5f)
                verticalLineTo(11.5f)
                curveTo(9f, 13.2f, 10.3f, 14.5f, 12f, 14.5f)
                curveTo(13.7f, 14.5f, 15f, 13.2f, 15f, 11.5f)
                verticalLineTo(6.5f)
                curveTo(15f, 4.8f, 13.7f, 3.5f, 12f, 3.5f)
                close()
            }
            stroke {
                // Cradle arc
                moveTo(6.2f, 11.2f)
                curveTo(6.2f, 14.5f, 8.8f, 17.2f, 12f, 17.2f)
                curveTo(15.2f, 17.2f, 17.8f, 14.5f, 17.8f, 11.2f)
                // Stem & base
                moveTo(12f, 17.2f)
                verticalLineTo(20.5f)
                moveTo(8.8f, 20.5f)
                horizontalLineTo(15.2f)
            }
        }
    }

    /** Stop square inside active session */
    val Stop: ImageVector by lazy {
        strokeIcon("Stop") {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(7.5f, 6.5f)
                horizontalLineTo(16.5f)
                curveTo(17.05f, 6.5f, 17.5f, 6.95f, 17.5f, 7.5f)
                verticalLineTo(16.5f)
                curveTo(17.5f, 17.05f, 17.05f, 17.5f, 16.5f, 17.5f)
                horizontalLineTo(7.5f)
                curveTo(6.95f, 17.5f, 6.5f, 17.05f, 6.5f, 16.5f)
                verticalLineTo(7.5f)
                curveTo(6.5f, 6.95f, 6.95f, 6.5f, 7.5f, 6.5f)
                close()
            }
        }
    }

    /** Chat bubble for History tab */
    val Chat: ImageVector by lazy {
        strokeIcon("Chat") {
            stroke {
                moveTo(5f, 6.5f)
                curveTo(5f, 5.1f, 6.1f, 4f, 7.5f, 4f)
                horizontalLineTo(16.5f)
                curveTo(17.9f, 4f, 19f, 5.1f, 19f, 6.5f)
                verticalLineTo(14.5f)
                curveTo(19f, 15.9f, 17.9f, 17f, 16.5f, 17f)
                horizontalLineTo(10.5f)
                lineTo(6.5f, 20f)
                verticalLineTo(17f)
                horizontalLineTo(7.5f)
                curveTo(6.1f, 17f, 5f, 15.9f, 5f, 14.5f)
                close()
                // Subtle text lines
                moveTo(8.8f, 9.2f)
                horizontalLineTo(15.2f)
                moveTo(8.8f, 12.4f)
                horizontalLineTo(13.2f)
            }
        }
    }

    /** Photo frame for Album tab */
    val Photo: ImageVector by lazy {
        strokeIcon("Photo") {
            stroke {
                moveTo(5.5f, 4.5f)
                horizontalLineTo(18.5f)
                curveTo(19.6f, 4.5f, 20.5f, 5.4f, 20.5f, 6.5f)
                verticalLineTo(17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                horizontalLineTo(5.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                verticalLineTo(6.5f)
                curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
                close()
                // Mountain silhouette
                moveTo(4f, 16.8f)
                lineTo(9.2f, 11.6f)
                lineTo(13.2f, 15.4f)
                lineTo(16.2f, 12.6f)
                lineTo(20f, 16.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                // Sun dot
                moveTo(15.5f, 8.8f)
                curveTo(15.5f, 8.1f, 14.9f, 7.5f, 14.2f, 7.5f)
                curveTo(13.5f, 7.5f, 12.9f, 8.1f, 12.9f, 8.8f)
                curveTo(12.9f, 9.5f, 13.5f, 10.1f, 14.2f, 10.1f)
                curveTo(14.9f, 10.1f, 15.5f, 9.5f, 15.5f, 8.8f)
                close()
            }
        }
    }

    /** Sliders icon for Settings tab */
    val Sliders: ImageVector by lazy {
        strokeIcon("Sliders") {
            stroke {
                // Top row
                moveTo(4f, 7f)
                horizontalLineTo(10f)
                moveTo(14f, 7f)
                horizontalLineTo(20f)
                // Top knob
                moveTo(12f, 5f)
                curveTo(10.9f, 5f, 10f, 5.9f, 10f, 7f)
                curveTo(10f, 8.1f, 10.9f, 9f, 12f, 9f)
                curveTo(13.1f, 9f, 14f, 8.1f, 14f, 7f)
                curveTo(14f, 5.9f, 13.1f, 5f, 12f, 5f)
                close()
                // Middle row
                moveTo(4f, 12f)
                horizontalLineTo(15f)
                moveTo(19f, 12f)
                horizontalLineTo(20f)
                // Middle knob
                moveTo(17f, 10f)
                curveTo(15.9f, 10f, 15f, 10.9f, 15f, 12f)
                curveTo(15f, 13.1f, 15.9f, 14f, 17f, 14f)
                curveTo(18.1f, 14f, 19f, 13.1f, 19f, 12f)
                curveTo(19f, 10.9f, 18.1f, 10f, 17f, 10f)
                close()
                // Bottom row
                moveTo(4f, 17f)
                horizontalLineTo(6f)
                moveTo(10f, 17f)
                horizontalLineTo(20f)
                // Bottom knob
                moveTo(8f, 15f)
                curveTo(6.9f, 15f, 6f, 15.9f, 6f, 17f)
                curveTo(6f, 18.1f, 6.9f, 19f, 8f, 19f)
                curveTo(9.1f, 19f, 10f, 18.1f, 10f, 17f)
                curveTo(10f, 15.9f, 9.1f, 15f, 8f, 15f)
                close()
            }
        }
    }

    /** Camera icon for snapshot ask */
    val Camera: ImageVector by lazy {
        strokeIcon("Camera") {
            stroke {
                moveTo(4f, 8.5f)
                curveTo(4f, 7.4f, 4.9f, 6.5f, 6f, 6.5f)
                horizontalLineTo(8.2f)
                lineTo(9.6f, 4.8f)
                horizontalLineTo(14.4f)
                lineTo(15.8f, 6.5f)
                horizontalLineTo(18f)
                curveTo(19.1f, 6.5f, 20f, 7.4f, 20f, 8.5f)
                verticalLineTo(17.5f)
                curveTo(20f, 18.6f, 19.1f, 19.5f, 18f, 19.5f)
                horizontalLineTo(6f)
                curveTo(4.9f, 19.5f, 4f, 18.6f, 4f, 17.5f)
                close()
                // Lens circle
                moveTo(12f, 9.6f)
                curveTo(10.1f, 9.6f, 8.6f, 11.1f, 8.6f, 13f)
                curveTo(8.6f, 14.9f, 10.1f, 16.4f, 12f, 16.4f)
                curveTo(13.9f, 16.4f, 15.4f, 14.9f, 15.4f, 13f)
                curveTo(15.4f, 11.1f, 13.9f, 9.6f, 12f, 9.6f)
                close()
            }
        }
    }

    /** Eye icon for Live Vision */
    val Eye: ImageVector by lazy {
        strokeIcon("Eye") {
            stroke {
                moveTo(2.5f, 12f)
                curveTo(4.8f, 7.8f, 8.2f, 6f, 12f, 6f)
                curveTo(15.8f, 6f, 19.2f, 7.8f, 21.5f, 12f)
                curveTo(19.2f, 16.2f, 15.8f, 18f, 12f, 18f)
                curveTo(8.2f, 18f, 4.8f, 16.2f, 2.5f, 12f)
                close()
                moveTo(12f, 9.2f)
                curveTo(10.45f, 9.2f, 9.2f, 10.45f, 9.2f, 12f)
                curveTo(9.2f, 13.55f, 10.45f, 14.8f, 12f, 14.8f)
                curveTo(13.55f, 14.8f, 14.8f, 13.55f, 14.8f, 12f)
                curveTo(14.8f, 10.45f, 13.55f, 9.2f, 12f, 9.2f)
                close()
            }
        }
    }

    /** Globe / Language icon for Translate */
    val Globe: ImageVector by lazy {
        strokeIcon("Globe") {
            stroke {
                moveTo(12f, 3.5f)
                curveTo(7.3f, 3.5f, 3.5f, 7.3f, 3.5f, 12f)
                curveTo(3.5f, 16.7f, 7.3f, 20.5f, 12f, 20.5f)
                curveTo(16.7f, 20.5f, 20.5f, 16.7f, 20.5f, 12f)
                curveTo(20.5f, 7.3f, 16.7f, 3.5f, 12f, 3.5f)
                close()
                moveTo(3.8f, 12f)
                horizontalLineTo(20.2f)
                moveTo(12f, 3.5f)
                curveTo(14.4f, 6f, 15.6f, 8.9f, 15.6f, 12f)
                curveTo(15.6f, 15.1f, 14.4f, 18f, 12f, 20.5f)
                moveTo(12f, 3.5f)
                curveTo(9.6f, 6f, 8.4f, 8.9f, 8.4f, 12f)
                curveTo(8.4f, 15.1f, 9.6f, 18f, 12f, 20.5f)
            }
        }
    }

    /** Key icon for API key */
    val Key: ImageVector by lazy {
        strokeIcon("Key") {
            stroke {
                moveTo(8.5f, 6.5f)
                curveTo(6.0f, 6.5f, 4f, 8.5f, 4f, 11f)
                curveTo(4f, 13.5f, 6.0f, 15.5f, 8.5f, 15.5f)
                curveTo(10.6f, 15.5f, 12.3f, 14.1f, 12.8f, 12.2f)
                horizontalLineTo(20f)
                verticalLineTo(15f)
                moveTo(16.8f, 12.2f)
                verticalLineTo(14.6f)
            }
        }
    }

    /** Right chevron */
    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight", strokeWidth = 2f) {
            stroke(2f) {
                moveTo(9.5f, 6.5f)
                lineTo(15f, 12f)
                lineTo(9.5f, 17.5f)
            }
        }
    }

    /** Left chevron */
    val ChevronLeft: ImageVector by lazy {
        strokeIcon("ChevronLeft", strokeWidth = 2f) {
            stroke(2f) {
                moveTo(14.5f, 6.5f)
                lineTo(9f, 12f)
                lineTo(14.5f, 17.5f)
            }
        }
    }

    /** Checkmark */
    val Check: ImageVector by lazy {
        strokeIcon("Check", strokeWidth = 2.1f) {
            stroke(2.1f) {
                moveTo(5.5f, 12.5f)
                lineTo(10f, 17f)
                lineTo(18.5f, 7.5f)
            }
        }
    }

    /** Close X */
    val Close: ImageVector by lazy {
        strokeIcon("Close", strokeWidth = 2f) {
            stroke(2f) {
                moveTo(6.5f, 6.5f)
                lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f)
                lineTo(6.5f, 17.5f)
            }
        }
    }

    /** Search magnifier */
    val Search: ImageVector by lazy {
        strokeIcon("Search") {
            stroke {
                moveTo(10.8f, 4.5f)
                curveTo(7.3f, 4.5f, 4.5f, 7.3f, 4.5f, 10.8f)
                curveTo(4.5f, 14.3f, 7.3f, 17.1f, 10.8f, 17.1f)
                curveTo(14.3f, 17.1f, 17.1f, 14.3f, 17.1f, 10.8f)
                curveTo(17.1f, 7.3f, 14.3f, 4.5f, 10.8f, 4.5f)
                close()
                moveTo(15.6f, 15.6f)
                lineTo(19.8f, 19.8f)
            }
        }
    }

    /** Download / Import arrow */
    val Download: ImageVector by lazy {
        strokeIcon("Download") {
            stroke {
                moveTo(12f, 4.5f)
                verticalLineTo(14.8f)
                moveTo(8.2f, 11.2f)
                lineTo(12f, 15f)
                lineTo(15.8f, 11.2f)
                moveTo(4.5f, 16.5f)
                verticalLineTo(18f)
                curveTo(4.5f, 19.1f, 5.4f, 20f, 6.5f, 20f)
                horizontalLineTo(17.5f)
                curveTo(18.6f, 20f, 19.5f, 19.1f, 19.5f, 18f)
                verticalLineTo(16.5f)
            }
        }
    }

    /** Trash bin */
    val Trash: ImageVector by lazy {
        strokeIcon("Trash") {
            stroke {
                moveTo(4.5f, 7f)
                horizontalLineTo(19.5f)
                moveTo(9f, 7f)
                verticalLineTo(5.2f)
                curveTo(9f, 4.5f, 9.5f, 4f, 10.2f, 4f)
                horizontalLineTo(13.8f)
                curveTo(14.5f, 4f, 15f, 4.5f, 15f, 5.2f)
                verticalLineTo(7f)
                moveTo(6.5f, 7f)
                lineTo(7.4f, 18.4f)
                curveTo(7.5f, 19.3f, 8.2f, 20f, 9.1f, 20f)
                horizontalLineTo(14.9f)
                curveTo(15.8f, 20f, 16.5f, 19.3f, 16.6f, 18.4f)
                lineTo(17.5f, 7f)
            }
        }
    }

    /** Speaker / Sound icon */
    val Volume: ImageVector by lazy {
        strokeIcon("Volume") {
            stroke {
                moveTo(4.5f, 9.5f)
                horizontalLineTo(8f)
                lineTo(12.5f, 5.5f)
                verticalLineTo(18.5f)
                lineTo(8f, 14.5f)
                horizontalLineTo(4.5f)
                close()
                moveTo(15.8f, 9.2f)
                curveTo(17f, 10.6f, 17f, 13.4f, 15.8f, 14.8f)
                moveTo(18.4f, 6.8f)
                curveTo(20.6f, 9.4f, 20.6f, 14.6f, 18.4f, 17.2f)
            }
        }
    }

    /** Muted / Quiet moon icon */
    val Moon: ImageVector by lazy {
        strokeIcon("Moon") {
            stroke {
                moveTo(19.2f, 14.4f)
                curveTo(18.2f, 14.8f, 17.1f, 15f, 16f, 15f)
                curveTo(11.6f, 15f, 8f, 11.4f, 8f, 7f)
                curveTo(8f, 5.9f, 8.2f, 4.8f, 8.6f, 3.8f)
                curveTo(5.6f, 5f, 3.5f, 8f, 3.5f, 11.5f)
                curveTo(3.5f, 16.2f, 7.3f, 20f, 12f, 20f)
                curveTo(15.5f, 20f, 18.4f, 17.6f, 19.2f, 14.4f)
                close()
            }
        }
    }

    /** Refresh / Recheck circular arrow */
    val Refresh: ImageVector by lazy {
        strokeIcon("Refresh") {
            stroke {
                moveTo(19.2f, 12f)
                curveTo(19.2f, 16f, 16f, 19.2f, 12f, 19.2f)
                curveTo(8.8f, 19.2f, 6.1f, 17.1f, 5.1f, 14.2f)
                moveTo(4.8f, 12f)
                curveTo(4.8f, 8f, 8f, 4.8f, 12f, 4.8f)
                curveTo(14.5f, 4.8f, 16.7f, 6f, 18f, 7.9f)
                moveTo(18.4f, 4.8f)
                verticalLineTo(8.3f)
                horizontalLineTo(14.9f)
            }
        }
    }

    /** Help / Guide circle */
    val Help: ImageVector by lazy {
        strokeIcon("Help") {
            stroke {
                moveTo(12f, 3.5f)
                curveTo(7.3f, 3.5f, 3.5f, 7.3f, 3.5f, 12f)
                curveTo(3.5f, 16.7f, 7.3f, 20.5f, 12f, 20.5f)
                curveTo(16.7f, 20.5f, 20.5f, 16.7f, 20.5f, 12f)
                curveTo(20.5f, 7.3f, 16.7f, 3.5f, 12f, 3.5f)
                close()
                moveTo(9.6f, 9.4f)
                curveTo(9.9f, 8.1f, 10.9f, 7.4f, 12.1f, 7.4f)
                curveTo(13.5f, 7.4f, 14.5f, 8.3f, 14.5f, 9.5f)
                curveTo(14.5f, 10.6f, 13.7f, 11.2f, 12.8f, 11.7f)
                curveTo(12.2f, 12.1f, 12f, 12.5f, 12f, 13.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(13.1f, 16.3f)
                curveTo(13.1f, 15.7f, 12.6f, 15.2f, 12f, 15.2f)
                curveTo(11.4f, 15.2f, 10.9f, 15.7f, 10.9f, 16.3f)
                curveTo(10.9f, 16.9f, 11.4f, 17.4f, 12f, 17.4f)
                curveTo(12.6f, 17.4f, 13.1f, 16.9f, 13.1f, 16.3f)
                close()
            }
        }
    }

    /** External link / Open in browser */
    val ExternalLink: ImageVector by lazy {
        strokeIcon("ExternalLink") {
            stroke {
                moveTo(14f, 4.5f)
                horizontalLineTo(19.5f)
                verticalLineTo(10f)
                moveTo(10.5f, 13.5f)
                lineTo(19.2f, 4.8f)
                moveTo(18f, 13.5f)
                verticalLineTo(17.5f)
                curveTo(18f, 18.6f, 17.1f, 19.5f, 16f, 19.5f)
                horizontalLineTo(6.5f)
                curveTo(5.4f, 19.5f, 4.5f, 18.6f, 4.5f, 17.5f)
                verticalLineTo(8f)
                curveTo(4.5f, 6.9f, 5.4f, 6f, 6.5f, 6f)
                horizontalLineTo(10.5f)
            }
        }
    }

    /** Bluetooth symbol */
    val Bluetooth: ImageVector by lazy {
        strokeIcon("Bluetooth") {
            stroke {
                moveTo(7.2f, 7.8f)
                lineTo(16.8f, 16.2f)
                lineTo(12f, 20f)
                verticalLineTo(4f)
                lineTo(16.8f, 7.8f)
                lineTo(7.2f, 16.2f)
            }
        }
    }

    /** Button / Touch tap icon */
    val TouchButton: ImageVector by lazy {
        strokeIcon("TouchButton") {
            stroke {
                moveTo(12f, 6.5f)
                curveTo(9f, 6.5f, 6.5f, 9f, 6.5f, 12f)
                curveTo(6.5f, 15f, 9f, 17.5f, 12f, 17.5f)
                curveTo(15f, 17.5f, 17.5f, 15f, 17.5f, 12f)
                curveTo(17.5f, 9f, 15f, 6.5f, 12f, 6.5f)
                close()
                moveTo(12f, 10f)
                curveTo(10.9f, 10f, 10f, 10.9f, 10f, 12f)
                curveTo(10f, 13.1f, 10.9f, 14f, 12f, 14f)
                curveTo(13.1f, 14f, 14f, 13.1f, 14f, 12f)
                curveTo(14f, 10.9f, 13.1f, 10f, 12f, 10f)
                close()
            }
        }
    }

    /** Shield / Lock icon */
    val Shield: ImageVector by lazy {
        strokeIcon("Shield") {
            stroke {
                moveTo(12f, 3.8f)
                lineTo(18.8f, 6.5f)
                verticalLineTo(11.6f)
                curveTo(18.8f, 15.8f, 15.9f, 18.8f, 12f, 20.2f)
                curveTo(8.1f, 18.8f, 5.2f, 15.8f, 5.2f, 11.6f)
                verticalLineTo(6.5f)
                close()
            }
        }
    }

    /** Clean 5-point star icon */
    val Star: ImageVector by lazy {
        strokeIcon("Star") {
            stroke {
                moveTo(12f, 3.6f)
                lineTo(14.55f, 8.75f)
                lineTo(20.25f, 9.58f)
                lineTo(16.12f, 13.6f)
                lineTo(17.1f, 19.28f)
                lineTo(12f, 16.6f)
                lineTo(6.9f, 19.28f)
                lineTo(7.88f, 13.6f)
                lineTo(3.75f, 9.58f)
                lineTo(9.45f, 8.75f)
                close()
            }
        }
    }

    /** Clipboard paste icon */
    val Paste: ImageVector by lazy {
        strokeIcon("Paste") {
            stroke {
                moveTo(9f, 5f)
                horizontalLineTo(7f)
                curveTo(5.9f, 5f, 5f, 5.9f, 5f, 7f)
                verticalLineTo(18.5f)
                curveTo(5f, 19.6f, 5.9f, 20.5f, 7f, 20.5f)
                horizontalLineTo(17f)
                curveTo(18.1f, 20.5f, 19f, 19.6f, 19f, 18.5f)
                verticalLineTo(7f)
                curveTo(19f, 5.9f, 18.1f, 5f, 17f, 5f)
                horizontalLineTo(15f)
                moveTo(9.5f, 3.5f)
                horizontalLineTo(14.5f)
                curveTo(15.05f, 3.5f, 15.5f, 3.95f, 15.5f, 4.5f)
                verticalLineTo(6f)
                curveTo(15.5f, 6.55f, 15.05f, 7f, 14.5f, 7f)
                horizontalLineTo(9.5f)
                curveTo(8.95f, 7f, 8.5f, 6.55f, 8.5f, 6f)
                verticalLineTo(4.5f)
                curveTo(8.5f, 3.95f, 8.95f, 3.5f, 9.5f, 3.5f)
                close()
            }
        }
    }
}
